package com.coderithm.app.rag.config;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "coderithm.rag.streaming")
public record RagStreamingProperties(
        @Positive
        long timeoutMillis
) {
}
