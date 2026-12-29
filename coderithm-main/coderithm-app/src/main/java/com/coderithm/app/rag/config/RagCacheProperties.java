package com.coderithm.app.rag.config;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "coderithm.rag.cache")
public record RagCacheProperties(
        boolean enabled,

        @Positive
        long ttlSeconds
) {
}
