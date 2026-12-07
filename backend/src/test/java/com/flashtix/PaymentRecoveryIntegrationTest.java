package com.flashtix;

import com.flashtix.dto.AuthenticatedReservationRequest;
import com.flashtix.dto.ReservationResponse;
import com.flashtix.service.AuthenticatedReservationService;
import com.flashtix.service.PaymentRecoveryJob;
import com.flashtix.service.RazorpayReconciliationClient;
import com.flashtix.service.RazorpayReconciliationClient.ProviderOrder;
import com.flashtix.service.RazorpayReconciliationClient.ProviderPayment;
import com.flashtix.service.RazorpayScheduledReconciliationService;
import com.flashtix.service.RazorpayWebhookProcessor;
import com.flashtix.service.RazorpayWebhookService;
import com.flashtix.service.ReservationExpiryJob;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "flashtix.jwt.secret-base64=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
        "flashtix.razorpay.webhook-secret=flashtix-test-webhook-secret-2026",
        "flashtix.razorpay.orders-enabled=true",
        "flashtix.razorpay.key-id=rzp_test_recovery123",
        "flashtix.razorpay.key-secret=test_secret_123456",
        "flashtix.razorpay.recovery-job-enabled=false",
        "flashtix.razorpay.recovery-min-age-seconds=0",
        "flashtix.kafka.enabled=false",
        "spring.kafka.listener.auto-startup=false"
})
@ActiveProfiles("dev")
@Testcontainers
class PaymentRecoveryIntegrationTest {

    private static final String WEBHOOK_SECRET = "flashtix-test-webhook-secret-2026";

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    @MockitoBean
    private RazorpayReconciliationClient reconciliationClient;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private AuthenticatedReservationService authenticatedService;

    @Autowired
    private ReservationExpiryJob reservationExpiryJob;

    @Autowired
    private RazorpayWebhookService webhookService;

    @Autowired
    private RazorpayWebhookProcessor webhookProcessor;

    @Autowired
    private RazorpayScheduledReconciliationService scheduledReconciliationService;

    @Autowired
    private PaymentRecoveryJob paymentRecoveryJob;

    private UUID createUser() {
        UUID userId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id, full_name, email, password_hash, role, enabled)
                VALUES (?, 'Recovery Tester', ?, 'hash', 'USER', TRUE)
                """,
                userId,
                "recovery-" + userId + "@flashtix.test");
        return userId;
    }

    private Long createShowWithSeats(int seatCount) {
        Long venueId = jdbc.queryForObject("""
                INSERT INTO venues (name, city)
                VALUES ('Recovery Arena', 'Bengaluru')
                RETURNING id
                """, Long.class);

        Long eventId = jdbc.queryForObject("""
                INSERT INTO events (title, description, category, start_time, venue_name, city)
                VALUES ('Recovery Concert', 'Test event', 'CONCERT', ?, 'Recovery Arena', 'Bengaluru')
                RETURNING id
                """,
                Long.class,
                java.sql.Timestamp.from(Instant.now().plus(2, ChronoUnit.DAYS)));

        Long showId = jdbc.queryForObject("""
                INSERT INTO event_shows (event_id, venue_id, start_time, status)
                VALUES (?, ?, ?, 'SCHEDULED')
                RETURNING id
                """,
                Long.class,
                eventId,
                venueId,
                java.sql.Timestamp.from(Instant.now().plus(2, ChronoUnit.DAYS)));

        for (int i = 1; i <= seatCount; i++) {
            Long seatId = jdbc.queryForObject("""
                    INSERT INTO seats (venue_id, row_label, seat_number, seat_type)
                    VALUES (?, 'A', ?, 'STANDARD')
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

