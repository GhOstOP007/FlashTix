package com.flashtix.dto;

import jakarta.validation.constraints.NotNull;

public record ValidateTicketRequest(
        @NotNull Long showId,
        String qrPayload,
        String ticketCode) {
}
