package com.coderithm.app.agent.api.dto;

import com.coderithm.app.agent.domain.PendingAction;
import com.coderithm.app.agent.domain.PendingActionStatus;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public record PendingActionResponse(
        UUID id,
        UUID repoId,
        UUID conversationId,
        String toolName,
        Map<String, Object> arguments,
        String reason,
        PendingActionStatus status,
        Map<String, Object> result,
        String errorMessage,
        Instant createdAt,
        Instant reviewedAt,
        Instant executedAt
) {
    public static PendingActionResponse from(PendingAction entity) {
        return new PendingActionResponse(
                entity.getId(),
                entity.getRepoId(),
                entity.getConversationId(),
                entity.getToolName(),
                entity.getArguments(),
                entity.getReason(),
                entity.getStatus(),
                entity.getResult(),
                entity.getErrorMessage(),
                entity.getCreatedAt(),
                entity.getReviewedAt(),
                entity.getExecutedAt()
        );
    }
}
