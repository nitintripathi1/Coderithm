package com.coderithm.app.agent.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "coderithm.mcp")
public record McpAgentProperties(
        boolean enabled,

        @NotBlank
        String serverUrl,

        @Positive
        int requestTimeoutSeconds
) {
}
