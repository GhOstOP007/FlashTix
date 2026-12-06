package com.flashtix.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.UUID;

@Service
@Profile("dev")
@ConditionalOnProperty(name = "flashtix.razorpay.orders-enabled", havingValue = "true")
public class RazorpayWebhookProcessor {

    private static final Logger log = LoggerFactory.getLogger(RazorpayWebhookProcessor.class);
    private static final String PROVIDER = "RAZORPAY";
    private static final int BATCH_SIZE = 50;
    private static final int MAX_ERROR_LENGTH = 500;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final JsonMapper jsonMapper;
    private final RazorpayReconciliationClient reconciliationClient;
    private final RazorpayVerifiedFulfillmentService fulfillmentService;
    private final EmailOutboxService emailOutboxService;
    private final int maxAttempts;

    public record ProcessingSummary(
            int claimed,
            int processed,
            int retried,
            int failed) {
    }

    private record ClaimedEvent(
            UUID id,
            String providerEventId,
            String eventType,
            String payloadJson,
            String providerOrderId,
            String providerPaymentId,
            int attemptCount) {
    }

    private record OrderOwner(
            UUID orderId,
            UUID userId,
            UUID reservationId) {
    }

    private static final class NonRetryableWebhookException extends RuntimeException {
        NonRetryableWebhookException(String message) {
            super(message);
        }
    }

    public RazorpayWebhookProcessor(
            JdbcTemplate jdbc,
            PlatformTransactionManager txManager,
            JsonMapper jsonMapper,
            RazorpayReconciliationClient reconciliationClient,
            RazorpayVerifiedFulfillmentService fulfillmentService,
            EmailOutboxService emailOutboxService,
            @Value("${flashtix.razorpay.webhook-max-attempts:5}") int maxAttempts) {

        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
        this.jsonMapper = jsonMapper;
        this.reconciliationClient = reconciliationClient;
        this.fulfillmentService = fulfillmentService;
        this.emailOutboxService = emailOutboxService;
        this.maxAttempts = Math.max(1, maxAttempts);
    }

    /**
     * Claims a batch of durable RECEIVED webhook events,
     * processes each outside any DB lock, and records the outcome.
     */
    public ProcessingSummary processPendingBatch() {

        List<ClaimedEvent> claimed = tx.execute(status -> claimBatch());
        if (claimed == null || claimed.isEmpty()) {
            return new ProcessingSummary(0, 0, 0, 0);
        }

        int processed = 0;
        int retried = 0;
        int failed = 0;

        for (ClaimedEvent event : claimed) {
            try {
                handleEvent(event);
                tx.executeWithoutResult(status -> markProcessed(event.id()));
                processed++;
            } catch (NonRetryableWebhookException ex) {
                log.warn("Non-retryable Razorpay webhook failure for event {}: {}",
                        event.providerEventId(), ex.getMessage());
                tx.executeWithoutResult(status -> markFailed(event.id(), ex.getMessage()));
                failed++;
            } catch (Exception ex) {
                if (isNonRetryableResponse(ex) || event.attemptCount() >= maxAttempts) {
                    log.warn("Razorpay webhook event {} failed permanently after {} attempt(s): {}",
                            event.providerEventId(), event.attemptCount(), ex.getMessage());
                    tx.executeWithoutResult(status -> markFailed(event.id(), ex.getMessage()));
                    failed++;
                } else {
                    int backoffSeconds = computeBackoffSeconds(event.attemptCount());
                    log.warn("Transient failure processing Razorpay webhook {} (attempt {}/{}), retrying in {}s: {}",
                            event.providerEventId(), event.attemptCount(), maxAttempts,
                            backoffSeconds, ex.getMessage());
                    tx.executeWithoutResult(status -> scheduleRetry(event.id(), ex.getMessage(), backoffSeconds));
                    retried++;
                }
            }
        }

        return new ProcessingSummary(claimed.size(), processed, retried, failed);
    }

    private List<ClaimedEvent> claimBatch() {
        List<ClaimedEvent> events = jdbc.query("""
                SELECT id, provider_event_id, event_type,
                       payload_json, provider_order_id,
                       provider_payment_id, attempt_count
                FROM payment_webhook_events
                WHERE provider = ?
                  AND processing_status = 'RECEIVED'
                  AND next_attempt_at <= clock_timestamp()
                ORDER BY next_attempt_at, received_at, id
                LIMIT ?
                FOR UPDATE SKIP LOCKED
                """,
                (rs, n) -> new ClaimedEvent(
                        rs.getObject("id", UUID.class),
                        rs.getString("provider_event_id"),
                        rs.getString("event_type"),
                        rs.getString("payload_json"),
                        rs.getString("provider_order_id"),
                        rs.getString("provider_payment_id"),
                        rs.getInt("attempt_count") + 1),
                PROVIDER,
                BATCH_SIZE);

        for (ClaimedEvent event : events) {
            jdbc.update("""
                    UPDATE payment_webhook_events
                    SET attempt_count = ?,
                        next_attempt_at = clock_timestamp() + INTERVAL '60 seconds',
                        updated_at = clock_timestamp()
                    WHERE id = ?
                      AND processing_status = 'RECEIVED'
                    """,
                    event.attemptCount(),
                    event.id());
        }

        return events;
    }

