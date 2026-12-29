package com.coderithm.mcp.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "coderithm.mcp.github")
public record McpGitHubProperties(
        @NotBlank
        String baseUrl,

        String token,

        @Positive
        int connectTimeoutSeconds,

        @Positive
        int readTimeoutSeconds
) {
}
