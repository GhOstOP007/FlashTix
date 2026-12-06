package com.flashtix.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record TicketResponse(
        UUID ticketId,
        UUID reservationId,
        String ticketCode,
        String status,
        Instant issuedAt,
        Instant checkedInAt,
        Long showId,
        Instant showStartTime,
        Long eventId,
        String eventTitle,
        String eventCategory,
        String venueName,
        String city,
        Long showSeatId,
        String rowLabel,
        int seatNumber,
        String seatType,
        BigDecimal price) {
}
