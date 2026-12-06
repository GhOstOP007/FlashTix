package com.flashtix.controller;

import com.flashtix.dto.TicketQrResponse;
import com.flashtix.dto.TicketResponse;
import com.flashtix.service.TicketService;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/tickets")
public class TicketController {

    private final TicketService ticketService;

    public TicketController(TicketService ticketService) {
        this.ticketService = ticketService;
    }

    @GetMapping
    public List<TicketResponse> listMyTickets(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) UUID reservationId) {

        UUID userId = UUID.fromString(jwt.getSubject());
        return ticketService.listMyTickets(userId, reservationId);
    }

    @GetMapping("/{id}")
    public TicketResponse getTicket(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID id) {

        UUID userId = UUID.fromString(jwt.getSubject());
        return ticketService.getMyTicket(userId, id);
    }

    @GetMapping("/{id}/qr")
    public TicketQrResponse getTicketQr(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID id) {

        UUID userId = UUID.fromString(jwt.getSubject());
        return ticketService.getMyTicketQr(userId, id);
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<byte[]> downloadTicket(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID id) {

        UUID userId = UUID.fromString(jwt.getSubject());
        TicketService.DownloadableTicket file = ticketService.buildDownloadableTicket(userId, id);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("text", "html", StandardCharsets.UTF_8));
        headers.setContentDisposition(
                ContentDisposition.attachment().filename(file.filename()).build());

        return ResponseEntity.ok()
                .headers(headers)
                .body(file.htmlContent().getBytes(StandardCharsets.UTF_8));
    }
}
