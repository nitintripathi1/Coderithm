package com.coderithm.mcp.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "coderithm.mcp.sql")
public record McpSqlProperties(
        @Positive
        int statementTimeoutMs,

        @Positive
        @Max(200)
        int maxRows
) {
}
