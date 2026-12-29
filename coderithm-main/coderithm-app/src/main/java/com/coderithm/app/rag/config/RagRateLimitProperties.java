package com.coderithm.app.rag.config;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "coderithm.rag.rate-limit")
public record RagRateLimitProperties(
        boolean enabled,

        @Positive
        long capacity,

        @Positive
        long refillTokens,

        @Positive
        long refillPeriodSeconds
) {
}
