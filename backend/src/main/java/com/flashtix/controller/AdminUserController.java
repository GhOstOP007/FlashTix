package com.flashtix.controller;

import com.flashtix.dto.AdminCreateUserRequest;
import com.flashtix.dto.AdminResetPasswordRequest;
import com.flashtix.dto.AdminUpdateUserRoleRequest;
import com.flashtix.service.AdminUserService;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/admin/users")
public class AdminUserController {

    private final AdminUserService service;

    public record AssignStaffVenueRequest(
            Long venueId,
            Long eventId) {
    }

    public AdminUserController(AdminUserService service) {
        this.service = service;
    }

    @GetMapping
    public List<AdminUserService.AdminUserView> listUsers(@AuthenticationPrincipal Jwt jwt) {
        return service.listUsers(UUID.fromString(jwt.getSubject()));
    }

    @PostMapping
    public ResponseEntity<AdminUserService.AdminUserView> createUser(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody AdminCreateUserRequest request) {

        AdminUserService.AdminUserView created = service.createUser(
                UUID.fromString(jwt.getSubject()),
                request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PutMapping("/{userId}/role")
    public AdminUserService.AdminUserView updateUserRole(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID userId,
            @Valid @RequestBody AdminUpdateUserRoleRequest request) {

        return service.updateUserRole(
                UUID.fromString(jwt.getSubject()),
                userId,
                request);
    }

    @PutMapping("/{userId}/password")
    public ResponseEntity<Void> updateUserPassword(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID userId,
            @Valid @RequestBody AdminResetPasswordRequest request) {

        service.updateUserPassword(
                UUID.fromString(jwt.getSubject()),
                userId,
                request.newPassword());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{userId}/assignments")
    public AdminUserService.AdminUserView assignVenue(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID userId,
            @RequestBody AssignStaffVenueRequest request) {

        return service.assignStaffVenue(
                UUID.fromString(jwt.getSubject()),
                userId,
                request == null ? null : request.venueId(),
                request == null ? null : request.eventId());
    }

    @DeleteMapping("/assignments/{assignmentId}")
    public ResponseEntity<Void> removeAssignment(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID assignmentId) {

        service.removeStaffAssignment(UUID.fromString(jwt.getSubject()), assignmentId);
        return ResponseEntity.noContent().build();
    }
}
