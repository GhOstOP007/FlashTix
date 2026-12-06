package com.flashtix.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@Profile("dev")
@ConditionalOnProperty(name = "flashtix.razorpay.orders-enabled", havingValue = "true")
public class PaymentRecoveryJob {

    private final RazorpayWebhookProcessor webhookProcessor;
    private final RazorpayScheduledReconciliationService scheduledReconciliationService;
    private final boolean scheduledEnabled;

    public record RecoveryRunResult(
            RazorpayWebhookProcessor.ProcessingSummary webhooks,
            RazorpayScheduledReconciliationService.ReconciliationBatchResult reconciliation) {
    }

    public PaymentRecoveryJob(
            RazorpayWebhookProcessor webhookProcessor,
            RazorpayScheduledReconciliationService scheduledReconciliationService,
            @Value("${flashtix.razorpay.recovery-job-enabled:true}") boolean scheduledEnabled) {

        this.webhookProcessor = webhookProcessor;
        this.scheduledReconciliationService = scheduledReconciliationService;
        this.scheduledEnabled = scheduledEnabled;
    }

    @Scheduled(fixedDelayString = "${flashtix.razorpay.recovery-delay-ms:30000}")
    public void scheduledTick() {
        if (!scheduledEnabled) {
            return;
        }
        runRecovery();
    }

    public RecoveryRunResult runRecovery() {
        var webhooks = webhookProcessor.processPendingBatch();
        var reconciliation = scheduledReconciliationService.reconcilePendingOrders();
        return new RecoveryRunResult(webhooks, reconciliation);
    }
}
