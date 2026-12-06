package com.flashtix;

import com.flashtix.dto.AuthenticatedReservationRequest;
import com.flashtix.dto.ReservationResponse;
import com.flashtix.dto.TicketQrResponse;
import com.flashtix.dto.TicketResponse;
import com.flashtix.dto.TicketValidationResponse;
import com.flashtix.dto.ValidateTicketRequest;
import com.flashtix.service.AuthenticatedReservationService;
import com.flashtix.service.PaymentFulfillmentEngine;
import com.flashtix.service.TicketCheckinService;
import com.flashtix.service.TicketService;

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
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "flashtix.jwt.secret-base64=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY="
        })
@Testcontainers
class TicketCheckinIntegrationTest {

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
    private AuthenticatedReservationService reservationService;

    @Autowired
    private PaymentFulfillmentEngine fulfillmentEngine;

    @Autowired
    private TicketService ticketService;

    @Autowired
    private TicketCheckinService checkinService;

    @Autowired
    private JdbcTemplate jdbc;

    private record ShowFixture(
            Long venueId,
            Long eventId,
            Long showId,
            List<Long> seatIds) {
    }

    private UUID createUser(String role, boolean enabled) {
        UUID userId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id, full_name, email, password_hash, role, enabled)
                VALUES (?, ?, ?, 'hash', ?, ?)
                """,
                userId,
                role + " Tester",
                role.toLowerCase() + "-" + userId + "@flashtix.test",
                role,
                enabled);
        return userId;
    }

    private void assignStaffToVenue(UUID staffId, Long venueId, Long eventId) {
        jdbc.update("""
                INSERT INTO staff_venue_assignments (id, user_id, venue_id, event_id)
                VALUES (?, ?, ?, ?)
                """,
                UUID.randomUUID(),
                staffId,
                venueId,
                eventId);
    }

    private ShowFixture createShow(String venueName, int seatCount) {
        Long venueId = jdbc.queryForObject("""
                INSERT INTO venues (name, city)
                VALUES (?, 'Bengaluru')
                RETURNING id
                """, Long.class, venueName);

        Long eventId = jdbc.queryForObject("""
                INSERT INTO events (title, description, category, start_time, venue_name, city)
                VALUES ('Checkin Fest', 'Live show', 'CONCERT', ?, ?, 'Bengaluru')
                RETURNING id
                """,
                Long.class,
                Timestamp.from(Instant.now().plus(2, ChronoUnit.DAYS)),
                venueName);

        Long showId = jdbc.queryForObject("""
                INSERT INTO event_shows (event_id, venue_id, start_time, status)
                VALUES (?, ?, ?, 'SCHEDULED')
                RETURNING id
                """,
                Long.class,
                eventId,
                venueId,
                Timestamp.from(Instant.now().plus(2, ChronoUnit.DAYS)));

        List<Long> seatIds = new ArrayList<>();
        for (int i = 1; i <= seatCount; i++) {
            Long seatId = jdbc.queryForObject("""
                    INSERT INTO seats (venue_id, row_label, seat_number, seat_type)
                    VALUES (?, 'C', ?, 'GOLD')
                    RETURNING id
                    """, Long.class, venueId, i);

            Long showSeatId = jdbc.queryForObject("""
                    INSERT INTO show_seats (show_id, venue_id, seat_id, price, status)
                    VALUES (?, ?, ?, ?, 'AVAILABLE')
                    RETURNING id
                    """, Long.class, showId, venueId, seatId, new BigDecimal("499.00"));

            seatIds.add(showSeatId);
        }

        return new ShowFixture(venueId, eventId, showId, seatIds);
    }

    private List<TicketResponse> issueTickets(UUID customerId, ShowFixture show, List<Long> seatIds) {
        ReservationResponse reservation = reservationService.createReservation(
                customerId,
                new AuthenticatedReservationRequest(UUID.randomUUID(), show.showId(), seatIds));

        UUID orderId = UUID.randomUUID();
        String providerOrderId = "order_" + orderId.toString().replace("-", "");
        jdbc.update("""
                INSERT INTO payment_orders (
                    id, reservation_id, user_id, provider,
                    provider_order_id, amount_paise, currency, status
                )
                VALUES (?, ?, ?, 'RAZORPAY', ?, ?, 'INR', 'CREATED')
                """,
                orderId,
                reservation.reservationId(),
                customerId,
                providerOrderId,
                reservation.totalPrice().movePointRight(2).longValueExact());

        fulfillmentEngine.applyVerifiedCapture(
                customerId,
                orderId,
                new PaymentFulfillmentEngine.VerifiedCapture(
                        providerOrderId,
                        "pay_" + UUID.randomUUID().toString().replace("-", ""),
                        orderId.toString(),
                        reservation.totalPrice().movePointRight(2).longValueExact(),
                        "INR"));

        return ticketService.listMyTickets(customerId, reservation.reservationId());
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

    private HttpResponse<String> postValidateHttp(String token, Long showId, String ticketCode) throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        String json = "{\"showId\":" + showId + ",\"ticketCode\":\"" + ticketCode + "\"}";
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/admin/tickets/validate"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void validQrAndManualTicketCheckInAndRejectDuplicateScan() {
        UUID customerId = createUser("USER", true);
        UUID staffId = createUser("STAFF", true);
        ShowFixture show = createShow("Checkin Hall 1", 2);
        assignStaffToVenue(staffId, show.venueId(), show.eventId());

        List<TicketResponse> tickets = issueTickets(customerId, show, show.seatIds());
        TicketResponse qrTicket = tickets.get(0);
        TicketResponse manualTicket = tickets.get(1);
        TicketQrResponse qr = ticketService.getMyTicketQr(customerId, qrTicket.ticketId());

        // 1. Valid QR scan transitions ISSUED -> USED.
        TicketValidationResponse first = checkinService.validateAndCheckIn(
                staffId,
                new ValidateTicketRequest(show.showId(), qr.qrPayload(), null));

        assertEquals("VALID", first.outcome());
        assertEquals(qrTicket.ticketId(), first.ticketId());
        assertNotNull(first.checkedInAt());
        assertEquals(staffId, first.checkedInBy());

        // 2. Second scan of same QR returns ALREADY_USED.
        TicketValidationResponse duplicate = checkinService.validateAndCheckIn(
                staffId,
                new ValidateTicketRequest(show.showId(), qr.qrPayload(), null));

        assertEquals("ALREADY_USED", duplicate.outcome());
        assertEquals(first.checkedInAt(), duplicate.checkedInAt());

        // 3. Manual ticket code fallback also works for issued ticket.
        TicketValidationResponse manual = checkinService.validateAndCheckIn(
                staffId,
                new ValidateTicketRequest(show.showId(), null, manualTicket.ticketCode().toLowerCase()));

        assertEquals("VALID", manual.outcome());
        assertEquals(manualTicket.ticketCode(), manual.ticketCode());
    }

    @Test
    void invalidCancelledAndWrongShowTicketsAreRejectedWithoutCheckIn() {
        UUID customerId = createUser("USER", true);
        UUID adminId = createUser("ADMIN", true);
        ShowFixture show1 = createShow("Hall Alpha", 2);
        ShowFixture show2 = createShow("Hall Beta", 1);

        List<TicketResponse> tickets = issueTickets(customerId, show1, show1.seatIds());
        TicketResponse validForShow1 = tickets.get(0);
        TicketResponse cancelledTicket = tickets.get(1);
        TicketQrResponse validQr = ticketService.getMyTicketQr(customerId, validForShow1.ticketId());

        // Invalid QR / unknown ticket code -> INVALID.
        assertEquals("INVALID", checkinService.validateAndCheckIn(
                adminId, new ValidateTicketRequest(show1.showId(), "FTX1.bad.payload.sig", null)).outcome());
        assertEquals("INVALID", checkinService.validateAndCheckIn(
                adminId, new ValidateTicketRequest(show1.showId(), validQr.qrPayload() + "tamper", null)).outcome());
        assertEquals("INVALID", checkinService.validateAndCheckIn(
                adminId, new ValidateTicketRequest(show1.showId(), null, "FTX-UNKNOWN999")).outcome());

        // Wrong showtime -> INVALID and ticket remains ISSUED.
        TicketValidationResponse wrongShow = checkinService.validateAndCheckIn(
                adminId, new ValidateTicketRequest(show2.showId(), validQr.qrPayload(), null));
        assertEquals("INVALID", wrongShow.outcome());
        assertEquals("ISSUED", ticketService.getMyTicket(customerId, validForShow1.ticketId()).status());

        // Cancelled ticket -> CANCELLED.
        jdbc.update("UPDATE tickets SET status = 'CANCELLED' WHERE id = ?", cancelledTicket.ticketId());
        TicketValidationResponse cancelledResp = checkinService.validateAndCheckIn(
                adminId, new ValidateTicketRequest(show1.showId(), null, cancelledTicket.ticketCode()));
        assertEquals("CANCELLED", cancelledResp.outcome());
    }

    @Test
    void concurrentScansAllowExactlyOneEntry() throws Exception {
        UUID customerId = createUser("USER", true);
        UUID staffId = createUser("STAFF", true);
        ShowFixture show = createShow("Concurrent Gate", 1);
        assignStaffToVenue(staffId, show.venueId(), null);

        TicketResponse ticket = issueTickets(customerId, show, show.seatIds()).get(0);
        TicketQrResponse qr = ticketService.getMyTicketQr(customerId, ticket.ticketId());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);

        try {
            Callable<String> task = () -> {
                ready.countDown();
                go.await(5, TimeUnit.SECONDS);
                return checkinService.validateAndCheckIn(
                        staffId,
                        new ValidateTicketRequest(show.showId(), qr.qrPayload(), null)).outcome();
            };

            Future<String> f1 = pool.submit(task);
            Future<String> f2 = pool.submit(task);

            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();

            List<String> outcomes = List.of(f1.get(10, TimeUnit.SECONDS), f2.get(10, TimeUnit.SECONDS));
            assertEquals(1, outcomes.stream().filter("VALID"::equals).count());
            assertEquals(1, outcomes.stream().filter("ALREADY_USED"::equals).count());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void customerUnassignedOrDisabledStaffAreRejectedWith403() throws Exception {
        UUID customerId = createUser("USER", true);
        UUID assignedStaffId = createUser("STAFF", true);
        UUID unassignedStaffId = createUser("STAFF", true);
        UUID disabledStaffId = createUser("STAFF", false);

        ShowFixture show1 = createShow("Authorized Venue", 1);
        ShowFixture show2 = createShow("Other Venue", 1);
        assignStaffToVenue(assignedStaffId, show1.venueId(), null);
        assignStaffToVenue(unassignedStaffId, show2.venueId(), null);
        assignStaffToVenue(disabledStaffId, show1.venueId(), null);

        TicketResponse ticket = issueTickets(customerId, show1, show1.seatIds()).get(0);

        // HTTP security rejects unauthenticated (401) and ordinary customer ROLE_USER (403).
        HttpResponse<String> unauthResp = postValidateHttp(null, show1.showId(), ticket.ticketCode());
        assertEquals(401, unauthResp.statusCode());

        HttpResponse<String> customerResp = postValidateHttp(
                mintJwt(customerId, "USER"), show1.showId(), ticket.ticketCode());
        assertEquals(403, customerResp.statusCode());

        // Unassigned staff cannot validate another venue's show.
        HttpResponse<String> unassignedHttp = postValidateHttp(
                mintJwt(unassignedStaffId, "STAFF"), show1.showId(), ticket.ticketCode());
        assertEquals(403, unassignedHttp.statusCode());

        // Disabled staff cannot validate even if JWT was previously issued.
        ResponseStatusException disabledErr = assertThrows(
                ResponseStatusException.class,
                () -> checkinService.validateAndCheckIn(
                        disabledStaffId,
                        new ValidateTicketRequest(show1.showId(), null, ticket.ticketCode())));
        assertEquals(HttpStatus.FORBIDDEN, disabledErr.getStatusCode());

        // Assigned staff succeeds over HTTP.
        HttpResponse<String> validHttp = postValidateHttp(
                mintJwt(assignedStaffId, "STAFF"), show1.showId(), ticket.ticketCode());
        assertEquals(200, validHttp.statusCode());
        assertTrue(validHttp.body().contains("\"outcome\":\"VALID\""));
    }
}
