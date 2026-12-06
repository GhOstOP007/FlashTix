package com.flashtix.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;

import java.math.BigDecimal;
import java.time.Instant;

public record AdminUpdateShowRequest(
        Instant startTime,
        String status,
        @DecimalMin("0.00") @Digits(integer = 8, fraction = 2) BigDecimal ticketPrice) {
}
