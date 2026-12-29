package com.coderithm.app.auth.security;

import com.coderithm.app.auth.domain.User;
import com.coderithm.app.common.security.AuthenticatedUser;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

@Service
public class JwtService {

    private static final int MIN_SECRET_BYTES = 32;
    private static final int MIN_DISTINCT_SECRET_BYTES = 8;
    private static final String CLAIM_EMAIL = "email";
    private static final String CLAIM_ROLE = "role";
    private static final String CLAIM_TOKEN_TYPE = "token_type";
    private static final String TOKEN_TYPE_ACCESS = "ACCESS";

    private final JwtProperties properties;
    private final SecretKey signingKey;
    private final Clock clock;

    public JwtService(JwtProperties properties, Clock clock) {
        String rawSecret = properties.secret() != null ? properties.secret().trim() : "";
        byte[] keyBytes = rawSecret.getBytes(StandardCharsets.UTF_8);
        if (keyBytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException(
                    "JWT secret must be at least " + MIN_SECRET_BYTES + " bytes for HS256");
        }
        validateSecretEntropy(rawSecret, keyBytes);
        this.properties = properties;
        this.signingKey = Keys.hmacShaKeyFor(keyBytes);
        this.clock = clock;
    }

    private static void validateSecretEntropy(String rawSecret, byte[] keyBytes) {
        String lower = rawSecret.toLowerCase(Locale.ROOT);
        if (lower.contains("replace-with") || lower.contains("changeme") || lower.contains("secret-placeholder")) {
            throw new IllegalStateException("JWT secret must not use an example/placeholder value");
        }
        Set<Byte> distinctBytes = new HashSet<>();
        for (byte b : keyBytes) {
            distinctBytes.add(b);
        }
        if (distinctBytes.size() < MIN_DISTINCT_SECRET_BYTES) {
            throw new IllegalStateException(
                    "JWT secret has insufficient entropy; use a high-entropy random secret");
        }
    }

    public String generateAccessToken(User user) {
        Instant now = clock.instant();
        Instant expiresAt = now.plusSeconds(properties.accessTokenExpirationSeconds());

        return Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject(user.getId().toString())
                .issuer(properties.issuer())
                .issuedAt(Date.from(now))
                .expiration(Date.from(expiresAt))
                .claim(CLAIM_EMAIL, user.getEmail())
                .claim(CLAIM_ROLE, user.getRole().name())
                .claim(CLAIM_TOKEN_TYPE, TOKEN_TYPE_ACCESS)
                .signWith(signingKey)
                .compact();
    }

    public AuthenticatedUser parseAndValidateAccessToken(String token) {
        Claims claims = Jwts.parser()
                .verifyWith(signingKey)
                .requireIssuer(properties.issuer())
                .clock(() -> Date.from(clock.instant()))
                .build()
                .parseSignedClaims(token)
                .getPayload();

        String tokenType = claims.get(CLAIM_TOKEN_TYPE, String.class);
        if (!TOKEN_TYPE_ACCESS.equals(tokenType)) {
            throw new JwtException("Invalid token type");
        }

        String subject = claims.getSubject();
        String email = claims.get(CLAIM_EMAIL, String.class);
        String role = claims.get(CLAIM_ROLE, String.class);

        if (subject == null || email == null || role == null) {
            throw new JwtException("Missing required claims");
        }

        return new AuthenticatedUser(UUID.fromString(subject), email, role);
    }

    public long getAccessTokenExpirationSeconds() {
        return properties.accessTokenExpirationSeconds();
    }
}
