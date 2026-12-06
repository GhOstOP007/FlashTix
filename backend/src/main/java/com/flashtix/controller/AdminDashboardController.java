package com.flashtix.controller;

import com.flashtix.dto.*;
import com.flashtix.service.AdminDashboardService;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/admin")
public class AdminDashboardController {

    private final AdminDashboardService service;

    public AdminDashboardController(AdminDashboardService service) {
        this.service = service;
    }

    // =========================================
    // EVENTS
    // =========================================

    @GetMapping("/events")
    public List<EventResponse> listEvents(@AuthenticationPrincipal Jwt jwt) {
        return service.listAllEvents(UUID.fromString(jwt.getSubject()));
    }

    @PostMapping("/events")
    public ResponseEntity<EventResponse> createEvent(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody AdminEventRequest request) {

        EventResponse created = service.createEvent(
                UUID.fromString(jwt.getSubject()),
                request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PutMapping("/events/{id}")
    public EventResponse updateEvent(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long id,
            @Valid @RequestBody AdminEventRequest request) {

        return service.updateEvent(
                UUID.fromString(jwt.getSubject()),
                id,
                request);
    }

    @PostMapping("/events/{id}/deactivate")
    public EventResponse deactivateEvent(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long id) {

        return service.deactivateEvent(UUID.fromString(jwt.getSubject()), id);
    }

    @DeleteMapping("/events/{id}")
    public AdminDashboardService.DeleteEventOutcome deleteEvent(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long id) {

        return service.deleteOrDeactivateEvent(UUID.fromString(jwt.getSubject()), id);
    }

    // =========================================
    // VENUES & SHOWS
    // =========================================

    @GetMapping("/venues")
    public List<VenueResponse> listVenues(@AuthenticationPrincipal Jwt jwt) {
        return service.listVenues(UUID.fromString(jwt.getSubject()));
    }

    @PostMapping("/venues")
    public ResponseEntity<VenueResponse> createVenue(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody CreateVenueRequest request) {

        VenueResponse created = service.createVenue(
                UUID.fromString(jwt.getSubject()),
                request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @GetMapping("/shows")
    public List<AdminDashboardService.AdminShowSummary> listShows(
            @AuthenticationPrincipal Jwt jwt) {

        return service.listShows(UUID.fromString(jwt.getSubject()));
    }

    @PostMapping("/shows")
    public ResponseEntity<ShowResponse> createShow(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody CreateShowRequest request) {

        ShowResponse created = service.createShow(
                UUID.fromString(jwt.getSubject()),
                request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PutMapping("/shows/{id}")
    public AdminDashboardService.AdminShowSummary updateShow(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long id,
            @Valid @RequestBody AdminUpdateShowRequest request) {

        return service.updateShow(
                UUID.fromString(jwt.getSubject()),
                id,
                request);
    }

    // =========================================
    // BOOKINGS & REVENUE REPORTING
    // =========================================

    @GetMapping("/bookings")
    public List<AdminDashboardService.AdminBookingRow> listBookings(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long eventId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Integer limit) {

        return service.listBookings(
                UUID.fromString(jwt.getSubject()),
                status,
                eventId,
                q,
                limit);
    }

    @GetMapping("/reports/revenue")
    public AdminDashboardService.RevenueReport revenueReport(
            @AuthenticationPrincipal Jwt jwt) {

        return service.getRevenueReport(UUID.fromString(jwt.getSubject()));
    }
}
