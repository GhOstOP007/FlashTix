package com.flashtix.service;

import com.flashtix.service.PaymentReconciliationRules.Decision;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
@Profile("dev")
@ConditionalOnProperty(name = "flashtix.razorpay.orders-enabled", havingValue = "true")
public class RazorpayScheduledReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(RazorpayScheduledReconciliationService.class);
    private static final String PROVIDER = "RAZORPAY";
    private static final int BATCH_SIZE = 50;
    private static final int MAX_ERROR_LENGTH = 500;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final RazorpayReconciliationClient reconciliationClient;
    private final RazorpayReconciliationService reconciliationService;
    private final RazorpayVerifiedFulfillmentService fulfillmentService;
    private final int minAgeSeconds;
    private final int unpaidGraceMinutes;

    public record ReconciliationBatchResult(
            int inspected,
            int attachedProviderOrders,
            int fulfilled,
            int compensationCreated,
            int closedAsExpiredOrFailed,
            int errors) {
    }

    private record PendingOrder(
            UUID id,
            UUID userId,
            UUID reservationId,
            String providerOrderId,
            long amountPaise,
            String currency,
            String status,
            int reconciliationAttempts,
            String reservationStatus,
            Instant reservationExpiresAt) {
    }

    public RazorpayScheduledReconciliationService(
            JdbcTemplate jdbc,
            PlatformTransactionManager txManager,
            RazorpayReconciliationClient reconciliationClient,
            RazorpayReconciliationService reconciliationService,
            RazorpayVerifiedFulfillmentService fulfillmentService,
            @Value("${flashtix.razorpay.recovery-min-age-seconds:15}") int minAgeSeconds,
            @Value("${flashtix.razorpay.unpaid-grace-minutes:15}") int unpaidGraceMinutes) {

        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
        this.reconciliationClient = reconciliationClient;
        this.reconciliationService = reconciliationService;
        this.fulfillmentService = fulfillmentService;
        this.minAgeSeconds = Math.max(0, minAgeSeconds);
        this.unpaidGraceMinutes = Math.max(0, unpaidGraceMinutes);
    }

    public ReconciliationBatchResult reconcilePendingOrders() {
        return reconcilePendingOrders(minAgeSeconds, unpaidGraceMinutes);
    }

    public ReconciliationBatchResult reconcilePendingOrders(
            int overrideMinAgeSeconds,
            int overrideUnpaidGraceMinutes) {

        List<PendingOrder> candidates = tx.execute(status -> claimCandidates(overrideMinAgeSeconds));
        if (candidates == null || candidates.isEmpty()) {
            return new ReconciliationBatchResult(0, 0, 0, 0, 0, 0);
        }

        int attached = 0;
        int fulfilled = 0;
        int compensation = 0;
        int closed = 0;
        int errors = 0;

        Instant now = Instant.now();

        for (PendingOrder order : candidates) {
            try {
                String providerOrderId = order.providerOrderId();

                if (providerOrderId == null || providerOrderId.isBlank()) {
                    providerOrderId = attachProviderOrderByReceipt(order);
                    if (providerOrderId != null) {
                        attached++;
                    } else {
                        if (isPastGraceWindow(order, now, overrideUnpaidGraceMinutes)) {
                            int updated = closeOrderWithoutCapture(order.id());
                            if (updated > 0) {
                                closed++;
                            }
                        } else {
                            recordReconciliationOutcome(order.id(), order.reconciliationAttempts(), 30, null);
                        }
                        continue;
                    }
                }

                var report = reconciliationService.reconcile(order.userId(), order.id());
                Decision decision = report.decision();

                if (decision == Decision.CAPTURED_AWAITING_FULFILLMENT
                        || decision == Decision.LATE_CAPTURE_REVIEW) {

                    var result = fulfillmentService.fulfill(order.userId(), order.id());
                    if ("CONFIRMED".equals(result.outcome())) {
                        fulfilled++;
                    } else if ("COMPENSATION_REQUIRED".equals(result.outcome())) {
                        compensation++;
                    }
                    recordReconciliationOutcome(order.id(), order.reconciliationAttempts(), 60, null);
                } else if (decision == Decision.UNPAID
                        && isPastGraceWindow(order, now, overrideUnpaidGraceMinutes)) {

                    int updated = closeOrderWithoutCapture(order.id());
                    if (updated > 0) {
                        closed++;
                    }
                } else if (decision == Decision.REQUIRES_INVESTIGATION) {
                    log.warn("Payment order {} requires manual investigation (providerOrderId={})",
                            order.id(), providerOrderId);
                    recordReconciliationOutcome(
                            order.id(),
                            order.reconciliationAttempts(),
                            300,
                            "Requires investigation: " + report.message());
                } else {
                    recordReconciliationOutcome(order.id(), order.reconciliationAttempts(), 30, null);
                }

            } catch (Exception ex) {
                errors++;
                log.warn("Scheduled reconciliation error for payment order {}: {}",
                        order.id(), ex.getMessage());
                int backoff = computeBackoffSeconds(order.reconciliationAttempts());
                recordReconciliationOutcome(order.id(), order.reconciliationAttempts(), backoff, ex.getMessage());
            }
        }

        return new ReconciliationBatchResult(
                candidates.size(),
                attached,
                fulfilled,
                compensation,
                closed,
                errors);
    }

    private List<PendingOrder> claimCandidates(int ageSeconds) {
        List<PendingOrder> orders = jdbc.query("""
                SELECT
                    p.id,
                    p.user_id,
                    p.reservation_id,
                    p.provider_order_id,
                    p.amount_paise,
                    p.currency,
                    p.status,
                    p.reconciliation_attempts,
                    r.status AS reservation_status,
                    r.expires_at AS reservation_expires_at
                FROM payment_orders p
                JOIN reservations r
                  ON r.id = p.reservation_id
                 AND r.user_id = p.user_id
                JOIN users u
                  ON u.id = p.user_id
                WHERE p.provider = ?
                  AND p.status IN ('CREATED', 'PENDING')
                  AND u.enabled = TRUE
                  AND p.next_reconcile_at <= clock_timestamp()
                  AND p.created_at <= clock_timestamp() - (? * INTERVAL '1 second')
                  AND NOT EXISTS (
                      SELECT 1
                      FROM payment_compensation_cases c
                      WHERE c.payment_order_id = p.id
                  )
                ORDER BY p.next_reconcile_at, p.created_at, p.id
                LIMIT ?
                FOR UPDATE OF p SKIP LOCKED
                """,
                (rs, n) -> new PendingOrder(
                        rs.getObject("id", UUID.class),
                        rs.getObject("user_id", UUID.class),
                        rs.getObject("reservation_id", UUID.class),
                        rs.getString("provider_order_id"),
                        rs.getLong("amount_paise"),
                        rs.getString("currency"),
                        rs.getString("status"),
                        rs.getInt("reconciliation_attempts") + 1,
                        rs.getString("reservation_status"),
                        rs.getTimestamp("reservation_expires_at").toInstant()),
                PROVIDER,
                ageSeconds,
                BATCH_SIZE);

        for (PendingOrder order : orders) {
            jdbc.update("""
                    UPDATE payment_orders
                    SET reconciliation_attempts = ?,
                        next_reconcile_at = clock_timestamp() + INTERVAL '60 seconds'
                    WHERE id = ?
                      AND status IN ('CREATED', 'PENDING')
                    """,
                    order.reconciliationAttempts(),
                    order.id());
        }

        return orders;
    }

    private void recordReconciliationOutcome(
            UUID orderId,
            int attemptCount,
            int nextDelaySeconds,
            String error) {

        tx.executeWithoutResult(status -> jdbc.update("""
                UPDATE payment_orders
                SET last_reconciled_at = clock_timestamp(),
                    next_reconcile_at = clock_timestamp() + (? * INTERVAL '1 second'),
                    last_reconciliation_error = ?,
                    updated_at = clock_timestamp()
                WHERE id = ?
                """,
                nextDelaySeconds,
                truncateError(error),
                orderId));
    }

    private static int computeBackoffSeconds(int attemptCount) {
        long seconds = 15L * (1L << Math.min(5, Math.max(0, attemptCount - 1)));
        return (int) Math.min(600L, seconds);
    }

    private static String truncateError(String error) {
        if (error == null) {
            return null;
        }
        return error.length() <= MAX_ERROR_LENGTH
                ? error
                : error.substring(0, MAX_ERROR_LENGTH);
    }

    private String attachProviderOrderByReceipt(PendingOrder order) {
        String receipt = order.id().toString();
        List<RazorpayReconciliationClient.ProviderOrder> matches = reconciliationClient
                .fetchOrdersByReceipt(receipt)
                .stream()
                .filter(po -> receipt.equals(po.receipt())
                        && po.amount() == order.amountPaise()
                        && order.currency().equals(po.currency()))
                .toList();

        if (matches.isEmpty()) {
            return null;
        }

        if (matches.size() > 1) {
            log.warn("Multiple Razorpay orders matched receipt {} for payment order {}; manual investigation required",
                    receipt, order.id());
            return null;
        }

        String providerOrderId = matches.get(0).id();

        tx.executeWithoutResult(status -> jdbc.update("""
                UPDATE payment_orders
                SET provider_order_id = ?,
                    updated_at = clock_timestamp()
                WHERE id = ?
                  AND provider = ?
                  AND provider_order_id IS NULL
                """,
                providerOrderId,
                order.id(),
                PROVIDER));

        return providerOrderId;
    }

    private int closeOrderWithoutCapture(UUID orderId) {
        Integer updated = tx.execute(status -> {
            Integer failedAttempts = jdbc.queryForObject("""
                    SELECT COUNT(*)
                    FROM payment_attempts
                    WHERE payment_order_id = ?
                      AND provider = ?
                      AND status = 'FAILED'
                    """,
                    Integer.class,
                    orderId,
                    PROVIDER);

            String targetStatus = (failedAttempts != null && failedAttempts > 0)
                    ? "FAILED"
                    : "EXPIRED";

            return jdbc.update("""
                    UPDATE payment_orders
                    SET status = ?,
                        last_reconciled_at = clock_timestamp(),
                        last_reconciliation_error = NULL,
                        updated_at = clock_timestamp()
                    WHERE id = ?
                      AND status IN ('CREATED', 'PENDING')
                    """,
                    targetStatus,
                    orderId);
        });

        return updated == null ? 0 : updated;
    }

    private static boolean isPastGraceWindow(
            PendingOrder order,
            Instant now,
            int graceMinutes) {

        if ("CANCELLED".equals(order.reservationStatus())) {
            return true;
        }

        if ("EXPIRED".equals(order.reservationStatus())
                || !order.reservationExpiresAt().isAfter(now)) {
            Instant cutoff = now.minus(Duration.ofMinutes(graceMinutes));
            return !order.reservationExpiresAt().isAfter(cutoff);
        }

        return false;
    }
}
