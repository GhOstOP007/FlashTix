package com.flashtix.messaging;

import com.flashtix.cache.FlashTixCacheService;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;

import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Asynchronous Kafka consumer processing committed FlashTix domain events
 * for downstream cache synchronization, audit logging, and telemetry.
 */
@Service
public class BookingEventConsumer {

    private static final Logger log = LoggerFactory.getLogger(BookingEventConsumer.class);

    private final JsonMapper jsonMapper;
    private final FlashTixCacheService cacheService;
    private final AtomicLong consumedCount = new AtomicLong();
    private final AtomicReference<String> lastConsumedType = new AtomicReference<>("NONE");
    private final List<BookingDomainEvent> recentEvents = new CopyOnWriteArrayList<>();

    public BookingEventConsumer(
            JsonMapper jsonMapper,
            FlashTixCacheService cacheService) {
        this.jsonMapper = jsonMapper;
        this.cacheService = cacheService;
    }

    @KafkaListener(
            topics = {
                    "${flashtix.kafka.topics.reservations:flashtix.reservations}",
                    "${flashtix.kafka.topics.payments:flashtix.payments}",
                    "${flashtix.kafka.topics.tickets:flashtix.tickets}"
            },
            groupId = "${flashtix.kafka.consumer.group-id:flashtix-events-group}",
            autoStartup = "${flashtix.kafka.enabled:false}")
    public void onDomainEvent(String payload) {
        try {
            BookingDomainEvent event = jsonMapper.readValue(payload, BookingDomainEvent.class);
            consumedCount.incrementAndGet();
            lastConsumedType.set(event.eventType());

            recentEvents.add(event);
            while (recentEvents.size() > 50) {
                recentEvents.remove(0);
            }

            if (event.showId() != null && (
                    "RESERVATION_CANCELLED".equals(event.eventType())
                    || "RESERVATION_EXPIRED".equals(event.eventType())
                    || "PAYMENT_CONFIRMED".equals(event.eventType()))) {
                cacheService.evictShowSeatsNow(event.showId());
            }

            log.info("Kafka consumed event type={} reservationId={} showId={} ticketId={}",
                    event.eventType(), event.reservationId(), event.showId(), event.ticketId());
        } catch (Exception ex) {
            log.warn("Failed to process Kafka message payload: {}", ex.getMessage());
        }
    }

    public long getConsumedCount() {
        return consumedCount.get();
    }

    public String getLastConsumedType() {
        return lastConsumedType.get();
    }

    public List<BookingDomainEvent> getRecentEvents() {
        return List.copyOf(recentEvents);
    }
}
