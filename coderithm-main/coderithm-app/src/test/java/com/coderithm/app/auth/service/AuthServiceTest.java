package com.coderithm.app.auth.service;

import com.coderithm.app.auth.api.dto.AuthResponse;
import com.coderithm.app.auth.api.dto.LoginRequest;
import com.coderithm.app.auth.api.dto.RefreshTokenRequest;
import com.coderithm.app.auth.api.dto.RegisterRequest;
import com.coderithm.app.auth.domain.RefreshToken;
import com.coderithm.app.auth.domain.User;
import com.coderithm.app.auth.domain.UserRole;
import com.coderithm.app.auth.repository.RefreshTokenRepository;
import com.coderithm.app.auth.repository.UserRepository;
import com.coderithm.app.auth.security.JwtProperties;
import com.coderithm.app.auth.security.JwtService;
import com.coderithm.app.auth.security.TokenHashUtil;
import com.coderithm.app.common.exception.ConflictException;
import com.coderithm.app.common.exception.UnauthorizedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private RefreshTokenRepository refreshTokenRepository;

    private PasswordEncoder passwordEncoder;
    private JwtService jwtService;
    private JwtProperties jwtProperties;
    private Instant now;
    private AuthService authService;

    @BeforeEach
    void setUp() {
        now = Instant.parse("2026-11-28T04:00:00Z");
        Clock fixedClock = Clock.fixed(now, ZoneOffset.UTC);
        passwordEncoder = new BCryptPasswordEncoder();
        jwtProperties = new JwtProperties(
                "unit-test-jwt-secret-key-must-be-at-least-32-bytes",
                "coderithm",
                900,
                604800);
        jwtService = new JwtService(jwtProperties, fixedClock);
        authService = new AuthService(
                userRepository, refreshTokenRepository, passwordEncoder, jwtService, jwtProperties, fixedClock);
    }

    @Test
    void registerHashesPasswordAndStoresHashedRefreshToken() {
        when(userRepository.existsByEmail("alice@coderithm.io")).thenReturn(false);
        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            ReflectionTestUtils.setField(u, "id", UUID.randomUUID());
            return u;
        });
        when(refreshTokenRepository.save(any(RefreshToken.class))).thenAnswer(inv -> {
            RefreshToken rt = inv.getArgument(0);
            ReflectionTestUtils.setField(rt, "id", UUID.randomUUID());
            return rt;
        });

        AuthResponse response = authService.register(
                new RegisterRequest("  Alice@Coderithm.io ", "StrongPass123", "Alice Smith"));

        assertThat(response.user().email()).isEqualTo("alice@coderithm.io");
        assertThat(response.user().role()).isEqualTo(UserRole.USER);
        assertThat(response.tokenType()).isEqualTo("Bearer");
        assertThat(response.refreshToken()).isNotBlank();

        ArgumentCaptor<User> userCaptor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(userCaptor.capture());
        assertThat(passwordEncoder.matches("StrongPass123", userCaptor.getValue().getPasswordHash())).isTrue();

        ArgumentCaptor<RefreshToken> tokenCaptor = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenRepository).save(tokenCaptor.capture());
        assertThat(tokenCaptor.getValue().getTokenHash())
                .isEqualTo(TokenHashUtil.sha256Hex(response.refreshToken()))
                .isNotEqualTo(response.refreshToken());
    }

    @Test
    void registerThrowsConflictWhenEmailAlreadyExists() {
        when(userRepository.existsByEmail("alice@coderithm.io")).thenReturn(true);

        assertThatThrownBy(() -> authService.register(
                new RegisterRequest("alice@coderithm.io", "StrongPass123", "Alice")))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void loginThrowsUnauthorizedOnInvalidPassword() {
        User user = new User("alice@coderithm.io", passwordEncoder.encode("CorrectPass1"), "Alice", UserRole.USER);
        when(userRepository.findByEmail("alice@coderithm.io")).thenReturn(Optional.of(user));

        assertThatThrownBy(() -> authService.login(new LoginRequest("alice@coderithm.io", "WrongPass")))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessage("Invalid email or password");
    }

    @Test
    void refreshRevokesTokenFamilyOnReuse() {
        User user = new User("alice@coderithm.io", "hash", "Alice", UserRole.USER);
        ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
        UUID familyId = UUID.randomUUID();
        RefreshToken revokedToken = new RefreshToken(
                user,
                TokenHashUtil.sha256Hex("reused-raw-token"),
                familyId,
                now.plusSeconds(3600),
                now.minusSeconds(60));
        revokedToken.revoke(now.minusSeconds(10), UUID.randomUUID());

        when(refreshTokenRepository.findByTokenHash(TokenHashUtil.sha256Hex("reused-raw-token")))
                .thenReturn(Optional.of(revokedToken));

        assertThatThrownBy(() -> authService.refresh(new RefreshTokenRequest("reused-raw-token")))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessage("Refresh token has been revoked");

        verify(refreshTokenRepository).revokeFamily(familyId, now);
    }

    @Test
    void refreshRejectsExpiredToken() {
        User user = new User("alice@coderithm.io", "hash", "Alice", UserRole.USER);
        ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
        RefreshToken expiredToken = new RefreshToken(
                user,
                TokenHashUtil.sha256Hex("expired-raw-token"),
                UUID.randomUUID(),
                now.minusSeconds(1),
                now.minusSeconds(3600));

        when(refreshTokenRepository.findByTokenHash(TokenHashUtil.sha256Hex("expired-raw-token")))
                .thenReturn(Optional.of(expiredToken));

        assertThatThrownBy(() -> authService.refresh(new RefreshTokenRequest("expired-raw-token")))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessage("Refresh token has expired");

        assertThat(expiredToken.isRevoked()).isTrue();
    }
}
