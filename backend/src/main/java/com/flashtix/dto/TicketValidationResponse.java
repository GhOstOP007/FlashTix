package com.flashtix.dto;

import java.time.Instant;
import java.util.UUID;

public record TicketValidationResponse(
        String outcome,
        String message,
        UUID ticketId,
        String ticketCode,
        Long showId,
        String eventTitle,
        String venueName,
        String seatLabel,
        String seatType,
        Instant checkedInAt,
        UUID checkedInBy) {
}
