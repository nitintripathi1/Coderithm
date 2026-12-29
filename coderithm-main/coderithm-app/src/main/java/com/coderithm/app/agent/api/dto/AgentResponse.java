package com.coderithm.app.agent.api.dto;

import com.coderithm.app.agent.domain.AgentRoute;
import com.coderithm.app.rag.api.dto.CitationResponse;
import com.coderithm.app.rag.api.dto.RagChatResponse;
import com.coderithm.app.rag.api.dto.RetrievedChunkResponse;

import java.util.List;
import java.util.UUID;

public record AgentResponse(
        AgentRoute route,
        UUID conversationId,
        String answer,
        boolean sufficientContext,
        List<CitationResponse> citations,
        List<ToolExecutionResponse> toolExecutions,
        List<PendingActionResponse> pendingActions,
        List<RetrievedChunkResponse> retrievedChunks,
        RagChatResponse.DebugMetrics metrics
) {
    public AgentResponse(AgentRoute route,
                         UUID conversationId,
                         String answer,
                         boolean sufficientContext,
                         List<CitationResponse> citations,
                         List<ToolExecutionResponse> toolExecutions,
                         List<PendingActionResponse> pendingActions) {
        this(route, conversationId, answer, sufficientContext, citations, toolExecutions, pendingActions, List.of(), null);
    }
}
