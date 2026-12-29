package com.coderithm.app.security;

import com.coderithm.app.AbstractIntegrationTest;
import com.coderithm.app.auth.api.dto.LoginRequest;
import com.coderithm.app.auth.api.dto.RegisterRequest;
import com.coderithm.app.auth.repository.RefreshTokenRepository;
import com.coderithm.app.auth.repository.UserRepository;
import com.coderithm.app.common.exception.ApiErrorResponse;
import com.coderithm.app.repo.repository.RepoJpaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

@TestPropertySource(properties = {
        "coderithm.security.auth-rate-limit.enabled=true",
        "coderithm.security.auth-rate-limit.capacity=2",
        "coderithm.security.auth-rate-limit.refill-tokens=2",
        "coderithm.security.auth-rate-limit.refill-period-seconds=60"
})
class AuthRateLimitingIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private RepoJpaRepository repoJpaRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private UserRepository userRepository;

    @BeforeEach
    void cleanUp() {
        var connFactory = stringRedisTemplate.getConnectionFactory();
        if (connFactory != null) {
            try (var conn = connFactory.getConnection()) {
                conn.serverCommands().flushDb();
            }
        }
        repoJpaRepository.deleteAll();
        refreshTokenRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void enforcesRedisRateLimitOnAuthEndpoints() {
        HttpHeaders clientAHeaders = new HttpHeaders();
        clientAHeaders.set("X-Forwarded-For", "198.51.100.10");

        for (int i = 0; i < 2; i++) {
            ResponseEntity<ApiErrorResponse> attempt = restTemplate.postForEntity(
                    "/api/auth/login",
                    new HttpEntity<>(new LoginRequest("missing@coderithm.io", "WrongPassword123"), clientAHeaders),
                    ApiErrorResponse.class);
            assertThat(attempt.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        }

        ResponseEntity<ApiErrorResponse> limited = restTemplate.postForEntity(
                "/api/auth/login",
                new HttpEntity<>(new LoginRequest("missing@coderithm.io", "WrongPassword123"), clientAHeaders),
                ApiErrorResponse.class);
        assertThat(limited.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(limited.getHeaders().getFirst("Retry-After")).isNotBlank();
        assertThat(limited.getBody()).isNotNull();
        assertThat(limited.getBody().message()).contains("Too many authentication attempts");

        // Different client IP has an isolated bucket
        HttpHeaders clientBHeaders = new HttpHeaders();
        clientBHeaders.set("X-Forwarded-For", "198.51.100.11");
        ResponseEntity<String> clientBRegister = restTemplate.postForEntity(
                "/api/auth/register",
                new HttpEntity<>(new RegisterRequest("isolated-ip@coderithm.io", "SecurePass123", "Isolated User"), clientBHeaders),
                String.class);
        assertThat(clientBRegister.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }
}
