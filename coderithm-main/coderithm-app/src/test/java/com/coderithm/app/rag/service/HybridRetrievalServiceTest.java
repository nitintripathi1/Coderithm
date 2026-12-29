package com.coderithm.app.rag.service;

import com.coderithm.app.embedding.domain.VectorChunkMatch;
import com.coderithm.app.rag.config.RagProperties;
import com.coderithm.app.rag.domain.KeywordChunkMatch;
import com.coderithm.app.rag.domain.RetrievedChunk;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class HybridRetrievalServiceTest {

    private final HybridRetrievalService service = new HybridRetrievalService(
            null,
            null,
            null,
            new RagProperties(20, 20, 5, 60, 6));

    @Test
    void mergesVectorAndKeywordCandidatesUsingExactRrfFormulaAndLimitsTopK() {
        UUID repoId = UUID.randomUUID();
        UUID chunkA = UUID.randomUUID();
        UUID chunkB = UUID.randomUUID();
        UUID chunkC = UUID.randomUUID();
        UUID chunkD = UUID.randomUUID();

        List<VectorChunkMatch> vectorMatches = List.of(
                vectorMatch(chunkA, repoId, "A.java", 0.91),
                vectorMatch(chunkB, repoId, "B.java", 0.85),
                vectorMatch(chunkC, repoId, "C.java", 0.72)
        );
        List<KeywordChunkMatch> keywordMatches = List.of(
                keywordMatch(chunkB, repoId, "B.java", 3.5),
                keywordMatch(chunkD, repoId, "D.java", 2.9),
                keywordMatch(chunkA, repoId, "A.java", 1.1)
        );

        List<RetrievedChunk> fused = service.mergeWithRrf(vectorMatches, keywordMatches, 60, 3);

        assertThat(fused).hasSize(3);

        // chunkA: vector rank 1 (1/61) + keyword rank 3 (1/63) = 0.032266...
        // chunkB: vector rank 2 (1/62) + keyword rank 1 (1/61) = 0.032522...
        // chunkD: keyword rank 2 (1/62) = 0.016129... (tied in rank-score basis vs chunkC 1/63)
        assertThat(fused.get(0).chunkId()).isEqualTo(chunkB);
        assertThat(fused.get(0).vectorRank()).isEqualTo(2);
        assertThat(fused.get(0).keywordRank()).isEqualTo(1);
        assertThat(fused.get(0).rrfScore()).isCloseTo(1.0 / 62 + 1.0 / 61, within(1e-9));

        assertThat(fused.get(1).chunkId()).isEqualTo(chunkA);
        assertThat(fused.get(1).vectorRank()).isEqualTo(1);
        assertThat(fused.get(1).keywordRank()).isEqualTo(3);
        assertThat(fused.get(1).rrfScore()).isCloseTo(1.0 / 61 + 1.0 / 63, within(1e-9));

        assertThat(fused.get(2).chunkId()).isEqualTo(chunkD);
        assertThat(fused.get(2).vectorRank()).isNull();
        assertThat(fused.get(2).keywordRank()).isEqualTo(2);
        assertThat(fused.get(2).rrfScore()).isCloseTo(1.0 / 62, within(1e-9));
    }

    @Test
    void supportsDisjointAndEmptyLists() {
        UUID repoId = UUID.randomUUID();
        UUID chunkOnlyKeyword = UUID.randomUUID();

        List<RetrievedChunk> results = service.mergeWithRrf(
                List.of(),
                List.of(keywordMatch(chunkOnlyKeyword, repoId, "Only.java", 2.0)),
                60,
                5);

        assertThat(results).hasSize(1);
        assertThat(results.getFirst().chunkId()).isEqualTo(chunkOnlyKeyword);
        assertThat(results.getFirst().rrfScore()).isCloseTo(1.0 / 61, within(1e-9));
    }

    private VectorChunkMatch vectorMatch(UUID id, UUID repoId, String path, double sim) {
        return new VectorChunkMatch(id, repoId, path, "java", 1, 10, "abc", "hash", "text-embedding-004", sim, "code", Map.of());
    }

    private KeywordChunkMatch keywordMatch(UUID id, UUID repoId, String path, double score) {
        return new KeywordChunkMatch(id, repoId, path, "java", 1, 10, "abc", "code", score);
    }
}