    private UUID insertOrder(UUID userId, ReservationResponse reservation, String providerOrderId) {
        UUID orderId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO payment_orders (
                    id, reservation_id, user_id, provider,
                    provider_order_id, amount_paise, currency, status
                )
                VALUES (?, ?, ?, 'RAZORPAY', ?, ?, 'INR', 'PENDING')
                """,
                orderId,
                reservation.reservationId(),
                userId,
                providerOrderId,
                reservation.totalPrice().movePointRight(2).longValueExact());
        return orderId;
    }

    private static String sign(byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(rawBody));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Test
    void webhookRecoversBookingWhenCustomerClosesBrowserBeforeCallback() {
        UUID userId = createUser();
        Long showId = createShowWithSeats(2);
        List<Long> seats = seatIdsForShow(showId);

        ReservationResponse reservation = authenticatedService.createReservation(
                userId,
                new AuthenticatedReservationRequest(UUID.randomUUID(), showId, seats));

        String providerOrderId = "order_" + UUID.randomUUID().toString().replace("-", "");
        String paymentId = "pay_" + UUID.randomUUID().toString().replace("-", "");
        UUID orderId = insertOrder(userId, reservation, providerOrderId);

        when(reconciliationClient.fetchOrder(providerOrderId)).thenReturn(
                new ProviderOrder(providerOrderId, orderId.toString(), 99800L, "INR", "paid"));
        when(reconciliationClient.fetchPayments(providerOrderId)).thenReturn(List.of(
                new ProviderPayment(paymentId, providerOrderId, 99800L, "INR", "captured", 0L)));

        byte[] body = """
                {
                  "entity": "event",
                  "event": "payment.captured",
                  "payload": {
                    "payment": {
                      "entity": {
                        "id": "%s",
                        "order_id": "%s",
                        "status": "captured"
                      }
                    }
                  }
                }
                """.formatted(paymentId, providerOrderId).getBytes(StandardCharsets.UTF_8);

        String eventId = "evt_" + UUID.randomUUID();
        webhookService.receive(body, sign(body), eventId);

        var run = paymentRecoveryJob.runRecovery();
        assertEquals(1, run.webhooks().processed());

        String resStatus = jdbc.queryForObject(
                "SELECT status FROM reservations WHERE id = ?",
                String.class, reservation.reservationId());
        String orderStatus = jdbc.queryForObject(
                "SELECT status FROM payment_orders WHERE id = ?",
                String.class, orderId);
        String webhookStatus = jdbc.queryForObject(
                "SELECT processing_status FROM payment_webhook_events WHERE provider_event_id = ?",
                String.class, eventId);

        assertEquals("CONFIRMED", resStatus);
        assertEquals("SUCCEEDED", orderStatus);
        assertEquals("PROCESSED", webhookStatus);
    }

    @Test
    void scheduledReconciliationAttachesMissingProviderOrderByReceiptAndFulfills() {
        UUID userId = createUser();
        Long showId = createShowWithSeats(1);
        List<Long> seats = seatIdsForShow(showId);

        ReservationResponse reservation = authenticatedService.createReservation(
                userId,
                new AuthenticatedReservationRequest(UUID.randomUUID(), showId, seats));

        UUID orderId = insertOrder(userId, reservation, null);
        String providerOrderId = "order_" + UUID.randomUUID().toString().replace("-", "");
        String paymentId = "pay_" + UUID.randomUUID().toString().replace("-", "");

        when(reconciliationClient.fetchOrdersByReceipt(orderId.toString())).thenReturn(List.of(
                new ProviderOrder(providerOrderId, orderId.toString(), 49900L, "INR", "paid")));
        when(reconciliationClient.fetchOrder(providerOrderId)).thenReturn(
                new ProviderOrder(providerOrderId, orderId.toString(), 49900L, "INR", "paid"));
        when(reconciliationClient.fetchPayments(providerOrderId)).thenReturn(List.of(
                new ProviderPayment(paymentId, providerOrderId, 49900L, "INR", "captured", 0L)));

        var batch = scheduledReconciliationService.reconcilePendingOrders();

        assertEquals(1, batch.attachedProviderOrders());
        assertEquals(1, batch.fulfilled());

        String storedProviderOrderId = jdbc.queryForObject(
                "SELECT provider_order_id FROM payment_orders WHERE id = ?",
                String.class, orderId);
        String resStatus = jdbc.queryForObject(
                "SELECT status FROM reservations WHERE id = ?",
                String.class, reservation.reservationId());

        assertEquals(providerOrderId, storedProviderOrderId);
        assertEquals("CONFIRMED", resStatus);
    }

    @Test
    void lateCaptureCreatesCompensationAndRefundWebhookResolvesIt() {
        UUID userId = createUser();
        Long showId = createShowWithSeats(1);
        List<Long> seats = seatIdsForShow(showId);

        ReservationResponse reservation = authenticatedService.createReservation(
                userId,
                new AuthenticatedReservationRequest(UUID.randomUUID(), showId, seats));

        String providerOrderId = "order_" + UUID.randomUUID().toString().replace("-", "");
        String paymentId = "pay_" + UUID.randomUUID().toString().replace("-", "");
        UUID orderId = insertOrder(userId, reservation, providerOrderId);

        jdbc.update("""
                UPDATE reservations
                SET expires_at = CURRENT_TIMESTAMP - INTERVAL '2 minutes'
                WHERE id = ?
                """, reservation.reservationId());
        jdbc.update("""
                UPDATE show_seats
                SET hold_expires_at = CURRENT_TIMESTAMP - INTERVAL '2 minutes'
                WHERE hold_token = ?
                """, reservation.reservationId());
        reservationExpiryJob.runCleanup();

        when(reconciliationClient.fetchOrder(providerOrderId)).thenReturn(
                new ProviderOrder(providerOrderId, orderId.toString(), 49900L, "INR", "paid"));
        when(reconciliationClient.fetchPayments(providerOrderId)).thenReturn(List.of(
                new ProviderPayment(paymentId, providerOrderId, 49900L, "INR", "captured", 0L)));

        var batch = scheduledReconciliationService.reconcilePendingOrders();
        assertEquals(1, batch.compensationCreated());

        String compStatus = jdbc.queryForObject(
                "SELECT status FROM payment_compensation_cases WHERE payment_order_id = ?",
                String.class, orderId);
        assertEquals("OPEN", compStatus);

        byte[] refundBody = """
                {
                  "entity": "event",
                  "event": "refund.processed",
                  "payload": {
                    "refund": {
                      "entity": {
                        "id": "rfnd_123",
                        "payment_id": "%s"
                      }
                    }
                  }
                }
                """.formatted(paymentId).getBytes(StandardCharsets.UTF_8);

        String refundEventId = "evt_refund_" + UUID.randomUUID();
        webhookService.receive(refundBody, sign(refundBody), refundEventId);

        var webhookRun = webhookProcessor.processPendingBatch();
        assertEquals(1, webhookRun.processed());

        String resolvedStatus = jdbc.queryForObject(
                "SELECT status FROM payment_compensation_cases WHERE payment_order_id = ?",
                String.class, orderId);
        assertEquals("RESOLVED", resolvedStatus);
    }
}
