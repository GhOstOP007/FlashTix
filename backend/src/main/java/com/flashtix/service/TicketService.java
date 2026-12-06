package com.flashtix.service;

import com.flashtix.dto.TicketQrResponse;
import com.flashtix.dto.TicketResponse;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.HtmlUtils;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class TicketService {

    private static final DateTimeFormatter TICKET_DATE_FORMAT =
            DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a z")
                    .withZone(ZoneId.of("Asia/Kolkata"));

    private final JdbcTemplate jdbc;
    private final TicketQrService qrService;

    private record ReservationMeta(
            UUID id,
            Long showId,
            UUID userId,
            String status) {
    }

    private record TicketSecretRow(
            UUID id,
            UUID userId,
            String ticketCode,
            String qrNonce,
            String qrTokenHash,
            String status) {
    }

    public record DownloadableTicket(
            String filename,
            String htmlContent) {
    }

    public TicketService(
            JdbcTemplate jdbc,
            TicketQrService qrService) {

        this.jdbc = jdbc;
        this.qrService = qrService;
    }

    /**
     * Issues one unique QR ticket per booked seat for a confirmed reservation.
     * Idempotent: repeated calls for the same reservation never create duplicate tickets.
     */
    @Transactional
    public List<TicketResponse> issueTicketsForConfirmedReservation(UUID reservationId) {
        if (reservationId == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Reservation ID is required");
        }

        List<ReservationMeta> reservations = jdbc.query("""
                SELECT id, show_id, user_id, status
                FROM reservations
                WHERE id = ?
                FOR UPDATE
                """,
                (rs, n) -> new ReservationMeta(
                        rs.getObject("id", UUID.class),
                        rs.getLong("show_id"),
                        rs.getObject("user_id", UUID.class),
                        rs.getString("status")),
                reservationId);

        if (reservations.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Reservation not found");
        }

        ReservationMeta reservation = reservations.get(0);

        if (!"CONFIRMED".equals(reservation.status())) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Tickets can only be issued for confirmed reservations");
        }

        if (reservation.userId() == null) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Reservation has no authenticated owner");
        }

        List<Long> seatIds = jdbc.query("""
                SELECT rs.show_seat_id
                FROM reservation_seats rs
                JOIN show_seats ss
                  ON ss.id = rs.show_seat_id
                 AND ss.show_id = rs.show_id
                WHERE rs.reservation_id = ?
                  AND ss.status = 'BOOKED'
                ORDER BY rs.show_seat_id
                """,
                (rs, n) -> rs.getLong("show_seat_id"),
                reservationId);

        if (seatIds.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Confirmed reservation has no booked seats");
        }

        Set<Long> existingSeatIds = new HashSet<>(jdbc.queryForList("""
                SELECT show_seat_id
                FROM tickets
                WHERE reservation_id = ?
                """,
                Long.class,
                reservationId));

        for (Long showSeatId : seatIds) {
            if (existingSeatIds.contains(showSeatId)) {
                continue;
            }

            UUID ticketId = UUID.randomUUID();
            String ticketCode = qrService.generateTicketCode();
            String qrNonce = qrService.generateNonce();
            String signedPayload = qrService.buildSignedPayload(ticketId, ticketCode, qrNonce);
            String tokenHash = qrService.sha256Hex(signedPayload);

            jdbc.update("""
                    INSERT INTO tickets (
                        id, reservation_id, show_id, show_seat_id,
                        user_id, ticket_code, qr_nonce, qr_token_hash, status
                    )
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'ISSUED')
                    ON CONFLICT (reservation_id, show_seat_id) DO NOTHING
                    """,
                    ticketId,
                    reservation.id(),
                    reservation.showId(),
                    showSeatId,
                    reservation.userId(),
                    ticketCode,
                    qrNonce,
                    tokenHash);
        }

        return listMyTickets(reservation.userId(), reservation.id());
    }

    public List<TicketResponse> listMyTickets(UUID userId, UUID reservationIdFilter) {
        verifyActiveUser(userId);

        if (reservationIdFilter != null) {
            return jdbc.query(
                    BASE_TICKET_SELECT + """
                            WHERE t.user_id = ?
                              AND t.reservation_id = ?
                            ORDER BY s.row_label ASC, s.seat_number ASC, t.issued_at DESC
                            """,
                    this::mapTicketResponse,
                    userId,
                    reservationIdFilter);
        }

        return jdbc.query(
                BASE_TICKET_SELECT + """
                        WHERE t.user_id = ?
                        ORDER BY t.issued_at DESC, s.row_label ASC, s.seat_number ASC
                        """,
                this::mapTicketResponse,
                userId);
    }

    public TicketResponse getMyTicket(UUID userId, UUID ticketId) {
        verifyActiveUser(userId);

        List<TicketResponse> rows = jdbc.query(
                BASE_TICKET_SELECT + """
                        WHERE t.id = ?
                          AND t.user_id = ?
                        """,
                this::mapTicketResponse,
                ticketId,
                userId);

        if (rows.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Ticket not found");
        }

        return rows.get(0);
    }

    public TicketQrResponse getMyTicketQr(UUID userId, UUID ticketId) {
        verifyActiveUser(userId);

        List<TicketSecretRow> rows = jdbc.query("""
                SELECT id, user_id, ticket_code, qr_nonce, qr_token_hash, status
                FROM tickets
                WHERE id = ?
                  AND user_id = ?
                """,
                (rs, n) -> new TicketSecretRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("user_id", UUID.class),
                        rs.getString("ticket_code"),
                        rs.getString("qr_nonce"),
                        rs.getString("qr_token_hash"),
                        rs.getString("status")),
                ticketId,
                userId);

        if (rows.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Ticket not found");
        }

        TicketSecretRow ticket = rows.get(0);

        if ("CANCELLED".equals(ticket.status())) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Cancelled tickets do not have an active QR pass");
        }

        String payload = qrService.buildSignedPayload(
                ticket.id(),
                ticket.ticketCode(),
                ticket.qrNonce());

        if (!qrService.verifyPayload(
                payload,
                ticket.id(),
                ticket.ticketCode(),
                ticket.qrNonce(),
                ticket.qrTokenHash())) {
            throw new IllegalStateException("Stored ticket QR integrity check failed");
        }

        String svg = qrService.renderQrSvg(payload, 240);

        return new TicketQrResponse(
                ticket.id(),
                ticket.ticketCode(),
                ticket.status(),
                payload,
                svg);
    }

    public DownloadableTicket buildDownloadableTicket(UUID userId, UUID ticketId) {
        TicketResponse details = getMyTicket(userId, ticketId);
        TicketQrResponse qr = getMyTicketQr(userId, ticketId);

        String title = HtmlUtils.htmlEscape(details.eventTitle());
        String category = HtmlUtils.htmlEscape(details.eventCategory());
        String venue = HtmlUtils.htmlEscape(details.venueName() + ", " + details.city());
        String showTime = HtmlUtils.htmlEscape(TICKET_DATE_FORMAT.format(details.showStartTime()));
        String seat = HtmlUtils.htmlEscape(details.rowLabel() + details.seatNumber() + " (" + details.seatType() + ")");
        String code = HtmlUtils.htmlEscape(details.ticketCode());
        String status = HtmlUtils.htmlEscape(details.status());
        String reservationRef = HtmlUtils.htmlEscape(details.reservationId().toString());
        String price = HtmlUtils.htmlEscape("INR " + details.price().toPlainString());

        String html = """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                  <meta charset="UTF-8" />
                  <meta name="viewport" content="width=device-width, initial-scale=1.0" />
                  <title>FlashTix Pass - %s</title>
                  <style>
                    body { font-family: system-ui, -apple-system, sans-serif; background: #0b1120; color: #f8fafc; margin: 0; padding: 32px; display: flex; justify-content: center; }
                    .ticket { max-width: 480px; width: 100%%; background: #111827; border: 1px solid #334155; border-radius: 18px; padding: 28px; box-shadow: 0 24px 60px rgba(0,0,0,0.45); }
                    .brand { font-size: 12px; letter-spacing: 0.16em; text-transform: uppercase; color: #38bdf8; font-weight: 700; }
                    h1 { margin: 8px 0 4px; font-size: 24px; color: #ffffff; }
                    .sub { margin: 0 0 20px; color: #94a3b8; font-size: 14px; }
                    .qr-wrap { background: #ffffff; padding: 16px; border-radius: 14px; display: flex; justify-content: center; margin: 18px 0; }
                    .grid { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; margin-top: 16px; padding-top: 16px; border-top: 1px dashed #334155; }
                    .label { font-size: 11px; text-transform: uppercase; letter-spacing: 0.08em; color: #94a3b8; }
                    .val { font-size: 14px; font-weight: 600; color: #f8fafc; margin-top: 3px; word-break: break-word; }
                    .code { font-family: ui-monospace, monospace; color: #38bdf8; }
                  </style>
                </head>
                <body>
                  <main class="ticket">
                    <div class="brand">FlashTix Digital Pass · %s</div>
                    <h1>%s</h1>
                    <p class="sub">%s</p>
                    <div class="qr-wrap">%s</div>
                    <div class="grid">
                      <div><div class="label">Seat</div><div class="val">%s</div></div>
                      <div><div class="label">Status</div><div class="val">%s</div></div>
                      <div><div class="label">Showtime</div><div class="val">%s</div></div>
                      <div><div class="label">Amount</div><div class="val">%s</div></div>
                      <div><div class="label">Ticket Code</div><div class="val code">%s</div></div>
                      <div><div class="label">Booking Ref</div><div class="val code">%s</div></div>
                    </div>
                  </main>
                </body>
                </html>
                """.formatted(
                code,
                category,
                title,
                venue,
                qr.qrSvg(),
                seat,
                status,
                showTime,
                price,
                code,
                reservationRef);

        String safeFileCode = details.ticketCode().replaceAll("[^A-Za-z0-9_-]", "");
        return new DownloadableTicket("flashtix-ticket-" + safeFileCode + ".html", html);
    }

    /**
     * Validates an opaque QR payload against stored ticket state and token hash.
     * Used by verification tests and Step 15 admission checks.
     */
    public boolean verifyQrTokenIntegrity(String qrPayload) {
        TicketQrService.ParsedQrToken parsed = qrService.parseToken(qrPayload);
        if (parsed == null) {
            return false;
        }

        List<TicketSecretRow> rows = jdbc.query("""
                SELECT t.id, t.user_id, t.ticket_code, t.qr_nonce, t.qr_token_hash, t.status
                FROM tickets t
                JOIN reservations r
                  ON r.id = t.reservation_id
                WHERE t.id = ?
                  AND r.status = 'CONFIRMED'
                """,
                (rs, n) -> new TicketSecretRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("user_id", UUID.class),
                        rs.getString("ticket_code"),
                        rs.getString("qr_nonce"),
                        rs.getString("qr_token_hash"),
                        rs.getString("status")),
                parsed.ticketId());

        if (rows.isEmpty()) {
            return false;
        }

        TicketSecretRow ticket = rows.get(0);
        if ("CANCELLED".equals(ticket.status())) {
            return false;
        }

        return qrService.verifyPayload(
                qrPayload,
                ticket.id(),
                ticket.ticketCode(),
                ticket.qrNonce(),
                ticket.qrTokenHash());
    }

    private void verifyActiveUser(UUID userId) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM users
                WHERE id = ?
                  AND enabled = TRUE
                """,
                Integer.class,
                userId);

        if (count == null || count != 1) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "User account is disabled or unavailable");
        }
    }

    private TicketResponse mapTicketResponse(java.sql.ResultSet rs, int rowNum)
            throws java.sql.SQLException {

        Timestamp checkedIn = rs.getTimestamp("checked_in_at");
        return new TicketResponse(
                rs.getObject("ticket_id", UUID.class),
                rs.getObject("reservation_id", UUID.class),
                rs.getString("ticket_code"),
                rs.getString("status"),
                rs.getTimestamp("issued_at").toInstant(),
                checkedIn == null ? null : checkedIn.toInstant(),
                rs.getLong("show_id"),
                rs.getTimestamp("show_start_time").toInstant(),
                rs.getLong("event_id"),
                rs.getString("event_title"),
                rs.getString("event_category"),
                rs.getString("venue_name"),
                rs.getString("city"),
                rs.getLong("show_seat_id"),
                rs.getString("row_label"),
                rs.getInt("seat_number"),
                rs.getString("seat_type"),
                rs.getObject("price", BigDecimal.class));
    }

    private static final String BASE_TICKET_SELECT = """
            SELECT
                t.id AS ticket_id,
                t.reservation_id,
                t.ticket_code,
                t.status,
                t.issued_at,
                t.checked_in_at,
                t.show_id,
                es.start_time AS show_start_time,
                e.id AS event_id,
                e.title AS event_title,
                e.category AS event_category,
                v.name AS venue_name,
                v.city,
                t.show_seat_id,
                s.row_label,
                s.seat_number,
                s.seat_type,
                rs.price_at_reservation AS price
            FROM tickets t
            JOIN reservations r
              ON r.id = t.reservation_id
             AND r.user_id = t.user_id
            JOIN reservation_seats rs
              ON rs.reservation_id = t.reservation_id
             AND rs.show_seat_id = t.show_seat_id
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
