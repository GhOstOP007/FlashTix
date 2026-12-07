package com.flashtix.messaging;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public record BookingDomainEvent(
        UUID eventId,
        String eventType,
        Instant occurredAt,
        UUID reservationId,
        UUID userId,
        Long showId,
        UUID paymentOrderId,
        UUID ticketId,
        Map<String, Object> metadata) {

    public static BookingDomainEvent of(
            String eventType,
            UUID reservationId,
            UUID userId,
            Long showId,
            UUID paymentOrderId,
            UUID ticketId,
            Map<String, Object> metadata) {

        return new BookingDomainEvent(
                UUID.randomUUID(),
                eventType,
                Instant.now(),
                reservationId,
                userId,
                showId,
                paymentOrderId,
                ticketId,
                metadata == null ? Map.of() : metadata);
    }
}
