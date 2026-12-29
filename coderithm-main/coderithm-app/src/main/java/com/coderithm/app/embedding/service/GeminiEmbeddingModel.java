package com.coderithm.app.embedding.service;

import com.coderithm.app.embedding.config.GeminiEmbeddingProperties;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingOptions;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.embedding.EmbeddingResponseMetadata;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;

public class GeminiEmbeddingModel implements EmbeddingModel {

    private static final Logger log = LoggerFactory.getLogger(GeminiEmbeddingModel.class);
    private static final String API_KEY_HEADER = "x-goog-api-key";

    private final RestClient restClient;
    private final GeminiEmbeddingProperties properties;
    private final BackoffSleeper sleeper;

    public GeminiEmbeddingModel(RestClient restClient, GeminiEmbeddingProperties properties) {
        this(restClient, properties, Thread::sleep);
    }

    GeminiEmbeddingModel(RestClient restClient, GeminiEmbeddingProperties properties, BackoffSleeper sleeper) {
        this.restClient = restClient;
        this.properties = properties;
        this.sleeper = sleeper;
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        if (request == null || request.getInstructions() == null || request.getInstructions().isEmpty()) {
            throw new EmbeddingException("Embedding request instructions must not be empty");
        }
        validateOptions(request.getOptions());
        if (properties.apiKey() == null || properties.apiKey().isBlank()) {
            throw new EmbeddingException("GEMINI_API_KEY is not configured for embedding generation");
        }

        List<String> instructions = request.getInstructions();
        List<Embedding> allEmbeddings = new ArrayList<>(instructions.size());
        int batchSize = properties.batchSize();

        for (int start = 0; start < instructions.size(); start += batchSize) {
            int end = Math.min(instructions.size(), start + batchSize);
            List<String> batch = instructions.subList(start, end);
            List<float[]> batchVectors = embedBatchWithBackoff(batch);

            for (int i = 0; i < batchVectors.size(); i++) {
                allEmbeddings.add(new Embedding(batchVectors.get(i), start + i));
            }
        }

        EmbeddingResponseMetadata metadata = new EmbeddingResponseMetadata();
        metadata.setModel(properties.model());
        return new EmbeddingResponse(allEmbeddings, metadata);
    }

    @Override
    public float[] embed(Document document) {
        if (document == null || document.getText() == null || document.getText().isBlank()) {
            throw new EmbeddingException("Document text must not be blank");
        }
        return embed(document.getText());
    }

    @Override
    public int dimensions() {
        return GeminiEmbeddingProperties.FIXED_DIMENSIONS;
    }

    private void validateOptions(EmbeddingOptions options) {
        if (options == null) {
            return;
        }
        if (options.getDimensions() != null && options.getDimensions() != GeminiEmbeddingProperties.FIXED_DIMENSIONS) {
            throw new EmbeddingException(
                    "Embedding dimensions are fixed at " + GeminiEmbeddingProperties.FIXED_DIMENSIONS
                            + " and cannot be overridden to " + options.getDimensions());
        }
        if (options.getModel() != null
                && !options.getModel().isBlank()
                && !properties.model().equals(options.getModel())) {
            throw new IncompatibleEmbeddingModelException(
                    "Configured embedding model '" + properties.model()
                            + "' cannot be silently switched to '" + options.getModel() + "'");
        }
    }

    private List<float[]> embedBatchWithBackoff(List<String> batch) {
        String modelPath = stripModelsPrefix(properties.model());
        String fullModelResource = "models/" + modelPath;
        BatchEmbedContentsRequest payload = new BatchEmbedContentsRequest(
                batch.stream()
                        .map(text -> new EmbedContentRequest(
                                fullModelResource,
                                new Content(List.of(new Part(text))),
                                GeminiEmbeddingProperties.FIXED_DIMENSIONS))
                        .toList());

        int maxRetries = properties.maxRetries();
        long delayMillis = properties.initialBackoffMillis();

        for (int attempt = 0; ; attempt++) {
            try {
                BatchEmbedContentsResponse response = restClient.post()
                        .uri("/v1beta/models/{model}:batchEmbedContents", modelPath)
                        .header(API_KEY_HEADER, properties.apiKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(payload)
                        .retrieve()
                        .body(BatchEmbedContentsResponse.class);

                return validateAndExtractVectors(response, batch.size());
            } catch (HttpStatusCodeException ex) {
                int status = ex.getStatusCode().value();
                if (isRetryableStatus(status) && attempt < maxRetries) {
                    sleepBackoff(attempt + 1, delayMillis, "HTTP " + status);
                    delayMillis = nextDelay(delayMillis);
                    continue;
                }
                throw new EmbeddingException("Gemini embedding request failed with HTTP status " + status);
            } catch (ResourceAccessException ex) {
                if (attempt < maxRetries) {
                    sleepBackoff(attempt + 1, delayMillis, "timeout/network error");
                    delayMillis = nextDelay(delayMillis);
                    continue;
                }
                throw new EmbeddingException("Gemini embedding request failed due to timeout or network error", ex);
            }
        }
    }

    private List<float[]> validateAndExtractVectors(BatchEmbedContentsResponse response, int expectedCount) {
        if (response == null || response.embeddings() == null || response.embeddings().size() != expectedCount) {
            int actual = (response == null || response.embeddings() == null) ? 0 : response.embeddings().size();
            throw new EmbeddingException(
                    "Unexpected embedding count from Gemini API: expected " + expectedCount + ", got " + actual);
        }

        List<float[]> vectors = new ArrayList<>(expectedCount);
        for (ContentEmbedding item : response.embeddings()) {
            if (item == null || item.values() == null
                    || item.values().length != GeminiEmbeddingProperties.FIXED_DIMENSIONS) {
                int dims = (item == null || item.values() == null) ? 0 : item.values().length;
                throw new EmbeddingException(
                        "Invalid embedding dimensions from Gemini API: expected "
                                + GeminiEmbeddingProperties.FIXED_DIMENSIONS + ", got " + dims);
            }
            vectors.add(item.values());
        }
        return vectors;
    }

    private boolean isRetryableStatus(int status) {
        return status == 429 || status == 500 || status == 502 || status == 503 || status == 504;
    }

    private void sleepBackoff(int retryAttempt, long delayMillis, String reason) {
        log.warn("Gemini embedding API transient failure ({}); retry {} of {} in {} ms",
                reason, retryAttempt, properties.maxRetries(), delayMillis);
        try {
            sleeper.sleep(delayMillis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new EmbeddingException("Embedding generation interrupted during retry backoff", ex);
        }
    }

    private long nextDelay(long currentDelayMillis) {
        long scaled = Math.round(currentDelayMillis * properties.backoffMultiplier());
        return Math.min(properties.maxBackoffMillis(), Math.max(currentDelayMillis, scaled));
    }

    private String stripModelsPrefix(String model) {
        return model.startsWith("models/") ? model.substring("models/".length()) : model;
    }

    @FunctionalInterface
    interface BackoffSleeper {
        void sleep(long millis) throws InterruptedException;
    }

    record BatchEmbedContentsRequest(List<EmbedContentRequest> requests) {
    }

    record EmbedContentRequest(String model, Content content, int outputDimensionality) {
    }

    record Content(List<Part> parts) {
    }

    record Part(String text) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record BatchEmbedContentsResponse(List<ContentEmbedding> embeddings) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ContentEmbedding(float[] values) {
    }
}
