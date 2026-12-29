package com.coderithm.app.auth.security;

import com.coderithm.app.auth.domain.User;
import com.coderithm.app.auth.domain.UserRole;
import com.coderithm.app.common.security.AuthenticatedUser;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtServiceTest {

    private static final String VALID_SECRET = "test-jwt-secret-key-must-be-at-least-32-bytes-long";

    @Test
    void generateAndParseAccessTokenSucceeds() {
        Instant now = Instant.parse("2026-11-28T04:00:00Z");
        Clock fixedClock = Clock.fixed(now, ZoneOffset.UTC);
        JwtProperties props = new JwtProperties(VALID_SECRET, "coderithm", 900, 604800);
        JwtService jwtService = new JwtService(props, fixedClock);

        User user = new User("dev@coderithm.io", "hashed", "Dev User", UserRole.USER);
        UUID userId = UUID.randomUUID();
        ReflectionTestUtils.setField(user, "id", userId);

        String token = jwtService.generateAccessToken(user);
        AuthenticatedUser parsed = jwtService.parseAndValidateAccessToken(token);

        assertThat(parsed.userId()).isEqualTo(userId);
        assertThat(parsed.email()).isEqualTo("dev@coderithm.io");
        assertThat(parsed.role()).isEqualTo("USER");
    }

    @Test
    void parseThrowsExpiredJwtExceptionWhenTokenExpired() {
        Instant issuedAt = Instant.parse("2026-11-28T04:00:00Z");
        JwtProperties props = new JwtProperties(VALID_SECRET, "coderithm", 60, 604800);
        JwtService issuerService = new JwtService(props, Clock.fixed(issuedAt, ZoneOffset.UTC));

        User user = new User("dev@coderithm.io", "hashed", "Dev User", UserRole.USER);
        ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
        String token = issuerService.generateAccessToken(user);

        JwtService validatorLater = new JwtService(
                props, Clock.fixed(issuedAt.plusSeconds(120), ZoneOffset.UTC));

        assertThatThrownBy(() -> validatorLater.parseAndValidateAccessToken(token))
                .isInstanceOf(ExpiredJwtException.class);
    }

    @Test
    void parseRejectsTokenSignedWithDifferentSecret() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-11-28T04:00:00Z"), ZoneOffset.UTC);
        JwtService serviceA = new JwtService(
                new JwtProperties(VALID_SECRET, "coderithm", 900, 604800), fixedClock);
        JwtService serviceB = new JwtService(
                new JwtProperties("another-completely-different-32-byte-secret-key", "coderithm", 900, 604800),
                fixedClock);

        User user = new User("dev@coderithm.io", "hashed", "Dev User", UserRole.USER);
        ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
        String token = serviceA.generateAccessToken(user);

        assertThatThrownBy(() -> serviceB.parseAndValidateAccessToken(token))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void constructorRejectsShortSecret() {
        JwtProperties shortProps = new JwtProperties("too-short", "coderithm", 900, 604800);
        assertThatThrownBy(() -> new JwtService(shortProps, Clock.systemUTC()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32 bytes");
    }
}
