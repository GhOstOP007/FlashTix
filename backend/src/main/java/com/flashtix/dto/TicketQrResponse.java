package com.flashtix.dto;

import java.util.UUID;

public record TicketQrResponse(
        UUID ticketId,
        String ticketCode,
        String status,
        String qrPayload,
        String qrSvg) {
}
