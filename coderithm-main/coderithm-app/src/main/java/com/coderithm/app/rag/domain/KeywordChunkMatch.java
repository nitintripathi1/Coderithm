package com.coderithm.app.rag.domain;

import java.util.UUID;

public record KeywordChunkMatch(
        UUID chunkId,
        UUID repoId,
        String filePath,
        String language,
        int startLine,
        int endLine,
        String commitSha,
        String content,
        double score
) {
}
