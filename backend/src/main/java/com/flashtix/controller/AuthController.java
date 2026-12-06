
package com.flashtix.controller;

import com.flashtix.dto.AuthResponse;
import com.flashtix.dto.ForgotPasswordRequest;
import com.flashtix.dto.LoginRequest;
import com.flashtix.dto.RegisterRequest;
import com.flashtix.dto.ResetPasswordRequest;
import com.flashtix.entity.User;
import com.flashtix.service.AuthService;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public AuthResponse register(
            @Valid @RequestBody RegisterRequest request) {

        return authService.register(request);
    }

    @PostMapping("/login")
    public AuthResponse login(
            @Valid @RequestBody LoginRequest request) {

        return authService.login(request);
    }

    @PostMapping("/forgot-password")
    public MessageResponse forgotPassword(
            @Valid @RequestBody ForgotPasswordRequest request) {

        authService.requestPasswordReset(request.email());
        return new MessageResponse(
                "If an account exists for that email, a password reset link has been sent.");
    }

    @PostMapping("/reset-password")
    public MessageResponse resetPassword(
            @Valid @RequestBody ResetPasswordRequest request) {

        authService.resetPassword(request.token(), request.newPassword());
        return new MessageResponse("Password has been reset successfully.");
    }

    public record MessageResponse(String message) {
    }

    @GetMapping("/me")
    public CurrentUserResponse currentUser(
            @AuthenticationPrincipal Jwt jwt) {

        UUID userId = UUID.fromString(
                jwt.getSubject());

        User user = authService.getCurrentUser(userId);

        return new CurrentUserResponse(
                user.getId(),
                user.getFullName(),
                user.getEmail(),
                user.getRole());
    }

    public record CurrentUserResponse(
            UUID userId,
            String fullName,
            String email,
            String role) {
    }
}
