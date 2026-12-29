package com.coderithm.app.rag.service;

import com.coderithm.app.rag.config.GroqChatProperties;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.model.SimpleApiKey;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class GroqChatServiceTest {

    private static GroqChatProperties defaultProps(String apiKey, int maxRetries) {
        return new GroqChatProperties(
                "groq",
                apiKey,
                "https://api.groq.com/openai",
                "llama-3.3-70b-versatile",
                0.1,
                512,
                5,
                15,
                maxRetries,
                100L,
                2.0,
                1000L
        );
    }

    private ChatClient buildGroqChatClient(RestClient.Builder builder, GroqChatProperties properties) {
        OpenAiApi api = OpenAiApi.builder()
                .baseUrl(properties.baseUrl())
                .apiKey(new SimpleApiKey(properties.apiKey()))
                .restClientBuilder(builder)
                .build();
        OpenAiChatModel model = OpenAiChatModel.builder()
                .openAiApi(api)
                .defaultOptions(OpenAiChatOptions.builder()
                        .model(properties.model())
                        .temperature(properties.temperature())
                        .maxTokens(properties.maxTokens())
                        .build())
                .retryTemplate(RetryTemplate.builder().maxAttempts(1).build())
                .observationRegistry(ObservationRegistry.NOOP)
                .build();
        return ChatClient.builder(model).build();
    }

    @Test
    void callsGroqChatCompletionsEndpointWithBearerTokenAndHistory() {
        GroqChatProperties props = defaultProps("test-groq-secret", 2);
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        server.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andExpect(req -> {
                    assertThat(req.getMethod()).isEqualTo(HttpMethod.POST);
                    assertThat(req.getHeaders().getFirst("Authorization")).isEqualTo("Bearer test-groq-secret");
                    String body = ((MockClientHttpRequest) req).getBodyAsString();
                    assertThat(body).contains("\"model\":\"llama-3.3-70b-versatile\"");
                    assertThat(body).contains("Previous question");
                    assertThat(body).contains("Current question");
                })
                .andRespond(withSuccess(chatCompletionJson("{\"answer\":\"OK\",\"sufficientContext\":true,\"citedChunkIds\":[]}"),
                        MediaType.APPLICATION_JSON));

        GroqChatService service = new GroqChatService(
                buildGroqChatClient(builder, props),
                props,
                millis -> {
                });

        String result = service.complete("System prompt", List.of(new UserMessage("Previous question")), "Current question");
        assertThat(result).contains("\"answer\":\"OK\"");
        server.verify();
    }

    @Test
    void retriesRateLimitsAndServerErrorsWithExponentialBackoff() {
        GroqChatProperties props = defaultProps("test-groq-secret", 2);
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        server.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        server.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        server.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andRespond(withSuccess(chatCompletionJson("recovered"), MediaType.APPLICATION_JSON));

        List<Long> recordedSleeps = new ArrayList<>();
        GroqChatService service = new GroqChatService(
                buildGroqChatClient(builder, props),
                props,
                recordedSleeps::add);

        String result = service.complete("sys", List.of(), "user");
        assertThat(result).isEqualTo("recovered");
        assertThat(recordedSleeps).containsExactly(100L, 200L);
        server.verify();
    }

    @Test
    void retriesNetworkTimeoutsAndFailsWhenExhausted() {
        GroqChatProperties props = defaultProps("test-groq-secret", 2);
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        for (int i = 0; i < 3; i++) {
            server.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                    .andRespond(req -> {
                        throw new ResourceAccessException("Read timed out", new IOException("timeout"));
                    });
        }

        List<Long> recordedSleeps = new ArrayList<>();
        GroqChatService service = new GroqChatService(
                buildGroqChatClient(builder, props),
                props,
                recordedSleeps::add);

        assertThatThrownBy(() -> service.complete("sys", List.of(), "user"))
                .isInstanceOf(ChatProviderException.class)
                .hasMessageContaining("timeout or network error");
        assertThat(recordedSleeps).containsExactly(100L, 200L);
        server.verify();
    }

    @Test
    void doesNotRetryClientAuthErrorsAndDoesNotLeakApiKey() {
        GroqChatProperties props = defaultProps("super-secret-groq-key", 3);
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        server.expect(requestTo("https://api.groq.com/openai/v1/chat/completions"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        List<Long> recordedSleeps = new ArrayList<>();
        GroqChatService service = new GroqChatService(
                buildGroqChatClient(builder, props),
                props,
                recordedSleeps::add);

        assertThatThrownBy(() -> service.complete("sys", List.of(), "user"))
                .isInstanceOf(ChatProviderException.class)
                .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain("super-secret-groq-key"));
        assertThat(recordedSleeps).isEmpty();
        server.verify();
    }

    @Test
    void failsFastWhenApiKeyIsMissing() {
        GroqChatProperties props = defaultProps("  ", 2);
        ChatClient unusedClient = ChatClient.builder(prompt -> null).build();
        GroqChatService service = new GroqChatService(unusedClient, props, millis -> {
        });

        assertThatThrownBy(() -> service.complete("sys", List.of(), "user"))
                .isInstanceOf(ChatProviderException.class)
                .hasMessageContaining("GROQ_API_KEY is not configured");
    }

    private String chatCompletionJson(String content) {
        String escaped = content.replace("\\", "\\\\").replace("\"", "\\\"");
        return """
                {
                  "id": "chatcmpl-test-123",
                  "object": "chat.completion",
                  "created": 1730000000,
                  "model": "llama-3.3-70b-versatile",
                  "choices": [
                    {
                      "index": 0,
                      "message": {
                        "role": "assistant",
                        "content": "%s"
                      },
                      "finish_reason": "stop"
                    }
                  ]
                }
                """.formatted(escaped);
    }
}
