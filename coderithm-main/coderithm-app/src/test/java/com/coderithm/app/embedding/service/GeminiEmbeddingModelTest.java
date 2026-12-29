package com.coderithm.app.embedding.service;

import com.coderithm.app.embedding.config.GeminiEmbeddingProperties;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingOptionsBuilder;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class GeminiEmbeddingModelTest {

    private static GeminiEmbeddingProperties defaultProps(String apiKey, int batchSize, int maxRetries) {
        return new GeminiEmbeddingProperties(
                "gemini",
                apiKey,
                "https://generativelanguage.googleapis.com",
                "text-embedding-004",
                768,
                batchSize,
                5,
                10,
                maxRetries,
                100L,
                2.0,
                1000L
        );
    }

    @Test
    void embedsMultipleBatchesWith768DimensionsAndApiKeyHeader() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://generativelanguage.googleapis.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        server.expect(requestTo("https://generativelanguage.googleapis.com/v1beta/models/text-embedding-004:batchEmbedContents"))
                .andExpect(req -> {
                    assertThat(req.getMethod()).isEqualTo(HttpMethod.POST);
                    assertThat(req.getHeaders().getFirst("x-goog-api-key")).isEqualTo("test-gemini-key");
                    assertThat(req.getURI().toString()).doesNotContain("test-gemini-key");
                    String body = ((MockClientHttpRequest) req).getBodyAsString();
                    assertThat(body).contains("\"outputDimensionality\":768");
                    assertThat(body).contains("\"model\":\"models/text-embedding-004\"");
                })
                .andRespond(withSuccess(batchResponseJson(16, 768), MediaType.APPLICATION_JSON));

        server.expect(requestTo("https://generativelanguage.googleapis.com/v1beta/models/text-embedding-004:batchEmbedContents"))
                .andRespond(withSuccess(batchResponseJson(4, 768), MediaType.APPLICATION_JSON));

        GeminiEmbeddingModel model = new GeminiEmbeddingModel(
                builder.build(), defaultProps("test-gemini-key", 16, 2), millis -> {
        });

        List<String> inputs = IntStream.range(0, 20).mapToObj(i -> "chunk-" + i).toList();
        EmbeddingResponse response = model.call(new EmbeddingRequest(inputs, null));

        assertThat(model.dimensions()).isEqualTo(768);
        assertThat(response.getResults()).hasSize(20);
        assertThat(response.getMetadata().getModel()).isEqualTo("text-embedding-004");
        assertThat(response.getResults()).allSatisfy(e -> assertThat(e.getOutput()).hasSize(768));
        server.verify();
    }

    @Test
    void retriesRateLimitAndServerErrorsWithExponentialBackoff() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://generativelanguage.googleapis.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        server.expect(requestTo("https://generativelanguage.googleapis.com/v1beta/models/text-embedding-004:batchEmbedContents"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        server.expect(requestTo("https://generativelanguage.googleapis.com/v1beta/models/text-embedding-004:batchEmbedContents"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        server.expect(requestTo("https://generativelanguage.googleapis.com/v1beta/models/text-embedding-004:batchEmbedContents"))
                .andRespond(withSuccess(batchResponseJson(1, 768), MediaType.APPLICATION_JSON));

        List<Long> recordedSleeps = new ArrayList<>();
        GeminiEmbeddingModel model = new GeminiEmbeddingModel(
                builder.build(), defaultProps("test-gemini-key", 16, 3), recordedSleeps::add);

        float[] vector = model.embed("hello world");

        assertThat(vector).hasSize(768);
        assertThat(recordedSleeps).containsExactly(100L, 200L);
        server.verify();
    }

    @Test
    void retriesTimeoutAndFailsWhenRetriesExhausted() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://generativelanguage.googleapis.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        server.expect(requestTo("https://generativelanguage.googleapis.com/v1beta/models/text-embedding-004:batchEmbedContents"))
                .andRespond(req -> {
                    throw new ResourceAccessException("Read timed out", new IOException("timeout"));
                });
        server.expect(requestTo("https://generativelanguage.googleapis.com/v1beta/models/text-embedding-004:batchEmbedContents"))
                .andRespond(req -> {
                    throw new ResourceAccessException("Read timed out", new IOException("timeout"));
                });

        List<Long> recordedSleeps = new ArrayList<>();
        GeminiEmbeddingModel model = new GeminiEmbeddingModel(
                builder.build(), defaultProps("test-gemini-key", 16, 1), recordedSleeps::add);

        assertThatThrownBy(() -> model.embed("hello"))
                .isInstanceOf(EmbeddingException.class)
                .hasMessageContaining("timeout");
        assertThat(recordedSleeps).containsExactly(100L);
        server.verify();
    }

    @Test
    void doesNotRetryNonTransientClientErrorsAndNeverLeaksApiKey() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://generativelanguage.googleapis.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        server.expect(requestTo("https://generativelanguage.googleapis.com/v1beta/models/text-embedding-004:batchEmbedContents"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        List<Long> recordedSleeps = new ArrayList<>();
        GeminiEmbeddingModel model = new GeminiEmbeddingModel(
                builder.build(), defaultProps("super-secret-gemini-key", 16, 3), recordedSleeps::add);

        assertThatThrownBy(() -> model.embed("hello"))
                .isInstanceOf(EmbeddingException.class)
                .hasMessageContaining("401")
                .hasMessageNotContaining("super-secret-gemini-key");
        assertThat(recordedSleeps).isEmpty();
        server.verify();
    }

    @Test
    void rejectsWrongDimensionResponseAndSilentModelOrDimensionOverride() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://generativelanguage.googleapis.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        server.expect(requestTo("https://generativelanguage.googleapis.com/v1beta/models/text-embedding-004:batchEmbedContents"))
                .andRespond(withSuccess(batchResponseJson(1, 512), MediaType.APPLICATION_JSON));

        GeminiEmbeddingModel model = new GeminiEmbeddingModel(
                builder.build(), defaultProps("test-gemini-key", 16, 0), millis -> {
        });

        assertThatThrownBy(() -> model.embed("hello"))
                .isInstanceOf(EmbeddingException.class)
                .hasMessageContaining("expected 768, got 512");

        assertThatThrownBy(() -> model.call(new EmbeddingRequest(
                List.of("hello"),
                EmbeddingOptionsBuilder.builder().withModel("other-model").build())))
                .isInstanceOf(IncompatibleEmbeddingModelException.class);

        assertThatThrownBy(() -> model.call(new EmbeddingRequest(
                List.of("hello"),
                EmbeddingOptionsBuilder.builder().withDimensions(1536).build())))
                .isInstanceOf(EmbeddingException.class);
    }

    @Test
    void rejectsMissingApiKey() {
        GeminiEmbeddingModel model = new GeminiEmbeddingModel(
                RestClient.builder().build(), defaultProps("", 16, 1), millis -> {
        });
        assertThatThrownBy(() -> model.embed("hello"))
                .isInstanceOf(EmbeddingException.class)
                .hasMessageContaining("GEMINI_API_KEY");
    }

    private String batchResponseJson(int count, int dimensions) {
        StringBuilder vectorBuilder = new StringBuilder("[");
        for (int d = 0; d < dimensions; d++) {
            if (d > 0) {
                vectorBuilder.append(',');
            }
            vectorBuilder.append("0.01");
        }
        vectorBuilder.append(']');
        String vectorJson = vectorBuilder.toString();

        StringBuilder sb = new StringBuilder("{\"embeddings\":[");
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"values\":").append(vectorJson).append('}');
        }
        sb.append("]}");
        return sb.toString();
    }
}
