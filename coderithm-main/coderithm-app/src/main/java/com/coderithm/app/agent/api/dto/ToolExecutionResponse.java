package com.coderithm.app.agent.api.dto;

import com.coderithm.app.agent.domain.ToolAuditOutcome;
import com.coderithm.app.agent.service.McpClientService;

import java.util.Map;

public record ToolExecutionResponse(
        String toolName,
        Map<String, Object> arguments,
        ToolAuditOutcome outcome,
        String output,
        long durationMs
) {
    public static ToolExecutionResponse from(McpClientService.ToolExecutionRecord record) {
        return new ToolExecutionResponse(
                record.toolName(),
                record.arguments(),
                record.outcome(),
                record.output(),
                record.durationMs()
        );
    }
}
