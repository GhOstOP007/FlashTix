package com.flashtix.controller;

import com.flashtix.dto.TicketValidationResponse;
import com.flashtix.dto.ValidateTicketRequest;
import com.flashtix.service.TicketCheckinService;

import jakarta.validation.Valid;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/admin/tickets")
public class AdminTicketController {

    private final TicketCheckinService checkinService;

    public AdminTicketController(TicketCheckinService checkinService) {
        this.checkinService = checkinService;
    }

    @PostMapping("/validate")
    public TicketValidationResponse validate(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody ValidateTicketRequest request) {

        UUID staffUserId = UUID.fromString(jwt.getSubject());
        return checkinService.validateAndCheckIn(staffUserId, request);
    }
}
