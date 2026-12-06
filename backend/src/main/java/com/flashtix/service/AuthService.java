
package com.flashtix.service;

import com.flashtix.dto.AuthResponse;
import com.flashtix.dto.LoginRequest;
import com.flashtix.dto.RegisterRequest;
import com.flashtix.entity.User;
import com.flashtix.repository.UserRepository;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtEncoder jwtEncoder;
    private final JdbcTemplate jdbc;
    private final EmailOutboxService emailOutboxService;
    private final SecureRandom secureRandom = new SecureRandom();

    private final String issuer;
    private final long expirationMinutes;

    public AuthService(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            JwtEncoder jwtEncoder,
            JdbcTemplate jdbc,
            EmailOutboxService emailOutboxService,
            @Value("${flashtix.jwt.issuer}") String issuer,
            @Value("${flashtix.jwt.expiration-minutes}") long expirationMinutes) {

        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtEncoder = jwtEncoder;
        this.jdbc = jdbc;
        this.emailOutboxService = emailOutboxService;
        this.issuer = issuer;
        this.expirationMinutes = expirationMinutes;
    }

    // -------------------------------------------
    // REGISTER
    // -------------------------------------------

    public AuthResponse register(RegisterRequest request) {

        String normalizedEmail = normalizeEmail(
                request.email());

        if (userRepository.existsByEmail(normalizedEmail)) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Email is already registered");
        }

        String passwordHash = passwordEncoder.encode(
                request.password());

        User user = new User(
                request.fullName().trim(),
                normalizedEmail,
                passwordHash);

        try {
            // Flush so a concurrent duplicate-email insert
            // is detected before returning success.
            userRepository.saveAndFlush(user);

        } catch (DataIntegrityViolationException ex) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Email is already registered",
                    ex);
        }

        return createAuthResponse(user);
    }

    // -------------------------------------------
    // LOGIN
    // -------------------------------------------

    public AuthResponse login(LoginRequest request) {

        String normalizedEmail = normalizeEmail(
                request.email());

        User user = userRepository
                .findByEmail(normalizedEmail)
                .orElseThrow(() -> invalidCredentials());

        if (!user.isEnabled()
                || !passwordEncoder.matches(
                        request.password(),
                        user.getPasswordHash())) {

            throw invalidCredentials();
        }

        return createAuthResponse(user);
    }

    // -------------------------------------------
    // CURRENT USER
    // -------------------------------------------

    public User getCurrentUser(UUID userId) {

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED,
                        "User account not found"));

        if (!user.isEnabled()) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "User account disabled");
        }

        return user;
    }

    // -------------------------------------------
    // FORGOT / RESET PASSWORD
    // -------------------------------------------

    @Transactional
    public void requestPasswordReset(String rawEmail) {
        if (rawEmail == null || rawEmail.isBlank()) {
            return;
        }

        String normalizedEmail = normalizeEmail(rawEmail);
        var maybeUser = userRepository.findByEmail(normalizedEmail);
        if (maybeUser.isEmpty() || !maybeUser.get().isEnabled()) {
            // Never reveal whether an email exists or is disabled.
            return;
        }

        User user = maybeUser.get();

        // Invalidate previous unused reset tokens for this user.
        jdbc.update("""
                UPDATE password_reset_tokens
                SET used_at = clock_timestamp()
                WHERE user_id = ?
                  AND used_at IS NULL
                """,
                user.getId());

        byte[] tokenBytes = new byte[32];
        secureRandom.nextBytes(tokenBytes);
        String rawToken = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes);
        String tokenHash = sha256Hex(rawToken);
        UUID tokenId = UUID.randomUUID();

        jdbc.update("""
                INSERT INTO password_reset_tokens (id, user_id, token_hash, expires_at)
                VALUES (?, ?, ?, clock_timestamp() + INTERVAL '15 minutes')
                """,
                tokenId,
                user.getId(),
                tokenHash);

        emailOutboxService.enqueuePasswordReset(
                tokenId,
                user.getId(),
                user.getEmail(),
                user.getFullName(),
                rawToken);
    }

    @Transactional
    public void resetPassword(String rawToken, String newPassword) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid or expired password reset token");
        }

        String tokenHash = sha256Hex(rawToken.trim());

        List<UUID> userIds = jdbc.query("""
                SELECT t.user_id
                FROM password_reset_tokens t
                JOIN users u ON u.id = t.user_id
                WHERE t.token_hash = ?
                  AND t.used_at IS NULL
                  AND t.expires_at > clock_timestamp()
                  AND u.enabled = TRUE
                FOR UPDATE OF t
                """,
                (rs, n) -> rs.getObject("user_id", UUID.class),
                tokenHash);

        if (userIds.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid or expired password reset token");
        }

        UUID userId = userIds.get(0);
        String encoded = passwordEncoder.encode(newPassword);

        jdbc.update("""
                UPDATE users
                SET password_hash = ?,
                    updated_at = clock_timestamp()
                WHERE id = ?
                """,
                encoded,
                userId);

        jdbc.update("""
                UPDATE password_reset_tokens
                SET used_at = clock_timestamp()
                WHERE user_id = ?
                  AND used_at IS NULL
                """,
                userId);
    }

    private static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    // -------------------------------------------
    // JWT GENERATION
    // -------------------------------------------

    private AuthResponse createAuthResponse(User user) {

        Instant issuedAt = Instant.now();

        Instant expiresAt = issuedAt.plus(
                expirationMinutes,
                ChronoUnit.MINUTES);

        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .subject(user.getId().toString())
                .issuedAt(issuedAt)
                .expiresAt(expiresAt)
                .claim("email", user.getEmail())
                .claim("role", user.getRole())
                .build();

        JwsHeader header = JwsHeader
                .with(MacAlgorithm.HS256)
                .build();

        String token = jwtEncoder.encode(
                JwtEncoderParameters.from(header, claims)).getTokenValue();

        return new AuthResponse(
                user.getId(),
                user.getFullName(),
                user.getEmail(),
                user.getRole(),
                token,
                "Bearer",
                expirationMinutes * 60);
    }

    private String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private ResponseStatusException invalidCredentials() {
        return new ResponseStatusException(
                HttpStatus.UNAUTHORIZED,
                "Invalid email or password");
    }
}
