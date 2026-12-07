package com.flashtix.service;

import com.flashtix.dto.TicketValidationResponse;
import com.flashtix.dto.ValidateTicketRequest;
import com.flashtix.messaging.BookingEventPublisher;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class TicketCheckinService {

    private final JdbcTemplate jdbc;
    private final TicketQrService qrService;
    private final BookingEventPublisher eventPublisher;

    private record StaffAccount(
            UUID id,
            String role,
            boolean enabled) {
    }

    private record ShowScope(
            Long showId,
            Long eventId,
            Long venueId) {
    }

    private record LockedTicket(
            UUID id,
            Long showId,
            String ticketCode,
            String qrNonce,
            String qrTokenHash,
            String status,
            Instant checkedInAt,
            UUID checkedInBy,
            String reservationStatus,
            String eventTitle,
            String venueName,
            String rowLabel,
            int seatNumber,
            String seatType) {
    }

    public TicketCheckinService(
            JdbcTemplate jdbc,
            TicketQrService qrService,
            BookingEventPublisher eventPublisher) {

        this.jdbc = jdbc;
        this.qrService = qrService;
        this.eventPublisher = eventPublisher;
    }

    @Transactional
    public TicketValidationResponse validateAndCheckIn(
            UUID staffUserId,
            ValidateTicketRequest request) {

        if (staffUserId == null || request == null || request.showId() == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Show ID is required");
        }

        String qrPayload = request.qrPayload() == null ? null : request.qrPayload().trim();
        String ticketCode = request.ticketCode() == null ? null : request.ticketCode().trim();

        boolean hasQr = qrPayload != null && !qrPayload.isEmpty();
        boolean hasCode = ticketCode != null && !ticketCode.isEmpty();

        if (!hasQr && !hasCode) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Either qrPayload or ticketCode must be provided");
        }

        verifyAuthorizedStaffForShow(staffUserId, request.showId());

        LockedTicket ticket;
        if (hasQr) {
            TicketQrService.ParsedQrToken parsed = qrService.parseToken(qrPayload);
            if (parsed == null) {
                return invalid("Invalid or malformed ticket QR payload", null, null);
            }

            List<LockedTicket> matches = findAndLockById(parsed.ticketId());
            if (matches.isEmpty()) {
                return invalid("Ticket not recognized", parsed.ticketId(), parsed.ticketCode());
            }

            ticket = matches.get(0);
            boolean sigValid = qrService.verifyPayload(
                    qrPayload,
                    ticket.id(),
                    ticket.ticketCode(),
                    ticket.qrNonce(),
                    ticket.qrTokenHash());

            if (!sigValid) {
                return invalid("Ticket QR signature verification failed", ticket.id(), ticket.ticketCode());
            }
        } else {
            String normalizedCode = ticketCode.toUpperCase(Locale.ROOT);
            List<LockedTicket> matches = findAndLockByCode(normalizedCode);
            if (matches.isEmpty()) {
                return invalid("Ticket code not recognized", null, normalizedCode);
            }
            ticket = matches.get(0);
        }

        String seatLabel = ticket.rowLabel() + ticket.seatNumber();

        if (!ticket.showId().equals(request.showId())) {
            return new TicketValidationResponse(
                    "INVALID",
                    "Ticket belongs to a different showtime",
                    ticket.id(),
                    ticket.ticketCode(),
                    ticket.showId(),
                    ticket.eventTitle(),
                    ticket.venueName(),
                    seatLabel,
                    ticket.seatType(),
                    null,
                    null);
        }

        if ("CANCELLED".equals(ticket.status())
                || !"CONFIRMED".equals(ticket.reservationStatus())) {
            return new TicketValidationResponse(
                    "CANCELLED",
                    "Ticket or reservation has been cancelled",
                    ticket.id(),
                    ticket.ticketCode(),
                    ticket.showId(),
                    ticket.eventTitle(),
                    ticket.venueName(),
                    seatLabel,
                    ticket.seatType(),
                    null,
                    null);
        }

        if ("USED".equals(ticket.status())) {
            return new TicketValidationResponse(
                    "ALREADY_USED",
                    "Ticket has already been checked in",
                    ticket.id(),
                    ticket.ticketCode(),
                    ticket.showId(),
                    ticket.eventTitle(),
                    ticket.venueName(),
                    seatLabel,
                    ticket.seatType(),
                    ticket.checkedInAt(),
                    ticket.checkedInBy());
        }

        if (!"ISSUED".equals(ticket.status())) {
            return invalid("Ticket is not eligible for admission", ticket.id(), ticket.ticketCode());
        }

        Timestamp checkedInTs = jdbc.queryForObject("""
                UPDATE tickets
                SET status = 'USED',
                    checked_in_at = clock_timestamp(),
                    checked_in_by = ?
                WHERE id = ?
                  AND status = 'ISSUED'
                RETURNING checked_in_at
                """,
                Timestamp.class,
                staffUserId,
                ticket.id());

        if (checkedInTs == null) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Ticket check-in state changed concurrently");
        }

        eventPublisher.publishTicketCheckedIn(
                staffUserId,
                ticket.id(),
                ticket.showId(),
                ticket.ticketCode(),
                seatLabel);

        return new TicketValidationResponse(
                "VALID",
                "Ticket accepted — admit seat " + seatLabel,
                ticket.id(),
                ticket.ticketCode(),
                ticket.showId(),
                ticket.eventTitle(),
                ticket.venueName(),
                seatLabel,
                ticket.seatType(),
                checkedInTs.toInstant(),
                staffUserId);
    }

    private void verifyAuthorizedStaffForShow(UUID userId, Long showId) {
        List<StaffAccount> accounts = jdbc.query("""
                SELECT id, role, enabled
                FROM users
                WHERE id = ?
                """,
                (rs, n) -> new StaffAccount(
                        rs.getObject("id", UUID.class),
                        rs.getString("role"),
                        rs.getBoolean("enabled")),
                userId);

        if (accounts.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Staff account not found");
        }

        StaffAccount account = accounts.get(0);
        if (!account.enabled()
                || (!"STAFF".equals(account.role()) && !"ADMIN".equals(account.role()))) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Authorized staff or admin role is required");
        }

        List<ShowScope> shows = jdbc.query("""
                SELECT id, event_id, venue_id
                FROM event_shows
                WHERE id = ?
                """,
                (rs, n) -> new ShowScope(
                        rs.getLong("id"),
                        rs.getLong("event_id"),
                        rs.getLong("venue_id")),
                showId);

        if (shows.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Show not found");
        }

        if ("ADMIN".equals(account.role())) {
            return;
        }

        ShowScope show = shows.get(0);
        Integer assignments = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM staff_venue_assignments
                WHERE user_id = ?
                  AND venue_id = ?
                  AND (event_id IS NULL OR event_id = ?)
                """,
                Integer.class,
                userId,
                show.venueId(),
                show.eventId());

        if (assignments == null || assignments == 0) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Staff member is not assigned to this venue or event");
        }
    }

    private List<LockedTicket> findAndLockById(UUID ticketId) {
        return jdbc.query(
                LOCKED_TICKET_QUERY + " WHERE t.id = ? FOR UPDATE OF t",
                this::mapLockedTicket,
                ticketId);
    }

    private List<LockedTicket> findAndLockByCode(String ticketCode) {
        return jdbc.query(
                LOCKED_TICKET_QUERY + " WHERE t.ticket_code = ? FOR UPDATE OF t",
                this::mapLockedTicket,
                ticketCode);
    }

    private LockedTicket mapLockedTicket(java.sql.ResultSet rs, int rowNum)
            throws java.sql.SQLException {

        Timestamp checkedIn = rs.getTimestamp("checked_in_at");
        return new LockedTicket(
                rs.getObject("id", UUID.class),
                rs.getLong("show_id"),
                rs.getString("ticket_code"),
                rs.getString("qr_nonce"),
                rs.getString("qr_token_hash"),
                rs.getString("status"),
                checkedIn == null ? null : checkedIn.toInstant(),
                rs.getObject("checked_in_by", UUID.class),
                rs.getString("reservation_status"),
                rs.getString("event_title"),
                rs.getString("venue_name"),
                rs.getString("row_label"),
                rs.getInt("seat_number"),
                rs.getString("seat_type"));
    }

    private static TicketValidationResponse invalid(
            String message,
            UUID ticketId,
            String ticketCode) {

        return new TicketValidationResponse(
                "INVALID",
                message,
                ticketId,
                ticketCode,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    private static final String LOCKED_TICKET_QUERY = """
            SELECT
                t.id,
                t.show_id,
                t.ticket_code,
                t.qr_nonce,
                t.qr_token_hash,
                t.status,
                t.checked_in_at,
                t.checked_in_by,
                r.status AS reservation_status,
                e.title AS event_title,
                v.name AS venue_name,
                s.row_label,
                s.seat_number,
                s.seat_type
            FROM tickets t
            JOIN reservations r
              ON r.id = t.reservation_id
            JOIN event_shows es
              ON es.id = t.show_id
            JOIN events e
              ON e.id = es.event_id
            JOIN venues v
              ON v.id = es.venue_id
            JOIN show_seats ss
              ON ss.id = t.show_seat_id
             AND ss.show_id = t.show_id
            JOIN seats s
              ON s.id = ss.seat_id
            """;
}
