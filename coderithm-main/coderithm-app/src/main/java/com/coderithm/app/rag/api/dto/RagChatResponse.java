package com.coderithm.app.rag.api.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record RagChatResponse(
        UUID conversationId,
        UUID messageId,
        String answer,
        boolean sufficientContext,
        List<CitationResponse> citations,
        List<RetrievedChunkResponse> retrievedChunks,
        Instant createdAt,
        DebugMetrics metrics
) {
    public RagChatResponse(UUID conversationId,
                           UUID messageId,
                           String answer,
                           boolean sufficientContext,
                           List<CitationResponse> citations,
                           List<RetrievedChunkResponse> retrievedChunks,
                           Instant createdAt) {
        this(conversationId, messageId, answer, sufficientContext, citations, retrievedChunks, createdAt, null);
    }

    public record DebugMetrics(
            String retrievalStrategy,
            boolean cacheHit,
            long latencyMs,
            long promptTokens,
            long completionTokens,
            long totalTokens
    ) {
    }
}
