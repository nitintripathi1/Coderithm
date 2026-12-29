package com.coderithm.app.embedding.service;

import com.coderithm.app.embedding.config.GeminiEmbeddingProperties;
import com.coderithm.app.observability.CoderithmMetrics;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingOptions;
import org.springframework.ai.embedding.EmbeddingOptionsBuilder;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class EmbeddingService {

    private final EmbeddingModel embeddingModel;
    private final GeminiEmbeddingProperties properties;
    private final CoderithmMetrics metrics;

    public EmbeddingService(EmbeddingModel embeddingModel, GeminiEmbeddingProperties properties) {
        this(embeddingModel, properties, new CoderithmMetrics());
    }

    @Autowired
    public EmbeddingService(EmbeddingModel embeddingModel,
                            GeminiEmbeddingProperties properties,
                            CoderithmMetrics metrics) {
        this.embeddingModel = embeddingModel;
        this.properties = properties;
        this.metrics = metrics;
    }

    public String configuredModel() {
        return properties.model();
    }

    public int dimensions() {
        return GeminiEmbeddingProperties.FIXED_DIMENSIONS;
    }

    public float[] embedQuery(String queryText) {
        if (queryText == null || queryText.isBlank()) {
            throw new EmbeddingException("Query text must not be blank");
        }
        List<float[]> vectors = embedTextsInBatches(List.of(queryText));
        if (vectors.size() != 1) {
            throw new EmbeddingException("Expected 1 embedding vector for query, got " + vectors.size());
        }
        return vectors.getFirst();
    }

    public Map<String, float[]> embedUniqueTexts(Map<String, String> hashToText) {
        if (hashToText == null || hashToText.isEmpty()) {
            return Map.of();
        }

        List<String> hashes = new ArrayList<>(hashToText.size());
        List<String> texts = new ArrayList<>(hashToText.size());
        for (Map.Entry<String, String> entry : hashToText.entrySet()) {
            hashes.add(entry.getKey());
            texts.add(entry.getValue());
        }

        List<float[]> vectors = embedTextsInBatches(texts);
        Map<String, float[]> result = new LinkedHashMap<>(hashes.size());
        for (int i = 0; i < hashes.size(); i++) {
            result.put(hashes.get(i), vectors.get(i));
        }
        return result;
    }

    public List<float[]> embedTextsInBatches(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }

        int batchSize = properties.batchSize();
        EmbeddingOptions options = EmbeddingOptionsBuilder.builder()
                .withModel(properties.model())
                .withDimensions(GeminiEmbeddingProperties.FIXED_DIMENSIONS)
                .build();

        List<float[]> allVectors = new ArrayList<>(texts.size());
        long totalEstimatedTokens = texts.stream().mapToLong(CoderithmMetrics::estimateTokens).sum();
        long startNanos = System.nanoTime();
        boolean success = false;
        try {
            for (int start = 0; start < texts.size(); start += batchSize) {
                int end = Math.min(texts.size(), start + batchSize);
                List<String> batch = texts.subList(start, end);

                EmbeddingResponse response = embeddingModel.call(new EmbeddingRequest(batch, options));
                validateBatchResponse(response, batch.size());

                List<Embedding> sorted = response.getResults().stream()
                        .sorted(Comparator.comparing(e -> e.getIndex() == null ? 0 : e.getIndex()))
                        .toList();

                for (Embedding embedding : sorted) {
                    float[] vector = embedding.getOutput();
                    validateVector(vector);
                    allVectors.add(vector);
                }
            }
            metrics.recordEmbeddingTokens(totalEstimatedTokens);
            success = true;
            return allVectors;
        } finally {
            metrics.recordEmbeddingLatency(System.nanoTime() - startNanos, texts.size(), success);
        }
    }

    private void validateBatchResponse(EmbeddingResponse response, int expectedSize) {
        if (response == null || response.getResults() == null || response.getResults().size() != expectedSize) {
            int actual = (response == null || response.getResults() == null) ? 0 : response.getResults().size();
            throw new EmbeddingException(
                    "Embedding provider returned " + actual + " vectors for batch of size " + expectedSize);
        }
    }

    private void validateVector(float[] vector) {
        if (vector == null || vector.length != GeminiEmbeddingProperties.FIXED_DIMENSIONS) {
            int actual = vector == null ? 0 : vector.length;
            throw new EmbeddingException(
                    "Embedding dimension mismatch: expected "
                            + GeminiEmbeddingProperties.FIXED_DIMENSIONS + ", got " + actual);
        }
        for (float v : vector) {
            if (!Float.isFinite(v)) {
                throw new EmbeddingException("Embedding vector contains non-finite numeric value");
            }
        }
    }
}
