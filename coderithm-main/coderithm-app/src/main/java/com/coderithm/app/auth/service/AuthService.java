package com.coderithm.app.auth.service;

import com.coderithm.app.auth.api.dto.AuthResponse;
import com.coderithm.app.auth.api.dto.LoginRequest;
import com.coderithm.app.auth.api.dto.RefreshTokenRequest;
import com.coderithm.app.auth.api.dto.RegisterRequest;
import com.coderithm.app.auth.api.dto.UserResponse;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final JwtProperties jwtProperties;
    private final Clock clock;

    public AuthService(UserRepository userRepository,
                       RefreshTokenRepository refreshTokenRepository,
                       PasswordEncoder passwordEncoder,
                       JwtService jwtService,
                       JwtProperties jwtProperties,
                       Clock clock) {
        this.userRepository = userRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.jwtProperties = jwtProperties;
        this.clock = clock;
    }

    @Transactional
    public AuthResponse register(RegisterRequest request) {
        String normalizedEmail = normalizeEmail(request.email());
        if (userRepository.existsByEmail(normalizedEmail)) {
            throw new ConflictException("Email is already registered");
        }

        String passwordHash = passwordEncoder.encode(request.password());
        User user = new User(normalizedEmail, passwordHash, request.fullName().trim(), UserRole.USER);
        User savedUser = userRepository.save(user);

        return issueTokenPair(savedUser, UUID.randomUUID());
    }

    @Transactional
    public AuthResponse login(LoginRequest request) {
        String normalizedEmail = normalizeEmail(request.email());
        User user = userRepository.findByEmail(normalizedEmail)
                .orElseThrow(() -> new UnauthorizedException("Invalid email or password"));

        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw new UnauthorizedException("Invalid email or password");
        }

        if (!user.isEnabled()) {
            throw new UnauthorizedException("User account is disabled");
        }

        return issueTokenPair(user, UUID.randomUUID());
    }

    @Transactional(noRollbackFor = UnauthorizedException.class)
    public AuthResponse refresh(RefreshTokenRequest request) {
        String tokenHash = TokenHashUtil.sha256Hex(request.refreshToken());
        RefreshToken existing = refreshTokenRepository.findByTokenHash(tokenHash)
                .orElseThrow(() -> new UnauthorizedException("Invalid refresh token"));

        Instant now = clock.instant();

        if (existing.isRevoked()) {
            log.warn("Refresh token reuse detected for user {} in family {}",
                    existing.getUser().getId(), existing.getFamilyId());
            refreshTokenRepository.revokeFamily(existing.getFamilyId(), now);
            throw new UnauthorizedException("Refresh token has been revoked");
        }

        if (!existing.getExpiresAt().isAfter(now)) {
            existing.revoke(now, null);
            refreshTokenRepository.save(existing);
            throw new UnauthorizedException("Refresh token has expired");
        }

        User user = existing.getUser();
        if (!user.isEnabled()) {
            refreshTokenRepository.revokeFamily(existing.getFamilyId(), now);
            throw new UnauthorizedException("User account is disabled");
        }

        String rawNewRefreshToken = TokenHashUtil.generateOpaqueToken();
        String newTokenHash = TokenHashUtil.sha256Hex(rawNewRefreshToken);
        Instant newExpiresAt = now.plusSeconds(jwtProperties.refreshTokenExpirationSeconds());

        RefreshToken replacement = refreshTokenRepository.save(
                new RefreshToken(user, newTokenHash, existing.getFamilyId(), newExpiresAt, now));
        existing.revoke(now, replacement.getId());
        refreshTokenRepository.save(existing);

        String accessToken = jwtService.generateAccessToken(user);
        return AuthResponse.bearer(
                accessToken,
                rawNewRefreshToken,
                jwtService.getAccessTokenExpirationSeconds(),
                UserResponse.from(user)
        );
    }

    private AuthResponse issueTokenPair(User user, UUID familyId) {
        Instant now = clock.instant();
        String rawRefreshToken = TokenHashUtil.generateOpaqueToken();
        String tokenHash = TokenHashUtil.sha256Hex(rawRefreshToken);
        Instant expiresAt = now.plusSeconds(jwtProperties.refreshTokenExpirationSeconds());

        refreshTokenRepository.save(new RefreshToken(user, tokenHash, familyId, expiresAt, now));

        String accessToken = jwtService.generateAccessToken(user);
        return AuthResponse.bearer(
                accessToken,
                rawRefreshToken,
                jwtService.getAccessTokenExpirationSeconds(),
                UserResponse.from(user)
        );
    }

    private String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }
}
