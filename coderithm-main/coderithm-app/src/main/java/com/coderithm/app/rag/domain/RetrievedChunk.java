package com.coderithm.app.rag.domain;

import java.util.UUID;

public record RetrievedChunk(
        UUID chunkId,
        UUID repoId,
        String filePath,
        String language,
        int startLine,
        int endLine,
        String commitSha,
        String content,
        Integer vectorRank,
        Integer keywordRank,
        Double vectorSimilarity,
        Double keywordScore,
        double rrfScore
) {
}
