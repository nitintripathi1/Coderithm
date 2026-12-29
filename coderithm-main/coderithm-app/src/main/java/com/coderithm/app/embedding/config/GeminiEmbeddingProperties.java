package com.coderithm.app.embedding.config;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "coderithm.ai.embedding")
public record GeminiEmbeddingProperties(
        @NotBlank
        String provider,

        String apiKey,

        @NotBlank
        String baseUrl,

        @NotBlank
        String model,

        @Min(768)
        @Max(768)
        int dimensions,

        @Min(16)
        @Max(32)
        int batchSize,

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
    public static final int FIXED_DIMENSIONS = 768;

    public GeminiEmbeddingProperties {
        if (dimensions != FIXED_DIMENSIONS) {
            throw new IllegalArgumentException(
                    "Embedding dimensions are fixed at " + FIXED_DIMENSIONS + ", got: " + dimensions);
        }
        if (maxBackoffMillis < initialBackoffMillis) {
            maxBackoffMillis = initialBackoffMillis;
        }
    }
}
