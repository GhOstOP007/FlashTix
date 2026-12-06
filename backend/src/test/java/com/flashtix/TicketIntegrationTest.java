package com.flashtix;

import com.flashtix.dto.AuthenticatedReservationRequest;
import com.flashtix.dto.ReservationResponse;
import com.flashtix.dto.TicketQrResponse;
import com.flashtix.dto.TicketResponse;
import com.flashtix.service.AuthenticatedReservationService;
import com.flashtix.service.PaymentFulfillmentEngine;
import com.flashtix.service.ReservationExpiryJob;
import com.flashtix.service.TicketService;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
        "flashtix.jwt.secret-base64=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY="
})
@Testcontainers
class TicketIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    @Autowired
    private AuthenticatedReservationService reservationService;

    @Autowired
    private PaymentFulfillmentEngine fulfillmentEngine;

    @Autowired
    private ReservationExpiryJob expiryJob;

    @Autowired
    private TicketService ticketService;

    @Autowired
    private JdbcTemplate jdbc;

    private UUID createUser(String emailPrefix) {
        UUID userId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id, full_name, email, password_hash, role, enabled)
                VALUES (?, 'Ticket Holder', ?, 'hash', 'USER', TRUE)
                """,
                userId,
                emailPrefix + "-" + userId + "@flashtix.test");
        return userId;
    }

    private Long createShowWithSeats(int seatCount) {
        Long venueId = jdbc.queryForObject("""
                INSERT INTO venues (name, city)
                VALUES ('Grand Cinema', 'Mumbai')
                RETURNING id
                """, Long.class);

        Long eventId = jdbc.queryForObject("""
                INSERT INTO events (title, description, category, start_time, venue_name, city)
                VALUES ('Premiere Night', 'Live screening', 'MOVIE', ?, 'Grand Cinema', 'Mumbai')
                RETURNING id
                """,
                Long.class,
                Timestamp.from(Instant.now().plus(3, ChronoUnit.DAYS)));

        Long showId = jdbc.queryForObject("""
                INSERT INTO event_shows (event_id, venue_id, start_time, status)
                VALUES (?, ?, ?, 'SCHEDULED')
                RETURNING id
                """,
                Long.class,
                eventId,
                venueId,
                Timestamp.from(Instant.now().plus(3, ChronoUnit.DAYS)));

        for (int i = 1; i <= seatCount; i++) {
            Long seatId = jdbc.queryForObject("""
                    INSERT INTO seats (venue_id, row_label, seat_number, seat_type)
                    VALUES (?, 'B', ?, 'VIP')
                    RETURNING id
                    """,
                    Long.class,
                    venueId,
                    i);

            jdbc.update("""
                    INSERT INTO show_seats (show_id, venue_id, seat_id, price, status)
                    VALUES (?, ?, ?, ?, 'AVAILABLE')
                    """,
                    showId,
                    venueId,
                    seatId,
                    new BigDecimal("499.00"));
        }

        return showId;
    }

    private List<Long> seatIdsForShow(Long showId) {
        return jdbc.queryForList("""
                SELECT id FROM show_seats WHERE show_id = ? ORDER BY id
                """, Long.class, showId);
    }

    private UUID createRazorpayOrder(UUID userId, ReservationResponse reservation) {
        UUID orderId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO payment_orders (
                    id, reservation_id, user_id, provider,
                    provider_order_id, amount_paise, currency, status
                )
                VALUES (?, ?, ?, 'RAZORPAY', ?, ?, 'INR', 'CREATED')
                """,
                orderId,
                reservation.reservationId(),
                userId,
                "order_" + orderId.toString().replace("-", ""),
                reservation.totalPrice().movePointRight(2).longValueExact());
        return orderId;
    }

    private PaymentFulfillmentEngine.VerifiedCapture captureFor(UUID orderId, long amountPaise) {
        return new PaymentFulfillmentEngine.VerifiedCapture(
                "order_" + orderId.toString().replace("-", ""),
                "pay_" + UUID.randomUUID().toString().replace("-", ""),
                orderId.toString(),
                amountPaise,
                "INR");
    }

    @Test
    void confirmedSeatsIssueUniqueTicketsAndReplayDoesNotDuplicate() {
        UUID userId = createUser("single");
        Long showId = createShowWithSeats(1);
        List<Long> seats = seatIdsForShow(showId);

        ReservationResponse reservation = reservationService.createReservation(
                userId,
                new AuthenticatedReservationRequest(UUID.randomUUID(), showId, seats));

        UUID orderId = createRazorpayOrder(userId, reservation);
        var capture = captureFor(orderId, 49900L);

        var result = fulfillmentEngine.applyVerifiedCapture(userId, orderId, capture);
        assertEquals("CONFIRMED", result.reservationStatus());

        // Replay must not fail or duplicate tickets.
        var replay = fulfillmentEngine.applyVerifiedCapture(userId, orderId, capture);
        assertTrue(replay.replay());

        // Direct idempotent call must also keep 1 ticket.
        List<TicketResponse> tickets = ticketService.issueTicketsForConfirmedReservation(reservation.reservationId());
        assertEquals(1, tickets.size());

        TicketResponse ticket = tickets.get(0);
        assertEquals("ISSUED", ticket.status());
        assertTrue(ticket.ticketCode().startsWith("FTX-"));
        assertEquals("B", ticket.rowLabel());
        assertEquals(1, ticket.seatNumber());

        TicketQrResponse qr = ticketService.getMyTicketQr(userId, ticket.ticketId());
        assertTrue(qr.qrPayload().startsWith("FTX1."));
        assertFalse(qr.qrPayload().contains("flashtix.test"));
        assertFalse(qr.qrPayload().contains("Ticket Holder"));
        assertTrue(qr.qrSvg().contains("<svg"));
        assertTrue(ticketService.verifyQrTokenIntegrity(qr.qrPayload()));

        var downloadable = ticketService.buildDownloadableTicket(userId, ticket.ticketId());
        assertTrue(downloadable.filename().endsWith(".html"));
        assertTrue(downloadable.htmlContent().contains(ticket.ticketCode()));
        assertTrue(downloadable.htmlContent().contains("<svg"));
    }

    @Test
    void multipleConfirmedSeatsProduceDistinctTicketsAndQrPayloads() {
        UUID userId = createUser("multi");
        Long showId = createShowWithSeats(2);
        List<Long> seats = seatIdsForShow(showId);

        ReservationResponse reservation = reservationService.createReservation(
                userId,
                new AuthenticatedReservationRequest(UUID.randomUUID(), showId, seats));

        UUID orderId = createRazorpayOrder(userId, reservation);
        fulfillmentEngine.applyVerifiedCapture(userId, orderId, captureFor(orderId, 99800L));

        List<TicketResponse> tickets = ticketService.listMyTickets(userId, reservation.reservationId());
        assertEquals(2, tickets.size());
        assertNotEquals(tickets.get(0).ticketId(), tickets.get(1).ticketId());
        assertNotEquals(tickets.get(0).ticketCode(), tickets.get(1).ticketCode());

        TicketQrResponse qr1 = ticketService.getMyTicketQr(userId, tickets.get(0).ticketId());
        TicketQrResponse qr2 = ticketService.getMyTicketQr(userId, tickets.get(1).ticketId());
        assertNotEquals(qr1.qrPayload(), qr2.qrPayload());
        assertTrue(ticketService.verifyQrTokenIntegrity(qr1.qrPayload()));
        assertTrue(ticketService.verifyQrTokenIntegrity(qr2.qrPayload()));
    }

    @Test
    void expiredOrCancelledReservationsCannotGenerateTickets() {
        UUID userId = createUser("invalid");
        Long showId = createShowWithSeats(2);
        List<Long> seats = seatIdsForShow(showId);

        ReservationResponse cancelled = reservationService.createReservation(
                userId,
                new AuthenticatedReservationRequest(UUID.randomUUID(), showId, List.of(seats.get(0))));
        reservationService.cancelReservation(userId, cancelled.reservationId());

        ResponseStatusException cancelledErr = assertThrows(
                ResponseStatusException.class,
                () -> ticketService.issueTicketsForConfirmedReservation(cancelled.reservationId()));
        assertEquals(HttpStatus.CONFLICT, cancelledErr.getStatusCode());

        ReservationResponse expired = reservationService.createReservation(
                userId,
                new AuthenticatedReservationRequest(UUID.randomUUID(), showId, List.of(seats.get(1))));
        jdbc.update("""
                UPDATE reservations
                SET expires_at = CURRENT_TIMESTAMP - INTERVAL '2 minutes'
                WHERE id = ?
                """, expired.reservationId());
        jdbc.update("""
                UPDATE show_seats
                SET hold_expires_at = CURRENT_TIMESTAMP - INTERVAL '2 minutes'
                WHERE hold_token = ?
                """, expired.reservationId());
        expiryJob.runCleanup();

        ResponseStatusException expiredErr = assertThrows(
                ResponseStatusException.class,
                () -> ticketService.issueTicketsForConfirmedReservation(expired.reservationId()));
        assertEquals(HttpStatus.CONFLICT, expiredErr.getStatusCode());
    }

    @Test
    void crossUserAccessAndModifiedQrTokensAreRejected() {
        UUID ownerId = createUser("owner");
        UUID otherUserId = createUser("attacker");
        Long showId = createShowWithSeats(1);
        List<Long> seats = seatIdsForShow(showId);

        ReservationResponse reservation = reservationService.createReservation(
                ownerId,
                new AuthenticatedReservationRequest(UUID.randomUUID(), showId, seats));

        UUID orderId = createRazorpayOrder(ownerId, reservation);
        fulfillmentEngine.applyVerifiedCapture(ownerId, orderId, captureFor(orderId, 49900L));

        TicketResponse ticket = ticketService.listMyTickets(ownerId, reservation.reservationId()).get(0);
        TicketQrResponse qr = ticketService.getMyTicketQr(ownerId, ticket.ticketId());

        // Cross-user access must return 404.
        ResponseStatusException getErr = assertThrows(
                ResponseStatusException.class,
                () -> ticketService.getMyTicket(otherUserId, ticket.ticketId()));
        assertEquals(HttpStatus.NOT_FOUND, getErr.getStatusCode());

        ResponseStatusException qrErr = assertThrows(
                ResponseStatusException.class,
                () -> ticketService.getMyTicketQr(otherUserId, ticket.ticketId()));
        assertEquals(HttpStatus.NOT_FOUND, qrErr.getStatusCode());

        // Tampered or fabricated QR payloads must be rejected.
        assertFalse(ticketService.verifyQrTokenIntegrity("invalid-token"));
        assertFalse(ticketService.verifyQrTokenIntegrity(qr.qrPayload() + "tamper"));
        assertFalse(ticketService.verifyQrTokenIntegrity(
                qr.qrPayload().replace(ticket.ticketCode(), "FTX-FAKECODE01")));

        // Cancelled ticket cannot serve QR or validate.
        jdbc.update("UPDATE tickets SET status = 'CANCELLED' WHERE id = ?", ticket.ticketId());
        assertFalse(ticketService.verifyQrTokenIntegrity(qr.qrPayload()));

        ResponseStatusException cancelledQrErr = assertThrows(
                ResponseStatusException.class,
                () -> ticketService.getMyTicketQr(ownerId, ticket.ticketId()));
        assertEquals(HttpStatus.CONFLICT, cancelledQrErr.getStatusCode());
    }
}
