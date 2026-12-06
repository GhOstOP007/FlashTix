package com.flashtix.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class EmailOutboxJob {

    private final EmailOutboxService outboxService;
    private final boolean scheduledEnabled;

    public EmailOutboxJob(
            EmailOutboxService outboxService,
            @Value("${flashtix.mail.outbox-job-enabled:true}") boolean scheduledEnabled) {

        this.outboxService = outboxService;
        this.scheduledEnabled = scheduledEnabled;
    }

    @Scheduled(fixedDelayString = "${flashtix.mail.outbox-delay-ms:15000}")
    public void scheduledTick() {
        if (!scheduledEnabled) {
            return;
        }
        outboxService.processPendingBatch();
    }

    public EmailOutboxService.OutboxProcessingResult runNow() {
        return outboxService.processPendingBatch();
    }
}
