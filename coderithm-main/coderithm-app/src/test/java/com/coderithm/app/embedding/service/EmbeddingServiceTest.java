package com.coderithm.app.embedding.service;

import com.coderithm.app.embedding.config.GeminiEmbeddingProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EmbeddingServiceTest {

    @Mock
    private EmbeddingModel embeddingModel;

    private final GeminiEmbeddingProperties properties = new GeminiEmbeddingProperties(
            "gemini", "key", "https://generativelanguage.googleapis.com",
            "text-embedding-004", 768, 16, 10, 30, 3, 500, 2.0, 8000);

    @Test
    void batchesTextsAccordingToConfiguredBatchSize() {
        when(embeddingModel.call(any(EmbeddingRequest.class))).thenAnswer(inv -> {
            EmbeddingRequest req = inv.getArgument(0);
            List<Embedding> results = IntStream.range(0, req.getInstructions().size())
                    .mapToObj(i -> new Embedding(new float[768], i))
                    .toList();
            return new EmbeddingResponse(results);
        });

        EmbeddingService service = new EmbeddingService(embeddingModel, properties);
        List<String> texts = IntStream.range(0, 35).mapToObj(i -> "text-" + i).toList();

        List<float[]> vectors = service.embedTextsInBatches(texts);

        assertThat(vectors).hasSize(35);
        verify(embeddingModel, times(3)).call(any(EmbeddingRequest.class));
    }

    @Test
    void rejectsWrongDimensionsAndNonFiniteValues() {
        EmbeddingService service = new EmbeddingService(embeddingModel, properties);

        when(embeddingModel.call(any(EmbeddingRequest.class)))
                .thenReturn(new EmbeddingResponse(List.of(new Embedding(new float[512], 0))));
        assertThatThrownBy(() -> service.embedQuery("test query"))
                .isInstanceOf(EmbeddingException.class)
                .hasMessageContaining("768");

        float[] nanVec = new float[768];
        nanVec[0] = Float.NaN;
        when(embeddingModel.call(any(EmbeddingRequest.class)))
                .thenReturn(new EmbeddingResponse(List.of(new Embedding(nanVec, 0))));
        assertThatThrownBy(() -> service.embedUniqueTexts(Map.of("h1", "hello")))
                .isInstanceOf(EmbeddingException.class)
                .hasMessageContaining("non-finite");
    }
}
