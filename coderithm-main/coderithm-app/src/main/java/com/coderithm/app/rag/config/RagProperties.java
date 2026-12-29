package com.coderithm.app.rag.config;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "coderithm.rag.retrieval")
public record RagProperties(
        @Positive
        int vectorTopK,

        @Positive
        int keywordTopK,

        @Positive
        int finalTopK,

        @Positive
        int rrfK,

        @Positive
        int maxHistoryMessages
) {
}
