package com.coderithm.app.agent.api.dto;

import com.coderithm.app.agent.domain.AgentRoute;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public record AgentRequest(
        @NotNull(message = "Repository ID is required")
        UUID repoId,

        @NotBlank(message = "Prompt is required")
        @Size(max = 4000, message = "Prompt must be at most 4000 characters")
        String question,

        UUID conversationId,

        AgentRoute routeHint,

        @Size(max = 50, message = "Language filter must be at most 50 characters")
        @Pattern(regexp = "^[A-Za-z0-9_+.-]*$", message = "Language filter contains invalid characters")
        String language,

        @Size(max = 500, message = "File path prefix must be at most 500 characters")
        @Pattern(regexp = "^(?!.*\\.\\.)[^\\x00-\\x1F\\x7F]*$", message = "File path prefix contains disallowed characters")
        String filePathPrefix
) {
}
