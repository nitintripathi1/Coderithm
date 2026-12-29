package com.coderithm.app.rag.config;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "coderithm.ai.chat")
public record GroqChatProperties(
        @NotBlank
        String provider,

        String apiKey,

        @NotBlank
        String baseUrl,

        @NotBlank
        String model,

        @DecimalMin("0.0")
        double temperature,

        @Positive
        int maxTokens,

        @Positive
        int connectTimeoutSeconds,

        @Positive
        int readTimeoutSeconds,

        @PositiveOrZero
        int maxRetries,

        @Positive
        long initialBackoffMillis,

        @DecimalMin("1.0")
        double backoffMultiplier,

        @Positive
        long maxBackoffMillis
) {
    public GroqChatProperties {
        if (maxBackoffMillis < initialBackoffMillis) {
            maxBackoffMillis = initialBackoffMillis;
        }
    }
}
