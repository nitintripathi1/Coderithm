package com.coderithm.app.rag.api.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record HybridSearchRequest(
        @NotBlank(message = "Query is required")
        @Size(max = 2000, message = "Query must be at most 2000 characters")
        String query,

        @Size(max = 50, message = "Language filter must be at most 50 characters")
        @Pattern(regexp = "^[A-Za-z0-9_+.-]*$", message = "Language filter contains invalid characters")
        String language,

        @Size(max = 500, message = "File path prefix must be at most 500 characters")
        @Pattern(regexp = "^(?!.*\\.\\.)[^\\x00-\\x1F\\x7F]*$", message = "File path prefix contains disallowed characters")
        String filePathPrefix,

        @Min(value = 1, message = "topK must be at least 1")
        @Max(value = 20, message = "topK must be at most 20")
        Integer topK
) {
}
