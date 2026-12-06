package com.flashtix.service;

import com.flashtix.dto.AdminCreateUserRequest;
import com.flashtix.dto.AdminUpdateUserRoleRequest;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.*;

@Service
public class AdminUserService {

    private static final Set<String> ALLOWED_ROLES = Set.of("USER", "STAFF", "ADMIN");

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;

    public record StaffAssignmentView(
            UUID assignmentId,
            Long venueId,
            String venueName,
            Long eventId,
            String eventTitle) {
    }

    public record AdminUserView(
            UUID userId,
            String fullName,
            String email,
            String role,
            boolean enabled,
            Instant createdAt,
            List<StaffAssignmentView> staffAssignments) {
    }

    public AdminUserService(
            JdbcTemplate jdbc,
            PasswordEncoder passwordEncoder) {

        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
    }

    @Transactional(readOnly = true)
    public List<AdminUserView> listUsers(UUID adminId) {
        verifyActiveAdmin(adminId);

        Map<UUID, List<StaffAssignmentView>> assignmentsByUser = new HashMap<>();
        jdbc.query("""
                SELECT sva.id, sva.user_id, sva.venue_id, v.name AS venue_name,
                       sva.event_id, e.title AS event_title
                FROM staff_venue_assignments sva
                JOIN venues v ON v.id = sva.venue_id
                LEFT JOIN events e ON e.id = sva.event_id
                ORDER BY v.name, sva.created_at
                """,
                rs -> {
                    UUID uid = rs.getObject("user_id", UUID.class);
                    Long eventId = rs.getObject("event_id") == null ? null : rs.getLong("event_id");
                    assignmentsByUser
                            .computeIfAbsent(uid, k -> new ArrayList<>())
                            .add(new StaffAssignmentView(
                                    rs.getObject("id", UUID.class),
                                    rs.getLong("venue_id"),
                                    rs.getString("venue_name"),
                                    eventId,
                                    rs.getString("event_title")));
                });

        return jdbc.query("""
                SELECT id, full_name, email, role, enabled, created_at
                FROM users
                ORDER BY created_at DESC, email ASC
                """,
                (rs, n) -> {
                    UUID uid = rs.getObject("id", UUID.class);
                    return new AdminUserView(
                            uid,
                            rs.getString("full_name"),
                            rs.getString("email"),
                            rs.getString("role"),
                            rs.getBoolean("enabled"),
                            rs.getTimestamp("created_at").toInstant(),
                            List.copyOf(assignmentsByUser.getOrDefault(uid, List.of())));
                });
    }

    @Transactional
    public AdminUserView createUser(UUID adminId, AdminCreateUserRequest request) {
        verifyActiveAdmin(adminId);

        String normalizedEmail = request.email().trim().toLowerCase(Locale.ROOT);
        String role = normalizeRole(request.role());
        boolean enabled = request.enabled() == null || request.enabled();

        Integer existing = jdbc.queryForObject(
                "SELECT COUNT(*) FROM users WHERE email = ?",
                Integer.class,
                normalizedEmail);
        if (existing != null && existing > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Email is already registered");
        }

        UUID newUserId = UUID.randomUUID();
        String hash = passwordEncoder.encode(request.password());

        jdbc.update("""
                INSERT INTO users (id, full_name, email, password_hash, role, enabled)
                VALUES (?, ?, ?, ?, ?, ?)
                """,
                newUserId,
                request.fullName().trim(),
                normalizedEmail,
                hash,
                role,
                enabled);

        if ("STAFF".equals(role) && request.venueId() != null) {
            insertStaffAssignment(newUserId, request.venueId(), request.eventId());
        }

        return findUserView(newUserId);
    }

