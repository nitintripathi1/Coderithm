package com.coderithm.app.embedding.domain;

import java.util.Map;
import java.util.UUID;

public record VectorChunkMatch(
        UUID chunkId,
        UUID repoId,
        String filePath,
        String language,
        int startLine,
        int endLine,
        String commitSha,
        String contentHash,
        String embeddingModel,
        double similarity,
        String content,
        Map<String, Object> metadata
) {
}
