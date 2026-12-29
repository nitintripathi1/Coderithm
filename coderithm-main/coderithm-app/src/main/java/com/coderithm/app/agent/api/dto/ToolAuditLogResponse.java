package com.coderithm.app.agent.api.dto;

import com.coderithm.app.agent.domain.ToolAuditActionType;
import com.coderithm.app.agent.domain.ToolAuditLog;
import com.coderithm.app.agent.domain.ToolAuditOutcome;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public record ToolAuditLogResponse(
        UUID id,
        UUID repoId,
        UUID pendingActionId,
        String toolName,
        ToolAuditActionType actionType,
        Map<String, Object> arguments,
        ToolAuditOutcome outcome,
        String resultSummary,
        String errorMessage,
        long durationMs,
        Instant createdAt
) {
    public static ToolAuditLogResponse from(ToolAuditLog log) {
        return new ToolAuditLogResponse(
                log.getId(),
                log.getRepoId(),
                log.getPendingActionId(),
                log.getToolName(),
                log.getActionType(),
                log.getArguments(),
                log.getOutcome(),
                log.getResultSummary(),
                log.getErrorMessage(),
                log.getDurationMs(),
                log.getCreatedAt()
        );
    }
}