    @Transactional
    public AdminUserView updateUserRole(
            UUID adminId,
            UUID targetUserId,
            AdminUpdateUserRoleRequest request) {

        verifyActiveAdmin(adminId);

        String role = normalizeRole(request.role());

        List<Boolean> currentEnabledRows = jdbc.query(
                "SELECT enabled FROM users WHERE id = ?",
                (rs, n) -> rs.getBoolean("enabled"),
                targetUserId);

        if (currentEnabledRows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found");
        }

        boolean nextEnabled = request.enabled() == null
                ? currentEnabledRows.get(0)
                : request.enabled();

        if (targetUserId.equals(adminId)
                && (!"ADMIN".equals(role) || !nextEnabled)) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "You cannot remove your own ADMIN role or disable your own account");
        }

        jdbc.update("""
                UPDATE users
                SET role = ?,
                    enabled = ?,
                    updated_at = clock_timestamp()
                WHERE id = ?
                """,
                role,
                nextEnabled,
                targetUserId);

        if ("USER".equals(role)) {
            jdbc.update("DELETE FROM staff_venue_assignments WHERE user_id = ?", targetUserId);
        } else if ("STAFF".equals(role) && request.venueId() != null) {
            insertStaffAssignment(targetUserId, request.venueId(), request.eventId());
        }

        return findUserView(targetUserId);
    }

    @Transactional
    public void updateUserPassword(
            UUID adminId,
            UUID targetUserId,
            String newPassword) {

        verifyActiveAdmin(adminId);

        if (newPassword == null || newPassword.length() < 8 || newPassword.length() > 72) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Password must be between 8 and 72 characters");
        }

        String hash = passwordEncoder.encode(newPassword);
        int updated = jdbc.update("""
                UPDATE users
                SET password_hash = ?,
                    updated_at = clock_timestamp()
                WHERE id = ?
                """,
                hash,
                targetUserId);

        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found");
        }

        // Invalidate any pending self-service reset tokens after admin reset.
        jdbc.update("""
                UPDATE password_reset_tokens
                SET used_at = clock_timestamp()
                WHERE user_id = ?
                  AND used_at IS NULL
                """,
                targetUserId);
    }

    @Transactional
    public AdminUserView assignStaffVenue(
            UUID adminId,
            UUID targetUserId,
            Long venueId,
            Long eventId) {

        verifyActiveAdmin(adminId);
        if (venueId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Venue ID is required");
        }

        List<String> roles = jdbc.query(
                "SELECT role FROM users WHERE id = ?",
                (rs, n) -> rs.getString("role"),
                targetUserId);
        if (roles.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found");
        }
        if (!"STAFF".equals(roles.get(0)) && !"ADMIN".equals(roles.get(0))) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "User must have STAFF or ADMIN role before assigning a venue");
        }

        insertStaffAssignment(targetUserId, venueId, eventId);
        return findUserView(targetUserId);
    }

    @Transactional
    public void removeStaffAssignment(UUID adminId, UUID assignmentId) {
        verifyActiveAdmin(adminId);
        int deleted = jdbc.update("DELETE FROM staff_venue_assignments WHERE id = ?", assignmentId);
        if (deleted == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Staff assignment not found");
        }
    }

    private void insertStaffAssignment(UUID userId, Long venueId, Long eventId) {
        Integer venueCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM venues WHERE id = ?",
                Integer.class,
                venueId);
        if (venueCount == null || venueCount == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Venue not found");
        }

        if (eventId != null) {
            Integer eventCount = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM events WHERE id = ?",
                    Integer.class,
                    eventId);
            if (eventCount == null || eventCount == 0) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Event not found");
            }
        }

        jdbc.update("""
                INSERT INTO staff_venue_assignments (id, user_id, venue_id, event_id)
                VALUES (?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """,
                UUID.randomUUID(),
                userId,
                venueId,
                eventId);
    }

    private AdminUserView findUserView(UUID userId) {
        List<StaffAssignmentView> assignments = jdbc.query("""
                SELECT sva.id, sva.venue_id, v.name AS venue_name,
                       sva.event_id, e.title AS event_title
                FROM staff_venue_assignments sva
                JOIN venues v ON v.id = sva.venue_id
                LEFT JOIN events e ON e.id = sva.event_id
                WHERE sva.user_id = ?
                ORDER BY v.name, sva.created_at
                """,
                (rs, n) -> new StaffAssignmentView(
                        rs.getObject("id", UUID.class),
                        rs.getLong("venue_id"),
                        rs.getString("venue_name"),
                        rs.getObject("event_id") == null ? null : rs.getLong("event_id"),
                        rs.getString("event_title")),
                userId);

        List<AdminUserView> rows = jdbc.query("""
                SELECT id, full_name, email, role, enabled, created_at
                FROM users
                WHERE id = ?
                """,
                (rs, n) -> new AdminUserView(
                        rs.getObject("id", UUID.class),
                        rs.getString("full_name"),
                        rs.getString("email"),
                        rs.getString("role"),
                        rs.getBoolean("enabled"),
                        rs.getTimestamp("created_at").toInstant(),
                        List.copyOf(assignments)),
                userId);

        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found");
        }
        return rows.get(0);
    }

    private void verifyActiveAdmin(UUID adminId) {
        if (adminId == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Admin authentication required");
        }
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM users
                WHERE id = ? AND role = 'ADMIN' AND enabled = TRUE
                """,
                Integer.class,
                adminId);
        if (count == null || count != 1) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Active administrator role is required");
        }
    }

    private static String normalizeRole(String role) {
        String normalized = role.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_ROLES.contains(normalized)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Role must be USER, STAFF, or ADMIN");
        }
        return normalized;
    }
}
