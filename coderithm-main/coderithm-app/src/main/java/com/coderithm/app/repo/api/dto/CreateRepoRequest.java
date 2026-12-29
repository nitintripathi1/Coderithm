package com.coderithm.app.repo.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CreateRepoRequest(
        @NotBlank(message = "GitHub URL is required")
        @Size(max = 500, message = "GitHub URL must not exceed 500 characters")
        @Pattern(
                regexp = "^https://github\\.com/(?!\\.\\.?$)[A-Za-z0-9_.-]+/(?!\\.\\.?$)[A-Za-z0-9_.-]+(?:\\.git)?/?$",
                message = "Must be a valid GitHub repository HTTPS URL (e.g. https://github.com/owner/repo)"
        )
        String githubUrl,

        @Size(max = 150, message = "Repository name must not exceed 150 characters")
        @Pattern(regexp = "^[^\\x00-\\x1F\\x7F]*$", message = "Repository name contains invalid control characters")
        String name,

        @Size(max = 100, message = "Default branch must not exceed 100 characters")
        @Pattern(regexp = "^[A-Za-z0-9._/-]*$", message = "Default branch contains invalid characters")
        String defaultBranch,

        @Size(max = 1000, message = "Description must not exceed 1000 characters")
        @Pattern(regexp = "^[^\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]*$", message = "Description contains invalid control characters")
        String description
) {
}
