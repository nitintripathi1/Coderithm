package com.coderithm.app.ingestion.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.util.List;

@Validated
@ConfigurationProperties(prefix = "coderithm.ingestion")
public record IngestionProperties(
        @NotBlank
        String workspaceDir,

        @Positive
        int cloneTimeoutSeconds,

        @Positive
        long maxRepoSizeBytes,

        @Positive
        long maxFileSizeBytes,

        @Positive
        int maxFileCount,

        @Positive
        int executorCorePoolSize,

        @Positive
        int executorMaxPoolSize,

        @Min(0)
        int executorQueueCapacity,

        List<String> excludedDirectories,

        @NotNull
        @Valid
        ChunkingProperties chunking
) {
    private static final List<String> DEFAULT_EXCLUDED_DIRECTORIES = List.of(
            ".git",
            "node_modules",
            "target",
            "build",
            "dist",
            ".gradle",
            "vendor",
            ".idea",
            ".vscode",
            "__pycache__",
            ".next",
            "out",
            "coverage"
    );

    public IngestionProperties {
        if (excludedDirectories == null || excludedDirectories.isEmpty()) {
            excludedDirectories = DEFAULT_EXCLUDED_DIRECTORIES;
        } else {
            excludedDirectories = List.copyOf(excludedDirectories);
        }
    }

    public record ChunkingProperties(
            @Positive int maxChunkLines,
            @Min(0) int overlapLines,
            @Positive int maxChunkChars
    ) {
        public ChunkingProperties {
            if (overlapLines >= maxChunkLines) {
                overlapLines = Math.max(0, maxChunkLines / 4);
            }
        }
    }
}