    private void handleEvent(ClaimedEvent event) {
        if (event.payloadJson() == null || event.payloadJson().isBlank()) {
            throw new NonRetryableWebhookException("Webhook payload_json is missing");
        }

        JsonNode root;
        try {
            root = jsonMapper.readTree(event.payloadJson());
        } catch (Exception ex) {
            throw new NonRetryableWebhookException("Webhook payload_json is invalid JSON");
        }

        switch (event.eventType()) {
            case "payment.captured", "order.paid" -> handleCaptureEvent(event, root);
            case "payment.authorized" -> handleAuthorizedEvent(event, root);
            case "payment.failed" -> handleFailedEvent(event, root);
            case "refund.created" -> handleRefundEvent(event, root, false);
            case "refund.processed" -> handleRefundEvent(event, root, true);
            default -> log.debug("Ignoring informational Razorpay webhook event type {}", event.eventType());
        }
    }

    private void handleCaptureEvent(ClaimedEvent event, JsonNode root) {
        String providerOrderId = resolveProviderOrderId(event, root);
        if (providerOrderId == null) {
            throw new NonRetryableWebhookException("Capture webhook is missing provider order ID");
        }

        OrderOwner owner = resolveOrAttachLocalOrder(providerOrderId, root);
        if (owner == null) {
            throw new IllegalStateException("Local payment order not found for " + providerOrderId);
        }

        // Independently verify order + payment state via Razorpay API
        // before fulfilling or opening compensation cases.
        fulfillmentService.fulfill(owner.userId(), owner.orderId());
    }

    private void handleAuthorizedEvent(ClaimedEvent event, JsonNode root) {
        String providerOrderId = resolveProviderOrderId(event, root);
        if (providerOrderId == null) {
            return;
        }

        OrderOwner owner = resolveOrAttachLocalOrder(providerOrderId, root);
        if (owner == null) {
            throw new IllegalStateException("Local payment order not found for " + providerOrderId);
        }

        jdbc.update("""
                UPDATE payment_orders
                SET status = 'PENDING',
                    updated_at = clock_timestamp()
                WHERE id = ?
                  AND user_id = ?
                  AND status = 'CREATED'
                """,
                owner.orderId(),
                owner.userId());

        emailOutboxService.enqueuePaymentPending(
                owner.userId(),
                owner.reservationId(),
                owner.orderId());
    }

    private void handleFailedEvent(ClaimedEvent event, JsonNode root) {
        String providerOrderId = resolveProviderOrderId(event, root);
        String providerPaymentId = resolveProviderPaymentId(event, root);

        if (providerOrderId == null || providerPaymentId == null) {
            return;
        }

        OrderOwner owner = resolveOrAttachLocalOrder(providerOrderId, root);
        if (owner == null) {
            return;
        }

        String errorCode = textAt(root, "payload", "payment", "entity", "error_code");
        if (errorCode != null && errorCode.length() > 100) {
            errorCode = errorCode.substring(0, 100);
        }

        jdbc.update("""
                INSERT INTO payment_attempts (
                    id, payment_order_id, provider,
                    provider_payment_id, status, failure_code
                )
                VALUES (?, ?, 'RAZORPAY', ?, 'FAILED', ?)
                ON CONFLICT DO NOTHING
                """,
                UUID.randomUUID(),
                owner.orderId(),
                providerPaymentId,
                errorCode);

        emailOutboxService.enqueuePaymentFailure(
                owner.userId(),
                owner.reservationId(),
                owner.orderId(),
                providerPaymentId,
                errorCode);
    }

    private void handleRefundEvent(ClaimedEvent event, JsonNode root, boolean processed) {
        String providerPaymentId = resolveProviderPaymentId(event, root);
        if (providerPaymentId == null) {
            throw new NonRetryableWebhookException("Refund webhook is missing provider payment ID");
        }

        if (processed) {
            jdbc.update("""
                    UPDATE payment_compensation_cases
                    SET status = 'RESOLVED',
                        resolved_at = clock_timestamp()
                    WHERE provider = ?
                      AND provider_payment_id = ?
                      AND status <> 'RESOLVED'
                    """,
                    PROVIDER,
                    providerPaymentId);

            emailOutboxService.enqueueRefundCompletedByPaymentId(providerPaymentId);
        } else {
            jdbc.update("""
                    UPDATE payment_compensation_cases
                    SET status = 'REFUND_PENDING'
                    WHERE provider = ?
                      AND provider_payment_id = ?
                      AND status IN ('OPEN', 'UNDER_REVIEW')
                    """,
                    PROVIDER,
                    providerPaymentId);
        }
    }

