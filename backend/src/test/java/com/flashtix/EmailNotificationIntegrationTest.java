package com.flashtix;

import com.flashtix.dto.*;
import com.flashtix.service.*;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = {
        "flashtix.jwt.secret-base64=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
        "flashtix.mail.outbox-job-enabled=false",
        "flashtix.mail.max-attempts=2"
})
@Testcontainers
class EmailNotificationIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    @MockitoBean
    private EmailSender emailSender;

    @Autowired
    private AuthenticatedReservationService reservationService;

    @Autowired
    private PaymentFulfillmentEngine fulfillmentEngine;

    @Autowired
    private MockPaymentService mockPaymentService;

    @Autowired
    private ReservationExpiryJob expiryJob;

    @Autowired
    private EmailOutboxService outboxService;

    @Autowired
    private AuthService authService;

    @Autowired
    private EmailOutboxJob outboxJob;

    @Autowired
    private JdbcTemplate jdbc;

    private UUID createUser(String fullName, String emailPrefix) {
        UUID userId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id, full_name, email, password_hash, role, enabled)
                VALUES (?, ?, ?, 'hash', 'USER', TRUE)
                """,
                userId,
                fullName,
                emailPrefix + "-" + userId + "@flashtix.test");
        return userId;
    }

    private Long createShowWithSeats(int seatCount) {
        Long venueId = jdbc.queryForObject("""
                INSERT INTO venues (name, city)
                VALUES ('Mail Arena', 'Pune')
                RETURNING id
                """, Long.class);

        Long eventId = jdbc.queryForObject("""
                INSERT INTO events (title, description, category, start_time, venue_name, city)
                VALUES ('Symphony Gala', 'Live', 'CONCERT', ?, 'Mail Arena', 'Pune')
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
                    VALUES (?, 'D', ?, 'VIP')
                    RETURNING id
                    """, Long.class, venueId, i);

            jdbc.update("""
                    INSERT INTO show_seats (show_id, venue_id, seat_id, price, status)
                    VALUES (?, ?, ?, ?, 'AVAILABLE')
                    """, showId, venueId, seatId, new BigDecimal("500.00"));
        }

        return showId;
    }

    private List<Long> seatIds(Long showId) {
        return jdbc.queryForList("SELECT id FROM show_seats WHERE show_id = ? ORDER BY id", Long.class, showId);
    }

    @Test
    void bookingConfirmationIncludesDetailsAndPreventsDuplicates() {
        reset(emailSender);

        UUID userId = createUser("Aarav Mehta", "aarav");
        Long showId = createShowWithSeats(2);
        List<Long> seats = seatIds(showId);

        ReservationResponse reservation = reservationService.createReservation(
                userId,
                new AuthenticatedReservationRequest(UUID.randomUUID(), showId, seats));

        UUID orderId = UUID.randomUUID();
        String providerOrderId = "order_" + orderId.toString().replace("-", "");
        jdbc.update("""
                INSERT INTO payment_orders (
                    id, reservation_id, user_id, provider,
                    provider_order_id, amount_paise, currency, status
                )
                VALUES (?, ?, ?, 'RAZORPAY', ?, 100000, 'INR', 'CREATED')
                """, orderId, reservation.reservationId(), userId, providerOrderId);

        var capture = new PaymentFulfillmentEngine.VerifiedCapture(
                providerOrderId,
                "pay_" + UUID.randomUUID().toString().replace("-", ""),
                orderId.toString(),
                100000L,
                "INR");

        fulfillmentEngine.applyVerifiedCapture(userId, orderId, capture);
        // Replay must NOT enqueue duplicate confirmation or payment emails.
        fulfillmentEngine.applyVerifiedCapture(userId, orderId, capture);

        var result = outboxJob.runNow();
        assertTrue(result.sent() >= 3);

        Integer confirmRows = jdbc.queryForObject("""
                SELECT COUNT(*) FROM email_outbox
                WHERE dedup_key = ? AND status = 'SENT'
                """, Integer.class, "BOOKING_CONFIRMED:" + reservation.reservationId());
        assertEquals(1, confirmRows);

        ArgumentCaptor<String> toCap = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> subjectCap = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> htmlCap = ArgumentCaptor.forClass(String.class);
        verify(emailSender, atLeast(3)).send(toCap.capture(), subjectCap.capture(), htmlCap.capture());

        int idx = -1;
        for (int i = 0; i < subjectCap.getAllValues().size(); i++) {
            if (subjectCap.getAllValues().get(i).contains("Booking Confirmed")) {
                idx = i;
                break;
            }
        }
        assertTrue(idx >= 0);
        assertTrue(toCap.getAllValues().get(idx).contains("aarav-"));
        String body = htmlCap.getAllValues().get(idx);
        assertTrue(body.contains("Aarav Mehta"));
        assertTrue(body.contains("Symphony Gala"));
        assertTrue(body.contains("Mail Arena, Pune"));
        assertTrue(body.contains("D1, D2"));
        assertTrue(body.contains(reservation.reservationId().toString()));
        assertTrue(body.contains("<svg"));
    }

    @Test
    void failureCancellationAndRefundNotificationsAreEnqueuedAndDelivered() {
        reset(emailSender);

        UUID userId = createUser("Diya Nair", "diya");
        Long showId = createShowWithSeats(2);
        List<Long> seats = seatIds(showId);

        // 1. Mock payment failure + cancellation
        ReservationResponse res1 = reservationService.createReservation(
                userId,
                new AuthenticatedReservationRequest(UUID.randomUUID(), showId, List.of(seats.get(0))));
        PaymentOrderResponse mockOrder = mockPaymentService.createOrder(
                userId, res1.reservationId());
        mockPaymentService.simulatePayment(
                userId, mockOrder.orderId(), SimulatePaymentRequest.Outcome.FAILURE);
        reservationService.cancelReservation(userId, res1.reservationId());

        // 2. Late capture -> refund initiated -> refund completed
        ReservationResponse res2 = reservationService.createReservation(
                userId,
                new AuthenticatedReservationRequest(UUID.randomUUID(), showId, List.of(seats.get(1))));
        UUID lateOrderId = UUID.randomUUID();
        String lateProviderId = "order_" + lateOrderId.toString().replace("-", "");
        jdbc.update("""
                INSERT INTO payment_orders (
                    id, reservation_id, user_id, provider,
                    provider_order_id, amount_paise, currency, status
                )
                VALUES (?, ?, ?, 'RAZORPAY', ?, 50000, 'INR', 'CREATED')
                """, lateOrderId, res2.reservationId(), userId, lateProviderId);

        jdbc.update("""
                UPDATE reservations SET expires_at = CURRENT_TIMESTAMP - INTERVAL '2 minutes' WHERE id = ?
                """, res2.reservationId());
        jdbc.update("""
                UPDATE show_seats SET hold_expires_at = CURRENT_TIMESTAMP - INTERVAL '2 minutes' WHERE hold_token = ?
                """, res2.reservationId());
        expiryJob.runCleanup();

        String latePayId = "pay_" + UUID.randomUUID().toString().replace("-", "");
        fulfillmentEngine.applyVerifiedCapture(
                userId,
                lateOrderId,
                new PaymentFulfillmentEngine.VerifiedCapture(
                        lateProviderId, latePayId, lateOrderId.toString(), 50000L, "INR"));
        outboxService.enqueueRefundCompletedByPaymentId(latePayId);

        outboxJob.runNow();

        List<String> sentTypes = jdbc.queryForList("""
                SELECT notification_type FROM email_outbox
                WHERE user_id = ? AND status = 'SENT'
                """, String.class, userId);

        assertTrue(sentTypes.contains("RESERVATION_CREATED"));
        assertTrue(sentTypes.contains("PAYMENT_FAILURE"));
        assertTrue(sentTypes.contains("RESERVATION_CANCELLED"));
        assertTrue(sentTypes.contains("REFUND_INITIATED"));
        assertTrue(sentTypes.contains("REFUND_COMPLETED"));
    }

    @Test
    void failedDeliveryRetriesWithBackoffAndMarksFailedWhenExhausted() {
        reset(emailSender);

        UUID userId = createUser("Retry User", "retry");
        Long showId = createShowWithSeats(1);
        List<Long> seats = seatIds(showId);

        doThrow(new IllegalStateException("SMTP 421 temporary failure"))
                .when(emailSender).send(anyString(), anyString(), anyString());

        ReservationResponse res = reservationService.createReservation(
                userId,
                new AuthenticatedReservationRequest(UUID.randomUUID(), showId, seats));

        // Attempt 1 fails -> stays PENDING with attempt_count = 1
        var first = outboxJob.runNow();
        assertTrue(first.retried() >= 1);

        String dedupKey = "RESERVATION_CREATED:" + res.reservationId();
        String statusAfterFirst = jdbc.queryForObject(
                "SELECT status FROM email_outbox WHERE dedup_key = ?", String.class, dedupKey);
        Integer attemptsAfterFirst = jdbc.queryForObject(
                "SELECT attempt_count FROM email_outbox WHERE dedup_key = ?", Integer.class, dedupKey);
        assertEquals("PENDING", statusAfterFirst);
        assertEquals(1, attemptsAfterFirst);

        // Advance next_attempt_at so attempt 2 runs immediately and exhausts max_attempts=2.
        jdbc.update("""
                UPDATE email_outbox SET next_attempt_at = CURRENT_TIMESTAMP - INTERVAL '1 second'
                WHERE dedup_key = ?
                """, dedupKey);

        var second = outboxJob.runNow();
        assertTrue(second.failed() >= 1);

        String statusAfterSecond = jdbc.queryForObject(
                "SELECT status FROM email_outbox WHERE dedup_key = ?", String.class, dedupKey);
        String lastError = jdbc.queryForObject(
                "SELECT last_error FROM email_outbox WHERE dedup_key = ?", String.class, dedupKey);
        assertEquals("FAILED", statusAfterSecond);
        assertNotNull(lastError);
        assertTrue(lastError.contains("SMTP 421"));
    }

    @Test
    void forgotAndResetPasswordFlowEnqueuesResetEmailAndIsSingleUse() {
        reset(emailSender);

        String email = "forgot-" + UUID.randomUUID() + "@flashtix.test";
        authService.register(new RegisterRequest("Forgot Tester", email, "InitialPass123!"));

        // Unknown email silently does nothing (prevents user enumeration).
        authService.requestPasswordReset("nonexistent-" + UUID.randomUUID() + "@flashtix.test");

        // Known active email enqueues PASSWORD_RESET.
        authService.requestPasswordReset(email);
        outboxJob.runNow();

        ArgumentCaptor<String> subjectCap = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> htmlCap = ArgumentCaptor.forClass(String.class);
        verify(emailSender, times(1)).send(eq(email), subjectCap.capture(), htmlCap.capture());
        assertTrue(subjectCap.getValue().contains("Password Reset"));

        Matcher matcher = Pattern.compile("resetToken=([A-Za-z0-9_-]+)").matcher(htmlCap.getValue());
        assertTrue(matcher.find(), "Reset email must contain resetToken URL parameter");
        String rawToken = matcher.group(1);

        // Reset password with valid token -> old password rejected, new password succeeds.
        authService.resetPassword(rawToken, "BrandNewPass#456");

        assertThrows(Exception.class,
                () -> authService.login(new LoginRequest(email, "InitialPass123!")));
        AuthResponse ok = authService.login(new LoginRequest(email, "BrandNewPass#456"));
        assertEquals(email, ok.email());

        // Reusing the same single-use token must fail.
        assertThrows(Exception.class,
                () -> authService.resetPassword(rawToken, "AnotherPass#789"));
    }
}
