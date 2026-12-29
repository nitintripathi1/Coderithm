package com.coderithm.app.rag.config;

import io.micrometer.observation.ObservationRegistry;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.ApiKey;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.web.client.ResponseErrorHandler;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;

@Configuration
@EnableConfigurationProperties({
        GroqChatProperties.class,
        RagProperties.class,
        RagCacheProperties.class,
        RagMemoryProperties.class,
        RagRateLimitProperties.class,
        RagStreamingProperties.class
})
public class ChatConfig {

    @Bean
    public ChatModel groqChatModel(RestClient.Builder restClientBuilder,
                                   GroqChatProperties properties) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(properties.connectTimeoutSeconds()));
        requestFactory.setReadTimeout(Duration.ofSeconds(properties.readTimeoutSeconds()));

        RestClient.Builder configuredRestClientBuilder = restClientBuilder
                .clone()
                .requestFactory(requestFactory);

        ApiKey dynamicApiKey = () -> properties.apiKey() != null ? properties.apiKey() : "";

        OpenAiApi openAiApi = OpenAiApi.builder()
                .baseUrl(properties.baseUrl())
                .apiKey(dynamicApiKey)
                .restClientBuilder(configuredRestClientBuilder)
                .responseErrorHandler(groqResponseErrorHandler())
                .build();

        OpenAiChatOptions defaultOptions = OpenAiChatOptions.builder()
                .model(properties.model())
                .temperature(properties.temperature())
                .maxTokens(properties.maxTokens())
                .build();

        // Retries and exponential backoff are managed explicitly by GroqChatService.
        RetryTemplate singleAttemptRetry = RetryTemplate.builder()
                .maxAttempts(1)
                .build();

        return OpenAiChatModel.builder()
                .openAiApi(openAiApi)
                .defaultOptions(defaultOptions)
                .retryTemplate(singleAttemptRetry)
                .observationRegistry(ObservationRegistry.NOOP)
                .build();
    }

    @Bean
    public ChatClient groqChatClient(ChatModel groqChatModel) {
        return ChatClient.builder(groqChatModel).build();
    }

    private ResponseErrorHandler groqResponseErrorHandler() {
        return new ResponseErrorHandler() {
            @Override
            public boolean hasError(ClientHttpResponse response) throws IOException {
                return response.getStatusCode().isError();
            }

            @Override
            public void handleError(ClientHttpResponse response) throws IOException {
                int status = response.getStatusCode().value();
                if (status == 429 || status == 408 || status >= 500) {
                    throw new TransientAiException("Groq API transient HTTP " + status);
                }
                throw new NonTransientAiException("Groq API rejected request with HTTP " + status);
            }

            @Override
            public void handleError(URI url, HttpMethod method, ClientHttpResponse response) throws IOException {
                handleError(response);
            }
        };
    }
}
