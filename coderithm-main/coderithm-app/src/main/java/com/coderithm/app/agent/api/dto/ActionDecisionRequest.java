package com.coderithm.app.agent.api.dto;

import jakarta.validation.constraints.Size;

public record ActionDecisionRequest(
        @Size(max = 1000, message = "Decision reason must be at most 1000 characters")
        String reason
) {
}
