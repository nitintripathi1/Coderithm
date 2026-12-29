package com.coderithm.app.auth.security;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "coderithm.security.auth-rate-limit")
public record AuthRateLimitProperties(
        boolean enabled,

        @Positive
        long capacity,

        @Positive
        long refillTokens,

        @Positive
        long refillPeriodSeconds
) {
}
