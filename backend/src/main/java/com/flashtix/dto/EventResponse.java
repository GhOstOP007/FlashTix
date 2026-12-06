package com.flashtix.dto;

import java.time.Instant;

public record EventResponse(
        Long id,
        String title,
        String description,
        String category,
        Instant startTime,
        String venueName,
        String city,
        String posterUrl,
        boolean active,
        Instant createdAt) {
}
