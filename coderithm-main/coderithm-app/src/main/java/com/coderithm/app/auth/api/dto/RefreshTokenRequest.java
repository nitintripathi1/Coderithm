package com.coderithm.app.auth.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RefreshTokenRequest(
        @NotBlank(message = "Refresh token is required")
        @Size(min = 16, max = 512, message = "Refresh token length is invalid")
        String refreshToken
) {
}
