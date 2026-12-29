package com.coderithm.app.embedding;

import com.coderithm.app.embedding.config.GeminiEmbeddingProperties;
import com.coderithm.app.embedding.service.EmbeddingException;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.embedding.EmbeddingResponseMetadata;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Deterministic 768-dimensional Spring AI EmbeddingModel for integration tests.
 * Maps text tokens into a normalized 768-d bag-of-trigrams/words vector so
 * semantically similar texts yield high cosine similarity without external API calls.
 */
public class DeterministicTestEmbeddingModel implements EmbeddingModel {

    private final GeminiEmbeddingProperties properties;
    private final List<Integer> recordedBatchSizes = new CopyOnWriteArrayList<>();
    private final List<String> recordedTexts = new CopyOnWriteArrayList<>();
    private final AtomicReference<RuntimeException> nextFailure = new AtomicReference<>();

    public DeterministicTestEmbeddingModel(GeminiEmbeddingProperties properties) {
        this.properties = properties;
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        RuntimeException failure = nextFailure.getAndSet(null);
        if (failure != null) {
            throw failure;
        }

        List<String> instructions = request.getInstructions();
        if (instructions == null || instructions.isEmpty()) {
            throw new EmbeddingException("Embedding instructions must not be empty");
        }

        recordedBatchSizes.add(instructions.size());
        recordedTexts.addAll(instructions);

        List<Embedding> embeddings = new ArrayList<>(instructions.size());
        for (int i = 0; i < instructions.size(); i++) {
            embeddings.add(new Embedding(deterministicVector(instructions.get(i)), i));
        }

        EmbeddingResponseMetadata metadata = new EmbeddingResponseMetadata();
        metadata.setModel(properties.model());
        return new EmbeddingResponse(embeddings, metadata);
    }

    @Override
    public float[] embed(Document document) {
        return embed(document.getText());
    }

    @Override
    public int dimensions() {
        return GeminiEmbeddingProperties.FIXED_DIMENSIONS;
    }

    public void reset() {
        recordedBatchSizes.clear();
        recordedTexts.clear();
        nextFailure.set(null);
    }

    public void failNextCallWith(RuntimeException exception) {
        nextFailure.set(exception);
    }

    public List<Integer> getRecordedBatchSizes() {
        return List.copyOf(recordedBatchSizes);
    }

    public List<String> getRecordedTexts() {
        return List.copyOf(recordedTexts);
    }

    static float[] deterministicVector(String text) {
        float[] vec = new float[GeminiEmbeddingProperties.FIXED_DIMENSIONS];
        String normalized = text.toLowerCase(Locale.ROOT).trim();
        String[] tokens = normalized.split("[^a-z0-9_]+");
        for (String token : tokens) {
            if (token.isEmpty()) {
                continue;
            }
            int bucket = Math.floorMod(token.hashCode(), GeminiEmbeddingProperties.FIXED_DIMENSIONS);
            vec[bucket] += 1.0f;

            byte[] bytes = token.getBytes(StandardCharsets.UTF_8);
            for (int i = 0; i + 2 < bytes.length; i++) {
                int trigramHash = (bytes[i] * 31 + bytes[i + 1]) * 31 + bytes[i + 2];
                int triBucket = Math.floorMod(trigramHash, GeminiEmbeddingProperties.FIXED_DIMENSIONS);
                vec[triBucket] += 0.35f;
            }
        }

        double normSq = 0.0;
        for (float v : vec) {
            normSq += v * v;
        }
        if (normSq == 0.0) {
            vec[0] = 1.0f;
            return vec;
        }
        float norm = (float) Math.sqrt(normSq);
        for (int i = 0; i < vec.length; i++) {
            vec[i] /= norm;
        }
        return vec;
    }
}
