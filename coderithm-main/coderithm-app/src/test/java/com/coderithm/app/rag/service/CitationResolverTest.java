package com.coderithm.app.rag.service;

import com.coderithm.app.rag.domain.RetrievedChunk;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CitationResolverTest {

    private final CitationResolver resolver = new CitationResolver(new ObjectMapper());

    @Test
    void resolvesValidChunkIdsToExactFileAndLineRangesAndDropsHallucinatedIds() {
        UUID repoId = UUID.randomUUID();
        UUID chunk1 = UUID.randomUUID();
        UUID chunk2 = UUID.randomUUID();
        UUID hallucinated = UUID.randomUUID();

        List<RetrievedChunk> retrieved = List.of(
                chunk(chunk1, repoId, "src/main/java/AuthService.java", 12, 48, "sha-1"),
                chunk(chunk2, repoId, "src/main/java/JwtService.java", 5, 30, "sha-2")
        );

        String rawModelOutput = """
                ```json
                {
                  "answer": "AuthService issues JWT tokens via JwtService.",
                  "sufficientContext": true,
                  "citedChunkIds": ["%s", "%s", "%s", "not-a-uuid", "%s"]
                }
                ```
                """.formatted(chunk1, hallucinated, chunk2, chunk1);

        CitationResolver.ResolvedAnswer resolved = resolver.resolve(rawModelOutput, retrieved);

        assertThat(resolved.sufficientContext()).isTrue();
        assertThat(resolved.answer()).isEqualTo("AuthService issues JWT tokens via JwtService.");
        assertThat(resolved.citations()).hasSize(2);
        assertThat(resolved.citations().get(0).chunkId()).isEqualTo(chunk1);
        assertThat(resolved.citations().get(0).filePath()).isEqualTo("src/main/java/AuthService.java");
        assertThat(resolved.citations().get(0).startLine()).isEqualTo(12);
        assertThat(resolved.citations().get(0).endLine()).isEqualTo(48);
        assertThat(resolved.citations().get(1).chunkId()).isEqualTo(chunk2);
    }

    @Test
    void clearsCitationsWhenSufficientContextIsFalse() {
        UUID repoId = UUID.randomUUID();
        UUID chunk1 = UUID.randomUUID();

        String rawModelOutput = """
                {
                  "answer": "The retrieved context does not specify Stripe billing secrets.",
                  "sufficientContext": false,
                  "citedChunkIds": ["%s"]
                }
                """.formatted(chunk1);

        CitationResolver.ResolvedAnswer resolved = resolver.resolve(
                rawModelOutput,
                List.of(chunk(chunk1, repoId, "AuthService.java", 1, 10, "sha")));

        assertThat(resolved.sufficientContext()).isFalse();
        assertThat(resolved.citations()).isEmpty();
        assertThat(resolved.answer()).contains("does not specify");
    }

    @Test
    void returnsInsufficientFallbackWhenNoChunksWereRetrieved() {
        CitationResolver.ResolvedAnswer resolved = resolver.resolve(
                "{\"answer\":\"Invented answer\",\"sufficientContext\":true,\"citedChunkIds\":[]}",
                List.of());

        assertThat(resolved.sufficientContext()).isFalse();
        assertThat(resolved.citations()).isEmpty();
        assertThat(resolved.answer()).isEqualTo(CitationResolver.INSUFFICIENT_CONTEXT_FALLBACK);
    }

    @Test
    void neverFabricatesCitationsWhenModelReturnsMalformedJson() {
        UUID chunk1 = UUID.randomUUID();
        CitationResolver.ResolvedAnswer resolved = resolver.resolve(
                "Plain unformatted response citing FakeFile.java:999",
                List.of(chunk(chunk1, UUID.randomUUID(), "Real.java", 1, 5, "sha")));

        assertThat(resolved.sufficientContext()).isFalse();
        assertThat(resolved.citations()).isEmpty();
    }

    private RetrievedChunk chunk(UUID id, UUID repoId, String path, int start, int end, String sha) {
        return new RetrievedChunk(id, repoId, path, "java", start, end, sha, "code", 1, 1, 0.9, 2.0, 0.03);
    }
}
