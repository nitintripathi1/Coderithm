package com.coderithm.app.auth.security;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "coderithm.security.jwt")
public record JwtProperties(
        @NotBlank(message = "JWT secret must be configured via JWT_SECRET")
        String secret,

        @NotBlank
        String issuer,

        @Positive
        long accessTokenExpirationSeconds,

        @Positive
        long refreshTokenExpirationSeconds
) {
}
