package com.flashtix;

import com.flashtix.dto.*;
import com.flashtix.service.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "flashtix.jwt.secret-base64=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
                "flashtix.admin.bootstrap-email=master-test@flashtix.local",
                "flashtix.admin.bootstrap-password=MasterTestPass123!"
        })
@Testcontainers
class AdminDashboardIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    @LocalServerPort
    private int port;

    @Value("${flashtix.jwt.issuer}")
    private String issuer;

    @Autowired
    private JwtEncoder jwtEncoder;

    @Autowired
    private AdminDashboardService adminService;

    @Autowired
    private AdminUserService adminUserService;

    @Autowired
    private AuthService authService;

    @Autowired
    private EventService eventService;

    @Autowired
    private AuthenticatedReservationService reservationService;

    @Autowired
    private PaymentFulfillmentEngine fulfillmentEngine;

    @Autowired
    private TicketCheckinService checkinService;

    @Autowired
    private TicketService ticketService;

    @Autowired
    private JdbcTemplate jdbc;

    private UUID createUser(String role, boolean enabled) {
        UUID userId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id, full_name, email, password_hash, role, enabled)
                VALUES (?, ?, ?, 'hash', ?, ?)
                """,
                userId,
                role + " User",
                role.toLowerCase() + "-" + userId + "@flashtix.test",
                role,
                enabled);
        return userId;
    }

    private String mintJwt(UUID userId, String role) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .subject(userId.toString())
                .issuedAt(now)
                .expiresAt(now.plus(10, ChronoUnit.MINUTES))
                .claim("email", role.toLowerCase() + "@flashtix.test")
                .claim("role", role)
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    private HttpResponse<String> getAdminEndpoint(String token, String path) throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + path))
                .GET();
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void roleBasedAuthorizationProtectsAdminEndpoints() throws Exception {
        UUID customerId = createUser("USER", true);
        UUID staffId = createUser("STAFF", true);
        UUID adminId = createUser("ADMIN", true);
        UUID disabledAdminId = createUser("ADMIN", false);

        assertEquals(401, getAdminEndpoint(null, "/api/admin/reports/revenue").statusCode());
        assertEquals(403, getAdminEndpoint(mintJwt(customerId, "USER"), "/api/admin/reports/revenue").statusCode());
        assertEquals(403, getAdminEndpoint(mintJwt(staffId, "STAFF"), "/api/admin/events").statusCode());
        assertEquals(403, getAdminEndpoint(mintJwt(disabledAdminId, "ADMIN"), "/api/admin/events").statusCode());
        assertEquals(200, getAdminEndpoint(mintJwt(adminId, "ADMIN"), "/api/admin/reports/revenue").statusCode());
    }

    @Test
    void eventCrudHandlesPosterValidationUpdateAndSoftDeactivation() {
        UUID adminId = createUser("ADMIN", true);
        Instant start = Instant.now().plus(5, ChronoUnit.DAYS);

        // Unsafe poster URL must fail validation.
        ResponseStatusException badPoster = assertThrows(
                ResponseStatusException.class,
                () -> adminService.createEvent(adminId, new AdminEventRequest(
                        "Bad Poster Event", "Desc", "CONCERT", start,
                        "Arena", "Mumbai", "javascript:alert(1)", true)));
        assertEquals(HttpStatus.BAD_REQUEST, badPoster.getStatusCode());

        // Create event with valid poster.
        EventResponse created = adminService.createEvent(adminId, new AdminEventRequest(
                "Admin Concert", "Initial desc", "CONCERT", start,
                "Arena One", "Mumbai", "https://cdn.example.com/poster.png", true));

        assertTrue(created.active());
        assertEquals("https://cdn.example.com/poster.png", created.posterUrl());
        assertTrue(eventService.getUpcomingEvents().stream().anyMatch(e -> e.id().equals(created.id())));

        // Update event details.
        EventResponse updated = adminService.updateEvent(adminId, created.id(), new AdminEventRequest(
                "Admin Concert Updated", "Updated desc", "THEATRE", start,
                "Arena Two", "Pune", "/posters/updated.png", true));
        assertEquals("Admin Concert Updated", updated.title());
        assertEquals("THEATRE", updated.category());

        // Event without shows is hard-deleted.
        var deleted = adminService.deleteOrDeactivateEvent(adminId, created.id());
        assertTrue(deleted.deleted());
        assertFalse(deleted.deactivated());

        // Event with shows is soft-deactivated and hidden from public catalog.
        EventResponse withShow = adminService.createEvent(adminId, new AdminEventRequest(
                "Event With Show", "Desc", "MOVIE", start,
                "Cinema One", "Delhi", null, true));
        VenueResponse venue = adminService.createVenue(adminId, new CreateVenueRequest(
                "Cinema One", "Delhi", "CP", 1, 2));
        adminService.createShow(adminId, new CreateShowRequest(
                withShow.id(), venue.id(), start, new BigDecimal("350.00")));

        var softDeleted = adminService.deleteOrDeactivateEvent(adminId, withShow.id());
        assertFalse(softDeleted.deleted());
        assertTrue(softDeleted.deactivated());
        assertFalse(softDeleted.event().active());
        assertFalse(eventService.getUpcomingEvents().stream().anyMatch(e -> e.id().equals(withShow.id())));
    }

    @Test
    void showSchedulingConflictsAndPricingConsistencyAreEnforced() {
        UUID adminId = createUser("ADMIN", true);
        UUID customerId = createUser("USER", true);

        Instant showStart = Instant.now().plus(4, ChronoUnit.DAYS);
        EventResponse event = adminService.createEvent(adminId, new AdminEventRequest(
                "Pricing Event", "Desc", "SPORTS", showStart,
                "Stadium", "Bengaluru", null, true));
        VenueResponse venue = adminService.createVenue(adminId, new CreateVenueRequest(
                "Stadium Gate", "Bengaluru", "MG Road", 1, 2));

        ShowResponse show = adminService.createShow(adminId, new CreateShowRequest(
                event.id(), venue.id(), showStart, new BigDecimal("500.00")));

        // Conflicting show at same venue within 60 minutes must be rejected.
        ResponseStatusException conflict = assertThrows(
                ResponseStatusException.class,
                () -> adminService.createShow(adminId, new CreateShowRequest(
                        event.id(), venue.id(), showStart.plus(30, ChronoUnit.MINUTES),
                        new BigDecimal("600.00"))));
        assertEquals(HttpStatus.CONFLICT, conflict.getStatusCode());

        // Customer books 1 of the 2 seats at original INR 500.00 price.
        List<Long> seatIds = jdbc.queryForList(
                "SELECT id FROM show_seats WHERE show_id = ? ORDER BY id", Long.class, show.id());
        ReservationResponse reservation = reservationService.createReservation(
                customerId,
                new AuthenticatedReservationRequest(UUID.randomUUID(), show.id(), List.of(seatIds.get(0))));

        UUID orderId = UUID.randomUUID();
        String providerOrderId = "order_" + orderId.toString().replace("-", "");
        jdbc.update("""
                INSERT INTO payment_orders (
                    id, reservation_id, user_id, provider,
                    provider_order_id, amount_paise, currency, status
                )
                VALUES (?, ?, ?, 'RAZORPAY', ?, 50000, 'INR', 'CREATED')
                """,
                orderId, reservation.reservationId(), customerId, providerOrderId);
        fulfillmentEngine.applyVerifiedCapture(
                customerId,
                orderId,
                new PaymentFulfillmentEngine.VerifiedCapture(
                        providerOrderId, "pay_price_1", orderId.toString(), 50000L, "INR"));

        // Repricing show to INR 750.00 updates ONLY the remaining AVAILABLE seat.
        adminService.updateShow(adminId, show.id(),
                new AdminUpdateShowRequest(null, null, new BigDecimal("750.00")));

        BigDecimal bookedSeatPrice = jdbc.queryForObject(
                "SELECT price FROM show_seats WHERE id = ?", BigDecimal.class, seatIds.get(0));
        BigDecimal availableSeatPrice = jdbc.queryForObject(
                "SELECT price FROM show_seats WHERE id = ?", BigDecimal.class, seatIds.get(1));

        assertEquals(0, new BigDecimal("500.00").compareTo(bookedSeatPrice));
        assertEquals(0, new BigDecimal("750.00").compareTo(availableSeatPrice));
    }

    @Test
    void revenueDashboardAndBookingSearchReflectRealData() {
        UUID adminId = createUser("ADMIN", true);
        UUID customerId = createUser("USER", true);

        Instant start = Instant.now().plus(6, ChronoUnit.DAYS);
        EventResponse event = adminService.createEvent(adminId, new AdminEventRequest(
                "Revenue Summit", "Desc", "COMEDY", start,
                "Audit Hall", "Chennai", null, true));
        VenueResponse venue = adminService.createVenue(adminId, new CreateVenueRequest(
                "Audit Hall", "Chennai", "OMR", 1, 3));
        ShowResponse show = adminService.createShow(adminId, new CreateShowRequest(
                event.id(), venue.id(), start, new BigDecimal("400.00")));

        List<Long> seatIds = jdbc.queryForList(
                "SELECT id FROM show_seats WHERE show_id = ? ORDER BY id", Long.class, show.id());

        // Booking 1: Confirmed + Checked in (2 seats = INR 800.00)
        ReservationResponse confirmedRes = reservationService.createReservation(
                customerId,
                new AuthenticatedReservationRequest(
                        UUID.randomUUID(), show.id(), List.of(seatIds.get(0), seatIds.get(1))));
        UUID okOrderId = UUID.randomUUID();
        String okProviderId = "order_" + okOrderId.toString().replace("-", "");
        jdbc.update("""
                INSERT INTO payment_orders (
                    id, reservation_id, user_id, provider,
                    provider_order_id, amount_paise, currency, status
                )
                VALUES (?, ?, ?, 'RAZORPAY', ?, 80000, 'INR', 'CREATED')
                """, okOrderId, confirmedRes.reservationId(), customerId, okProviderId);
        fulfillmentEngine.applyVerifiedCapture(
                customerId,
                okOrderId,
                new PaymentFulfillmentEngine.VerifiedCapture(
                        okProviderId, "pay_rev_1", okOrderId.toString(), 80000L, "INR"));

        List<TicketResponse> tickets = ticketService.listMyTickets(customerId, confirmedRes.reservationId());
        checkinService.validateAndCheckIn(
                adminId, new ValidateTicketRequest(show.id(), null, tickets.get(0).ticketCode()));

        // Booking 2: Held with pending payment (1 seat = INR 400.00)
        ReservationResponse heldRes = reservationService.createReservation(
                customerId,
                new AuthenticatedReservationRequest(
                        UUID.randomUUID(), show.id(), List.of(seatIds.get(2))));
        jdbc.update("""
                INSERT INTO payment_orders (
                    id, reservation_id, user_id, provider,
                    provider_order_id, amount_paise, currency, status
                )
                VALUES (?, ?, ?, 'RAZORPAY', ?, 40000, 'INR', 'PENDING')
                """, UUID.randomUUID(), heldRes.reservationId(), customerId,
                "order_pending_" + UUID.randomUUID().toString().replace("-", ""));

        // Booking search filtering
        var confirmedRows = adminService.listBookings(adminId, "CONFIRMED", event.id(), "Revenue Summit", 50);
        assertEquals(1, confirmedRows.size());
        assertEquals(2, confirmedRows.get(0).ticketCount());
        assertEquals("SUCCEEDED", confirmedRows.get(0).paymentStatus());

        // Revenue report assertions
        AdminDashboardService.RevenueReport report = adminService.getRevenueReport(adminId);
        assertTrue(report.confirmedBookings() >= 1);
        assertTrue(report.heldBookings() >= 1);
        assertTrue(report.totalConfirmedTickets() >= 2);
        assertTrue(report.checkedInTickets() >= 1);
        assertTrue(report.revenueCollectedInr().compareTo(new BigDecimal("800.00")) >= 0);
        assertTrue(report.pendingPaymentsAmountInr().compareTo(new BigDecimal("400.00")) >= 0);

        var perf = report.eventPerformance().stream()
                .filter(p -> p.eventId().equals(event.id()))
                .findFirst()
                .orElseThrow();
        assertEquals(1, perf.confirmedBookings());
        assertEquals(2, perf.confirmedTickets());
        assertEquals(0, new BigDecimal("800.00").compareTo(perf.revenueCollectedInr()));
        assertEquals(1, perf.pendingPaymentsCount());
    }

    @Test
    void masterAdminBootstrapAndUserRoleManagementWorkSafely() throws Exception {
        // 1. Bootstrapped master admin can log in with configured credentials and has ADMIN role.
        AuthResponse masterAuth = authService.login(
                new LoginRequest("master-test@flashtix.local", "MasterTestPass123!"));
        assertEquals("ADMIN", masterAuth.role());
        UUID masterId = masterAuth.userId();

        // 2. Non-admin cannot access /api/admin/users.
        UUID regularUser = createUser("USER", true);
        assertEquals(403, getAdminEndpoint(mintJwt(regularUser, "USER"), "/api/admin/users").statusCode());
        assertEquals(200, getAdminEndpoint(masterAuth.accessToken(), "/api/admin/users").statusCode());

        // 3. Master admin creates a STAFF user with a venue assignment.
        VenueResponse venue = adminService.createVenue(masterId, new CreateVenueRequest(
                "Staff Gate Venue", "Delhi", "Gate 1", 1, 2));

        var createdStaff = adminUserService.createUser(masterId, new AdminCreateUserRequest(
                "Gate Staff One", "staff-one-" + UUID.randomUUID() + "@flashtix.test",
                "StaffPass123!", "STAFF", true, venue.id(), null));

        assertEquals("STAFF", createdStaff.role());
        assertEquals(1, createdStaff.staffAssignments().size());
        assertEquals(venue.id(), createdStaff.staffAssignments().get(0).venueId());

        // 4. Master admin promotes STAFF -> ADMIN, then demotes -> USER (cleans up venue assignments).
        var promoted = adminUserService.updateUserRole(masterId, createdStaff.userId(),
                new AdminUpdateUserRoleRequest("ADMIN", true, null, null));
        assertEquals("ADMIN", promoted.role());

        var demoted = adminUserService.updateUserRole(masterId, createdStaff.userId(),
                new AdminUpdateUserRoleRequest("USER", true, null, null));
        assertEquals("USER", demoted.role());
        assertTrue(demoted.staffAssignments().isEmpty());

        // 5. Self-demotion and self-disabling are blocked with 409 Conflict.
        ResponseStatusException selfDemote = assertThrows(
                ResponseStatusException.class,
                () -> adminUserService.updateUserRole(masterId, masterId,
                        new AdminUpdateUserRoleRequest("USER", true, null, null)));
        assertEquals(HttpStatus.CONFLICT, selfDemote.getStatusCode());

        ResponseStatusException selfDisable = assertThrows(
                ResponseStatusException.class,
                () -> adminUserService.updateUserRole(masterId, masterId,
                        new AdminUpdateUserRoleRequest("ADMIN", false, null, null)));
        assertEquals(HttpStatus.CONFLICT, selfDisable.getStatusCode());

        // 6. Admin updates a user's password: old password fails, new password succeeds.
        adminUserService.updateUserPassword(masterId, createdStaff.userId(), "UpdatedStaffPass#99");

        ResponseStatusException oldPassErr = assertThrows(
                ResponseStatusException.class,
                () -> authService.login(new LoginRequest(createdStaff.email(), "StaffPass123!")));
        assertEquals(HttpStatus.UNAUTHORIZED, oldPassErr.getStatusCode());

        AuthResponse newPassAuth = authService.login(
                new LoginRequest(createdStaff.email(), "UpdatedStaffPass#99"));
        assertEquals(createdStaff.userId(), newPassAuth.userId());
    }
}
