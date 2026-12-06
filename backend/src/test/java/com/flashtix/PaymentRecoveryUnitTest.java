package com.flashtix;

import com.flashtix.service.EmailOutboxService;
import com.flashtix.service.PaymentFulfillmentEngine;
import com.flashtix.service.PaymentReconciliationRules.Decision;
import com.flashtix.service.PaymentRecoveryJob;
import com.flashtix.service.RazorpayReconciliationClient;
import com.flashtix.service.RazorpayReconciliationClient.ProviderOrder;
import com.flashtix.service.RazorpayReconciliationService;
import com.flashtix.service.RazorpayReconciliationService.ReconciliationReport;
import com.flashtix.service.RazorpayScheduledReconciliationService;
import com.flashtix.service.RazorpaySignatureVerifier;
import com.flashtix.service.RazorpayVerifiedFulfillmentService;
import com.flashtix.service.RazorpayWebhookProcessor;
import com.flashtix.service.RazorpayWebhookService;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PaymentRecoveryUnitTest {

    private static PlatformTransactionManager noOpTxManager() {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any(TransactionDefinition.class)))
                .thenAnswer(inv -> new SimpleTransactionStatus());
        return manager;
    }

    @Test
    void webhookServiceStoresPayloadJsonAndExtractedIds() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        RazorpaySignatureVerifier verifier = mock(RazorpaySignatureVerifier.class);
        JsonMapper mapper = JsonMapper.builder().build();

        byte[] body = """
                {
                  "event": "payment.captured",
                  "payload": {
                    "payment": {
                      "entity": {
                        "id": "pay_abc123",
                        "order_id": "order_xyz789"
                      }
                    }
                  }
                }
                """.getBytes(StandardCharsets.UTF_8);

        when(verifier.verify(body, "sig")).thenReturn(true);
        when(jdbc.update(anyString(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1);

        RazorpayWebhookService service = new RazorpayWebhookService(jdbc, mapper, verifier);
        var receipt = service.receive(body, "sig", "evt_1");

        assertTrue(receipt.accepted());
        assertFalse(receipt.duplicate());

        ArgumentCaptor<Object> args = ArgumentCaptor.forClass(Object.class);
        verify(jdbc).update(
                contains("payload_json"),
                args.capture(), args.capture(), args.capture(), args.capture(),
                args.capture(), args.capture(), args.capture(), args.capture());

        List<Object> captured = args.getAllValues();
        assertEquals("RAZORPAY", captured.get(1));
        assertEquals("evt_1", captured.get(2));
        assertEquals("payment.captured", captured.get(3));
        assertEquals(new String(body, StandardCharsets.UTF_8), captured.get(5));
        assertEquals("order_xyz789", captured.get(6));
        assertEquals("pay_abc123", captured.get(7));
    }

    @Test
    void webhookProcessorFulfillsCapturedPaymentAndMarksProcessed() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        JsonMapper mapper = JsonMapper.builder().build();
        RazorpayReconciliationClient client = mock(RazorpayReconciliationClient.class);
        RazorpayVerifiedFulfillmentService fulfillment = mock(RazorpayVerifiedFulfillmentService.class);

        UUID eventId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID reservationId = UUID.randomUUID();

        String json = """
                {
                  "event": "payment.captured",
                  "payload": {
                    "payment": {
                      "entity": {
                        "id": "pay_111",
                        "order_id": "order_111"
                      }
                    }
                  }
                }
                """;

        when(jdbc.query(contains("FROM payment_webhook_events"), any(RowMapper.class), eq("RAZORPAY"), eq(50)))
                .thenAnswer(inv -> {
                    RowMapper<?> rm = inv.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getObject("id", UUID.class)).thenReturn(eventId);
                    when(rs.getString("provider_event_id")).thenReturn("evt_cap_1");
                    when(rs.getString("event_type")).thenReturn("payment.captured");
                    when(rs.getString("payload_json")).thenReturn(json);
                    when(rs.getString("provider_order_id")).thenReturn("order_111");
                    when(rs.getString("provider_payment_id")).thenReturn("pay_111");
                    when(rs.getInt("attempt_count")).thenReturn(0);
                    return List.of(rm.mapRow(rs, 0));
                });

        when(jdbc.query(contains("FROM payment_orders"), any(RowMapper.class), eq("RAZORPAY"), eq("order_111")))
                .thenAnswer(inv -> {
                    RowMapper<?> rm = inv.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getObject("id", UUID.class)).thenReturn(orderId);
                    when(rs.getObject("user_id", UUID.class)).thenReturn(userId);
                    return List.of(rm.mapRow(rs, 0));
                });

        when(fulfillment.fulfill(userId, orderId)).thenReturn(
                new PaymentFulfillmentEngine.FulfillmentResult(
                        orderId, reservationId, "CONFIRMED", "SUCCEEDED", "CONFIRMED", false));

        RazorpayWebhookProcessor processor = new RazorpayWebhookProcessor(
                jdbc, noOpTxManager(), mapper, client, fulfillment, mock(EmailOutboxService.class), 5);

        var summary = processor.processPendingBatch();

        assertEquals(1, summary.claimed());
        assertEquals(1, summary.processed());
        assertEquals(0, summary.retried());
        assertEquals(0, summary.failed());
        verify(fulfillment).fulfill(userId, orderId);
        verify(jdbc).update(contains("SET processing_status = 'PROCESSED'"), eq(eventId));
    }

    @Test
    void webhookProcessorRetriesTransientErrorThenMarksFailedWhenExhausted() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        JsonMapper mapper = JsonMapper.builder().build();
        RazorpayReconciliationClient client = mock(RazorpayReconciliationClient.class);
        RazorpayVerifiedFulfillmentService fulfillment = mock(RazorpayVerifiedFulfillmentService.class);

        UUID eventId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();

        String json = """
                {
                  "event": "payment.captured",
                  "payload": {
                    "payment": {
                      "entity": {
                        "id": "pay_retry",
                        "order_id": "order_retry"
                      }
                    }
                  }
                }
                """;

        AtomicInteger dbAttemptCount = new AtomicInteger(0);

        when(jdbc.query(contains("FROM payment_webhook_events"), any(RowMapper.class), eq("RAZORPAY"), eq(50)))
                .thenAnswer(inv -> {
                    RowMapper<?> rm = inv.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getObject("id", UUID.class)).thenReturn(eventId);
                    when(rs.getString("provider_event_id")).thenReturn("evt_retry");
                    when(rs.getString("event_type")).thenReturn("payment.captured");
                    when(rs.getString("payload_json")).thenReturn(json);
                    when(rs.getString("provider_order_id")).thenReturn("order_retry");
                    when(rs.getString("provider_payment_id")).thenReturn("pay_retry");
                    when(rs.getInt("attempt_count")).thenReturn(dbAttemptCount.getAndIncrement());
                    return List.of(rm.mapRow(rs, 0));
                });

        when(jdbc.query(contains("FROM payment_orders"), any(RowMapper.class), eq("RAZORPAY"), eq("order_retry")))
                .thenAnswer(inv -> {
                    RowMapper<?> rm = inv.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getObject("id", UUID.class)).thenReturn(orderId);
                    when(rs.getObject("user_id", UUID.class)).thenReturn(userId);
                    return List.of(rm.mapRow(rs, 0));
                });

        when(fulfillment.fulfill(userId, orderId))
                .thenThrow(new IllegalStateException("Razorpay lookup failed: HTTP 503"));

        RazorpayWebhookProcessor processor = new RazorpayWebhookProcessor(
                jdbc, noOpTxManager(), mapper, client, fulfillment, mock(EmailOutboxService.class), 2);

        var first = processor.processPendingBatch();
        assertEquals(0, first.processed());
        assertEquals(1, first.retried());
        assertEquals(0, first.failed());
        verify(jdbc).update(contains("SET processing_status = 'RECEIVED'"), eq(5), anyString(), eq(eventId));

        var second = processor.processPendingBatch();
        assertEquals(0, second.processed());
        assertEquals(0, second.retried());
        assertEquals(1, second.failed());
        verify(jdbc).update(contains("SET processing_status = 'FAILED'"), anyString(), eq(eventId));
    }

    @Test
    void webhookProcessorUpdatesCompensationCaseOnRefundEvents() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        JsonMapper mapper = JsonMapper.builder().build();
        RazorpayReconciliationClient client = mock(RazorpayReconciliationClient.class);
        RazorpayVerifiedFulfillmentService fulfillment = mock(RazorpayVerifiedFulfillmentService.class);

        UUID eventId = UUID.randomUUID();
        String json = """
                {
                  "event": "refund.processed",
                  "payload": {
                    "refund": {
                      "entity": {
                        "id": "rfnd_1",
                        "payment_id": "pay_late_99"
                      }
                    }
                  }
                }
                """;

        when(jdbc.query(contains("FROM payment_webhook_events"), any(RowMapper.class), eq("RAZORPAY"), eq(50)))
                .thenAnswer(inv -> {
                    RowMapper<?> rm = inv.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getObject("id", UUID.class)).thenReturn(eventId);
                    when(rs.getString("provider_event_id")).thenReturn("evt_ref_1");
                    when(rs.getString("event_type")).thenReturn("refund.processed");
                    when(rs.getString("payload_json")).thenReturn(json);
                    when(rs.getString("provider_order_id")).thenReturn(null);
                    when(rs.getString("provider_payment_id")).thenReturn("pay_late_99");
                    when(rs.getInt("attempt_count")).thenReturn(0);
                    return List.of(rm.mapRow(rs, 0));
                });

        RazorpayWebhookProcessor processor = new RazorpayWebhookProcessor(
                jdbc, noOpTxManager(), mapper, client, fulfillment, mock(EmailOutboxService.class), 5);

        var summary = processor.processPendingBatch();

        assertEquals(1, summary.processed());
        verify(jdbc).update(
                contains("SET status = 'RESOLVED'"),
                eq("RAZORPAY"),
                eq("pay_late_99"));
    }

    @Test
    void webhookProcessorMarksRefundedConflictNonRetryable() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        JsonMapper mapper = JsonMapper.builder().build();
        RazorpayReconciliationClient client = mock(RazorpayReconciliationClient.class);
        RazorpayVerifiedFulfillmentService fulfillment = mock(RazorpayVerifiedFulfillmentService.class);

        UUID eventId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();

        String json = """
                {
                  "event": "payment.captured",
                  "payload": {
                    "payment": {
                      "entity": {
                        "id": "pay_ref",
                        "order_id": "order_ref"
                      }
                    }
                  }
                }
                """;

        when(jdbc.query(contains("FROM payment_webhook_events"), any(RowMapper.class), eq("RAZORPAY"), eq(50)))
                .thenAnswer(inv -> {
                    RowMapper<?> rm = inv.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getObject("id", UUID.class)).thenReturn(eventId);
                    when(rs.getString("provider_event_id")).thenReturn("evt_non_retry");
                    when(rs.getString("event_type")).thenReturn("payment.captured");
                    when(rs.getString("payload_json")).thenReturn(json);
                    when(rs.getString("provider_order_id")).thenReturn("order_ref");
                    when(rs.getString("provider_payment_id")).thenReturn("pay_ref");
                    when(rs.getInt("attempt_count")).thenReturn(0);
                    return List.of(rm.mapRow(rs, 0));
                });

        when(jdbc.query(contains("FROM payment_orders"), any(RowMapper.class), eq("RAZORPAY"), eq("order_ref")))
                .thenAnswer(inv -> {
                    RowMapper<?> rm = inv.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getObject("id", UUID.class)).thenReturn(orderId);
                    when(rs.getObject("user_id", UUID.class)).thenReturn(userId);
                    return List.of(rm.mapRow(rs, 0));
                });

        when(fulfillment.fulfill(userId, orderId))
                .thenThrow(new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Refunded payments require investigation"));

        RazorpayWebhookProcessor processor = new RazorpayWebhookProcessor(
                jdbc, noOpTxManager(), mapper, client, fulfillment, mock(EmailOutboxService.class), 5);

        var summary = processor.processPendingBatch();

        assertEquals(0, summary.retried());
        assertEquals(1, summary.failed());
        verify(jdbc).update(contains("SET processing_status = 'FAILED'"), anyString(), eq(eventId));
    }

    @Test
    void scheduledReconciliationAttachesMissingProviderOrderAndFulfillsCapturedOrder() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        RazorpayReconciliationClient client = mock(RazorpayReconciliationClient.class);
        RazorpayReconciliationService reconciliationService = mock(RazorpayReconciliationService.class);
        RazorpayVerifiedFulfillmentService fulfillment = mock(RazorpayVerifiedFulfillmentService.class);

        UUID orderId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID reservationId = UUID.randomUUID();

        when(jdbc.query(contains("FROM payment_orders p"), any(RowMapper.class), eq("RAZORPAY"), eq(15), eq(50)))
                .thenAnswer(inv -> {
                    RowMapper<?> rm = inv.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getObject("id", UUID.class)).thenReturn(orderId);
                    when(rs.getObject("user_id", UUID.class)).thenReturn(userId);
                    when(rs.getObject("reservation_id", UUID.class)).thenReturn(reservationId);
                    when(rs.getString("provider_order_id")).thenReturn(null);
                    when(rs.getLong("amount_paise")).thenReturn(49900L);
                    when(rs.getString("currency")).thenReturn("INR");
                    when(rs.getString("status")).thenReturn("PENDING");
                    when(rs.getInt("reconciliation_attempts")).thenReturn(0);
                    when(rs.getString("reservation_status")).thenReturn("HELD");
                    when(rs.getTimestamp("reservation_expires_at"))
                            .thenReturn(Timestamp.from(Instant.now().plusSeconds(180)));
                    return List.of(rm.mapRow(rs, 0));
                });

        when(client.fetchOrdersByReceipt(orderId.toString())).thenReturn(List.of(
                new ProviderOrder("order_recovered", orderId.toString(), 49900L, "INR", "paid")));

        when(reconciliationService.reconcile(userId, orderId)).thenReturn(
                new ReconciliationReport(
                        orderId, reservationId, "order_recovered", "paid",
                        "PENDING", "HELD", 49900L, 1,
                        Decision.CAPTURED_AWAITING_FULFILLMENT, "Captured"));

        when(fulfillment.fulfill(userId, orderId)).thenReturn(
                new PaymentFulfillmentEngine.FulfillmentResult(
                        orderId, reservationId, "CONFIRMED", "SUCCEEDED", "CONFIRMED", false));

        RazorpayScheduledReconciliationService scheduled = new RazorpayScheduledReconciliationService(
                jdbc, noOpTxManager(), client, reconciliationService, fulfillment, 15, 15);

        var result = scheduled.reconcilePendingOrders();

        assertEquals(1, result.inspected());
        assertEquals(1, result.attachedProviderOrders());
        assertEquals(1, result.fulfilled());
        assertEquals(0, result.compensationCreated());
        assertEquals(0, result.errors());

        verify(jdbc).update(
                contains("SET provider_order_id = ?"),
                eq("order_recovered"),
                eq(orderId),
                eq("RAZORPAY"));
        verify(fulfillment).fulfill(userId, orderId);
    }

    @Test
    void scheduledReconciliationClosesUnpaidOrderPastGraceWindow() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        RazorpayReconciliationClient client = mock(RazorpayReconciliationClient.class);
        RazorpayReconciliationService reconciliationService = mock(RazorpayReconciliationService.class);
        RazorpayVerifiedFulfillmentService fulfillment = mock(RazorpayVerifiedFulfillmentService.class);

        UUID orderId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID reservationId = UUID.randomUUID();

        when(jdbc.query(contains("FROM payment_orders p"), any(RowMapper.class), eq("RAZORPAY"), eq(15), eq(50)))
                .thenAnswer(inv -> {
                    RowMapper<?> rm = inv.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getObject("id", UUID.class)).thenReturn(orderId);
                    when(rs.getObject("user_id", UUID.class)).thenReturn(userId);
                    when(rs.getObject("reservation_id", UUID.class)).thenReturn(reservationId);
                    when(rs.getString("provider_order_id")).thenReturn("order_stale");
                    when(rs.getLong("amount_paise")).thenReturn(49900L);
                    when(rs.getString("currency")).thenReturn("INR");
                    when(rs.getString("status")).thenReturn("PENDING");
                    when(rs.getInt("reconciliation_attempts")).thenReturn(0);
                    when(rs.getString("reservation_status")).thenReturn("EXPIRED");
                    when(rs.getTimestamp("reservation_expires_at"))
                            .thenReturn(Timestamp.from(Instant.now().minusSeconds(1200)));
                    return List.of(rm.mapRow(rs, 0));
                });

        when(reconciliationService.reconcile(userId, orderId)).thenReturn(
                new ReconciliationReport(
                        orderId, reservationId, "order_stale", "created",
                        "PENDING", "EXPIRED", 49900L, 0,
                        Decision.UNPAID, "Unpaid"));

        when(jdbc.queryForObject(contains("FROM payment_attempts"), eq(Integer.class), eq(orderId), eq("RAZORPAY")))
                .thenReturn(0);
        when(jdbc.update(contains("UPDATE payment_orders"), eq("EXPIRED"), eq(orderId)))
                .thenReturn(1);

        RazorpayScheduledReconciliationService scheduled = new RazorpayScheduledReconciliationService(
                jdbc, noOpTxManager(), client, reconciliationService, fulfillment, 15, 15);

        var result = scheduled.reconcilePendingOrders();

        assertEquals(1, result.closedAsExpiredOrFailed());
        verify(fulfillment, never()).fulfill(any(), any());
        verify(jdbc).update(contains("UPDATE payment_orders"), eq("EXPIRED"), eq(orderId));
    }

    @Test
    void paymentRecoveryJobCoordinatesWebhookAndScheduledReconciliation() {
        RazorpayWebhookProcessor webhookProcessor = mock(RazorpayWebhookProcessor.class);
        RazorpayScheduledReconciliationService reconciliationService =
                mock(RazorpayScheduledReconciliationService.class);

        when(webhookProcessor.processPendingBatch())
                .thenReturn(new RazorpayWebhookProcessor.ProcessingSummary(2, 2, 0, 0));
        when(reconciliationService.reconcilePendingOrders())
                .thenReturn(new RazorpayScheduledReconciliationService.ReconciliationBatchResult(1, 0, 1, 0, 0, 0));

        PaymentRecoveryJob job = new PaymentRecoveryJob(webhookProcessor, reconciliationService, false);
        job.scheduledTick();
        verifyNoInteractions(webhookProcessor, reconciliationService);

        var run = job.runRecovery();
        assertEquals(2, run.webhooks().processed());
        assertEquals(1, run.reconciliation().fulfilled());
    }
}
