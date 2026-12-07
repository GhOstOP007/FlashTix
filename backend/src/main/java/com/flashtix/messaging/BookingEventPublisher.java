package com.flashtix.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Publishes domain events to Apache Kafka only after PostgreSQL commits,
 * preventing phantom events on rolled-back seat holds or failed payments.
 */
@Service
public class BookingEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(BookingEventPublisher.class);

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final JsonMapper jsonMapper;
    private final boolean enabled;
    private final String reservationsTopic;
    private final String paymentsTopic;
    private final String ticketsTopic;

    private final AtomicLong publishedCount = new AtomicLong();
    private final AtomicLong failedCount = new AtomicLong();
    private final AtomicReference<String> lastPublishedType = new AtomicReference<>("NONE");

    public BookingEventPublisher(
            ObjectProvider<KafkaTemplate<String, String>> kafkaTemplateProvider,
            JsonMapper jsonMapper,
            @Value("${flashtix.kafka.enabled:false}") boolean enabled,
            @Value("${flashtix.kafka.topics.reservations:flashtix.reservations}") String reservationsTopic,
            @Value("${flashtix.kafka.topics.payments:flashtix.payments}") String paymentsTopic,
            @Value("${flashtix.kafka.topics.tickets:flashtix.tickets}") String ticketsTopic) {

        this.kafkaTemplate = kafkaTemplateProvider.getIfAvailable();
        this.jsonMapper = jsonMapper;
        this.enabled = enabled && this.kafkaTemplate != null;
        this.reservationsTopic = reservationsTopic;
        this.paymentsTopic = paymentsTopic;
        this.ticketsTopic = ticketsTopic;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void publishReservationHeld(
            UUID userId,
            UUID reservationId,
            Long showId,
            int seatCount) {

        publishAfterCommit(
                reservationsTopic,
                reservationId.toString(),
                BookingDomainEvent.of(
                        "RESERVATION_HELD",
                        reservationId,
                        userId,
                        showId,
                        null,
                        null,
                        Map.of("seatCount", seatCount)));
    }

    public void publishReservationCancelled(
            UUID userId,
            UUID reservationId,
            Long showId) {

        publishAfterCommit(
                reservationsTopic,
                reservationId.toString(),
                BookingDomainEvent.of(
                        "RESERVATION_CANCELLED",
                        reservationId,
                        userId,
                        showId,
                        null,
                        null,
                        Map.of()));
    }

    public void publishReservationExpired(
            UUID userId,
            UUID reservationId,
            Long showId) {

        publishAfterCommit(
                reservationsTopic,
                reservationId.toString(),
                BookingDomainEvent.of(
                        "RESERVATION_EXPIRED",
                        reservationId,
                        userId,
                        showId,
                        null,
                        null,
                        Map.of()));
    }

    public void publishPaymentConfirmed(
            UUID userId,
            UUID reservationId,
            Long showId,
            UUID paymentOrderId,
            long amountPaise) {

        publishAfterCommit(
                paymentsTopic,
                reservationId.toString(),
                BookingDomainEvent.of(
                        "PAYMENT_CONFIRMED",
                        reservationId,
                        userId,
                        showId,
                        paymentOrderId,
                        null,
                        Map.of("amountPaise", amountPaise)));
    }

    public void publishTicketCheckedIn(
            UUID staffUserId,
            UUID ticketId,
            Long showId,
            String ticketCode,
            String seatLabel) {

        publishAfterCommit(
                ticketsTopic,
                ticketId.toString(),
                BookingDomainEvent.of(
                        "TICKET_CHECKED_IN",
                        null,
                        staffUserId,
                        showId,
                        null,
                        ticketId,
                        Map.of(
                                "ticketCode", ticketCode == null ? "" : ticketCode,
                                "seatLabel", seatLabel == null ? "" : seatLabel)));
    }

    public long getPublishedCount() {
        return publishedCount.get();
    }

    public long getFailedCount() {
        return failedCount.get();
    }

    public String getLastPublishedType() {
        return lastPublishedType.get();
    }

    private void publishAfterCommit(String topic, String key, BookingDomainEvent event) {
        if (!enabled) {
            return;
        }

        Runnable sendTask = () -> sendNow(topic, key, event);
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            sendTask.run();
                        }
                    });
        } else {
            sendTask.run();
        }
    }

    private void sendNow(String topic, String key, BookingDomainEvent event) {
        try {
            String payload = jsonMapper.writeValueAsString(event);
            kafkaTemplate.send(topic, key, payload)
                    .whenComplete((result, ex) -> {
                        if (ex != null) {
                            failedCount.incrementAndGet();
                            log.warn("Kafka publish failed for topic={} key={} type={}: {}",
                                    topic, key, event.eventType(), ex.getMessage());
                        } else {
                            publishedCount.incrementAndGet();
                            lastPublishedType.set(event.eventType());
                        }
                    });
        } catch (Exception ex) {
            failedCount.incrementAndGet();
            log.warn("Failed to serialize/send Kafka event type={}: {}",
                    event.eventType(), ex.getMessage());
        }
    }
}