    private OrderOwner resolveOrAttachLocalOrder(String providerOrderId, JsonNode root) {
        List<OrderOwner> direct = findByProviderOrderId(providerOrderId);
        if (!direct.isEmpty()) {
            return direct.get(0);
        }

        // If Razorpay order creation timed out locally, try matching via receipt.
        String receipt = textAt(root, "payload", "order", "entity", "receipt");
        RazorpayReconciliationClient.ProviderOrder fetchedOrder = null;

        if (receipt == null) {
            fetchedOrder = reconciliationClient.fetchOrder(providerOrderId);
            receipt = fetchedOrder.receipt();
        }

        UUID localOrderId = parseUuid(receipt);
        if (localOrderId == null) {
            return null;
        }

        if (fetchedOrder == null) {
            fetchedOrder = reconciliationClient.fetchOrder(providerOrderId);
        }

        final RazorpayReconciliationClient.ProviderOrder verified = fetchedOrder;
        tx.executeWithoutResult(status -> jdbc.update("""
                UPDATE payment_orders
                SET provider_order_id = ?,
                    updated_at = clock_timestamp()
                WHERE id = ?
                  AND provider = 'RAZORPAY'
                  AND provider_order_id IS NULL
                  AND amount_paise = ?
                  AND currency = ?
                """,
                verified.id(),
                localOrderId,
                verified.amount(),
                verified.currency()));

        List<OrderOwner> attached = findByProviderOrderId(providerOrderId);
        return attached.isEmpty() ? null : attached.get(0);
    }

    private List<OrderOwner> findByProviderOrderId(String providerOrderId) {
        return jdbc.query("""
                SELECT id, user_id, reservation_id
                FROM payment_orders
                WHERE provider = ?
                  AND provider_order_id = ?
                """,
                (rs, n) -> new OrderOwner(
                        rs.getObject("id", UUID.class),
                        rs.getObject("user_id", UUID.class),
                        rs.getObject("reservation_id", UUID.class)),
                PROVIDER,
                providerOrderId);
    }

    private void markProcessed(UUID eventId) {
        jdbc.update("""
                UPDATE payment_webhook_events
                SET processing_status = 'PROCESSED',
                    processed_at = clock_timestamp(),
                    last_error = NULL,
                    updated_at = clock_timestamp()
                WHERE id = ?
                """,
                eventId);
    }

    private void scheduleRetry(UUID eventId, String error, int backoffSeconds) {
        jdbc.update("""
                UPDATE payment_webhook_events
                SET processing_status = 'RECEIVED',
                    next_attempt_at = clock_timestamp() + (? * INTERVAL '1 second'),
                    last_error = ?,
                    updated_at = clock_timestamp()
                WHERE id = ?
                """,
                backoffSeconds,
                truncateError(error),
                eventId);
    }

    private void markFailed(UUID eventId, String error) {
        jdbc.update("""
                UPDATE payment_webhook_events
                SET processing_status = 'FAILED',
                    last_error = ?,
                    updated_at = clock_timestamp()
                WHERE id = ?
                """,
                truncateError(error),
                eventId);
    }

    private static String resolveProviderOrderId(ClaimedEvent event, JsonNode root) {
        if (event.providerOrderId() != null && !event.providerOrderId().isBlank()) {
            return event.providerOrderId();
        }
        String fromPayment = textAt(root, "payload", "payment", "entity", "order_id");
        return fromPayment != null ? fromPayment : textAt(root, "payload", "order", "entity", "id");
    }

    private static String resolveProviderPaymentId(ClaimedEvent event, JsonNode root) {
        if (event.providerPaymentId() != null && !event.providerPaymentId().isBlank()) {
            return event.providerPaymentId();
        }
        String fromPayment = textAt(root, "payload", "payment", "entity", "id");
        return fromPayment != null ? fromPayment : textAt(root, "payload", "refund", "entity", "payment_id");
    }

    private static String textAt(JsonNode root, String... path) {
        JsonNode current = root;
        for (String segment : path) {
            if (current == null || !current.isObject()) {
                return null;
            }
            current = current.get(segment);
        }
        if (current == null || !current.isTextual()) {
            return null;
        }
        String value = current.asText().trim();
        return value.isEmpty() ? null : value;
    }

    private static UUID parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static boolean isNonRetryableResponse(Exception ex) {
        if (ex instanceof ResponseStatusException rse) {
            int code = rse.getStatusCode().value();
            return code == HttpStatus.BAD_REQUEST.value()
                    || code == HttpStatus.NOT_FOUND.value()
                    || (code == HttpStatus.CONFLICT.value()
                            && rse.getReason() != null
                            && (rse.getReason().contains("Refunded payments")
                                    || rse.getReason().contains("mismatch")
                                    || rse.getReason().contains("Conflicting")));
        }
        return false;
    }

    private static int computeBackoffSeconds(int attemptCount) {
        long seconds = 5L * (1L << Math.min(6, Math.max(0, attemptCount - 1)));
        return (int) Math.min(300L, seconds);
    }

    private static String truncateError(String error) {
        if (error == null) {
            return null;
        }
        return error.length() <= MAX_ERROR_LENGTH
                ? error
                : error.substring(0, MAX_ERROR_LENGTH);
    }
}
