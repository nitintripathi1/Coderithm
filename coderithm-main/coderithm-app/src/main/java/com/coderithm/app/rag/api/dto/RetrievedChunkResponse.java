package com.coderithm.app.rag.api.dto;

import com.coderithm.app.rag.domain.RetrievedChunk;

import java.util.UUID;

public record RetrievedChunkResponse(
        UUID chunkId,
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
    public static RetrievedChunkResponse from(RetrievedChunk chunk) {
        return fromSanitized(chunk, chunk.content());
    }

    public static RetrievedChunkResponse fromSanitized(RetrievedChunk chunk, String sanitizedContent) {
        return new RetrievedChunkResponse(
                chunk.chunkId(),
                chunk.filePath(),
                chunk.language(),
                chunk.startLine(),
                chunk.endLine(),
                chunk.commitSha(),
                sanitizedContent,
                chunk.vectorRank(),
                chunk.keywordRank(),
                chunk.vectorSimilarity(),
                chunk.keywordScore(),
                chunk.rrfScore()
        );
    }
}
