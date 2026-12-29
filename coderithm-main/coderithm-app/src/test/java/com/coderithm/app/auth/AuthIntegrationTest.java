package com.coderithm.app.auth;

import com.coderithm.app.AbstractIntegrationTest;
import com.coderithm.app.auth.api.dto.AuthResponse;
import com.coderithm.app.auth.api.dto.LoginRequest;
import com.coderithm.app.auth.api.dto.RefreshTokenRequest;
import com.coderithm.app.auth.api.dto.RegisterRequest;
import com.coderithm.app.auth.repository.RefreshTokenRepository;
import com.coderithm.app.auth.repository.UserRepository;
import com.coderithm.app.auth.security.JwtProperties;
import com.coderithm.app.auth.security.TokenHashUtil;
import com.coderithm.app.common.exception.ApiErrorResponse;
import com.coderithm.app.repo.repository.RepoJpaRepository;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AuthIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private RepoJpaRepository repoJpaRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JwtProperties jwtProperties;

    @BeforeEach
    void cleanDatabase() {
        repoJpaRepository.deleteAll();
        refreshTokenRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void registerCreatesUserHashesPasswordAndStoresHashedRefreshToken() {
        RegisterRequest request = new RegisterRequest("Alice@Coderithm.io", "SecurePass123", "Alice Developer");

        ResponseEntity<String> rawResponse = restTemplate.postForEntity("/api/auth/register", request, String.class);
        assertThat(rawResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(rawResponse.getBody()).doesNotContain("passwordHash");
        assertThat(rawResponse.getBody()).doesNotContain("SecurePass123");

        AuthResponse auth = restTemplate.postForEntity(
                "/api/auth/login",
                new LoginRequest("alice@coderithm.io", "SecurePass123"),
                AuthResponse.class).getBody();

        assertThat(auth).isNotNull();
        assertThat(auth.accessToken()).isNotBlank();
        assertThat(auth.refreshToken()).isNotBlank();
        assertThat(auth.tokenType()).isEqualTo("Bearer");
        assertThat(auth.user().email()).isEqualTo("alice@coderithm.io");

        String expectedHash = TokenHashUtil.sha256Hex(auth.refreshToken());
        Integer rawCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM refresh_tokens WHERE token_hash = ?",
                Integer.class,
                auth.refreshToken());
        Integer hashedCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM refresh_tokens WHERE token_hash = ?",
                Integer.class,
                expectedHash);

        assertThat(rawCount).isZero();
        assertThat(hashedCount).isEqualTo(1);
    }

    @Test
    void registerRejectsDuplicateEmailCaseInsensitively() {
        restTemplate.postForEntity(
                "/api/auth/register",
                new RegisterRequest("bob@coderithm.io", "SecurePass123", "Bob One"),
                AuthResponse.class);

        ResponseEntity<ApiErrorResponse> duplicate = restTemplate.postForEntity(
                "/api/auth/register",
                new RegisterRequest("BOB@coderithm.io", "SecurePass123", "Bob Two"),
                ApiErrorResponse.class);

        assertThat(duplicate.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(duplicate.getBody()).isNotNull();
        assertThat(duplicate.getBody().status()).isEqualTo(409);
    }

    @Test
    void loginRejectsInvalidCredentials() {
        restTemplate.postForEntity(
                "/api/auth/register",
                new RegisterRequest("carol@coderithm.io", "SecurePass123", "Carol"),
                AuthResponse.class);

        ResponseEntity<ApiErrorResponse> wrongPassword = restTemplate.postForEntity(
                "/api/auth/login",
                new LoginRequest("carol@coderithm.io", "WrongPassword"),
                ApiErrorResponse.class);
        assertThat(wrongPassword.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        ResponseEntity<ApiErrorResponse> unknownEmail = restTemplate.postForEntity(
                "/api/auth/login",
                new LoginRequest("nobody@coderithm.io", "SecurePass123"),
                ApiErrorResponse.class);
        assertThat(unknownEmail.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void refreshRotatesTokenAndRevokesFamilyOnReuse() {
        AuthResponse initial = restTemplate.postForEntity(
                "/api/auth/register",
                new RegisterRequest("dave@coderithm.io", "SecurePass123", "Dave"),
                AuthResponse.class).getBody();
        assertThat(initial).isNotNull();

        ResponseEntity<AuthResponse> rotatedResp = restTemplate.postForEntity(
                "/api/auth/refresh",
                new RefreshTokenRequest(initial.refreshToken()),
                AuthResponse.class);
        assertThat(rotatedResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        AuthResponse rotated = rotatedResp.getBody();
        assertThat(rotated).isNotNull();
        assertThat(rotated.refreshToken()).isNotEqualTo(initial.refreshToken());

        // Replay of old token must fail with 401 and revoke the entire family
        ResponseEntity<ApiErrorResponse> replayResp = restTemplate.postForEntity(
                "/api/auth/refresh",
                new RefreshTokenRequest(initial.refreshToken()),
                ApiErrorResponse.class);
        assertThat(replayResp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // Subsequent use of the rotated token must also fail because family was revoked
        ResponseEntity<ApiErrorResponse> compromisedFamilyResp = restTemplate.postForEntity(
                "/api/auth/refresh",
                new RefreshTokenRequest(rotated.refreshToken()),
                ApiErrorResponse.class);
        assertThat(compromisedFamilyResp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void refreshRejectsExpiredRefreshToken() {
        AuthResponse initial = restTemplate.postForEntity(
                "/api/auth/register",
                new RegisterRequest("eve@coderithm.io", "SecurePass123", "Eve"),
                AuthResponse.class).getBody();
        assertThat(initial).isNotNull();

        String hash = TokenHashUtil.sha256Hex(initial.refreshToken());
        jdbcTemplate.update(
                "UPDATE refresh_tokens SET expires_at = NOW() - INTERVAL '5 minutes' WHERE token_hash = ?",
                hash);

        ResponseEntity<ApiErrorResponse> response = restTemplate.postForEntity(
                "/api/auth/refresh",
                new RefreshTokenRequest(initial.refreshToken()),
                ApiErrorResponse.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        Boolean revoked = jdbcTemplate.queryForObject(
                "SELECT revoked FROM refresh_tokens WHERE token_hash = ?",
                Boolean.class,
                hash);
        assertThat(revoked).isTrue();
    }

    @Test
    void protectedEndpointsRejectMissingInvalidAndExpiredAccessTokens() {
        // Missing token
        ResponseEntity<ApiErrorResponse> missingToken = restTemplate.getForEntity(
                "/api/repos", ApiErrorResponse.class);
        assertThat(missingToken.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // Malformed token
        HttpHeaders malformedHeaders = new HttpHeaders();
        malformedHeaders.setBearerAuth("not.a.valid.jwt");
        ResponseEntity<ApiErrorResponse> malformedResp = restTemplate.exchange(
                "/api/repos", HttpMethod.GET, new HttpEntity<>(malformedHeaders), ApiErrorResponse.class);
        assertThat(malformedResp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // Expired token signed with the configured secret
        Instant past = Instant.now().minusSeconds(120);
        String expiredJwt = Jwts.builder()
                .subject(UUID.randomUUID().toString())
                .issuer(jwtProperties.issuer())
                .issuedAt(Date.from(past.minusSeconds(60)))
                .expiration(Date.from(past))
                .claim("email", "expired@coderithm.io")
                .claim("role", "USER")
                .claim("token_type", "ACCESS")
                .signWith(Keys.hmacShaKeyFor(jwtProperties.secret().getBytes(StandardCharsets.UTF_8)))
                .compact();

        HttpHeaders expiredHeaders = new HttpHeaders();
        expiredHeaders.setBearerAuth(expiredJwt);
        ResponseEntity<ApiErrorResponse> expiredResp = restTemplate.exchange(
                "/api/repos", HttpMethod.GET, new HttpEntity<>(expiredHeaders), ApiErrorResponse.class);
        assertThat(expiredResp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }
}
