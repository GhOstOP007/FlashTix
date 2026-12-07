package com.flashtix;

import com.flashtix.cache.FlashTixCacheService;
import com.flashtix.dto.AuthenticatedReservationRequest;
import com.flashtix.dto.CreateEventRequest;
import com.flashtix.dto.CreateShowRequest;
import com.flashtix.dto.CreateVenueRequest;
import com.flashtix.dto.EventResponse;
import com.flashtix.dto.LoginRequest;
import com.flashtix.dto.RegisterRequest;
import com.flashtix.dto.ShowResponse;
import com.flashtix.dto.ShowSeatResponse;
import com.flashtix.messaging.BookingDomainEvent;
import com.flashtix.messaging.BookingEventConsumer;
import com.flashtix.messaging.BookingEventPublisher;
import com.flashtix.service.AuthService;
import com.flashtix.service.AuthenticatedReservationService;
import com.flashtix.service.EventService;
import com.flashtix.service.ShowService;
import com.flashtix.service.VenueService;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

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
                "flashtix.redis.enabled=true",
                "flashtix.ratelimit.enabled=true",
                "flashtix.ratelimit.auth-max-requests=3",
                "flashtix.ratelimit.window-seconds=60",
                "flashtix.kafka.enabled=true",
                "spring.kafka.listener.auto-startup=true",
                "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}"
        })
@EmbeddedKafka(
        partitions = 1,
        topics = {"flashtix.reservations", "flashtix.payments", "flashtix.tickets"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Testcontainers
class RedisKafkaIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void registerRedisProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @LocalServerPort
    private int port;

    @Autowired
    private FlashTixCacheService cacheService;

    @Autowired
    private BookingEventPublisher eventPublisher;

    @Autowired
    private BookingEventConsumer eventConsumer;

    @Autowired
    private EventService eventService;

    @Autowired
    private VenueService venueService;

    @Autowired
    private ShowService showService;

    @Autowired
    private AuthService authService;

    @Autowired
    private AuthenticatedReservationService reservationService;

    @Test
    void redisCachingEvictionRateLimitingAndKafkaEventsWorkEndToEnd() throws Exception {
        assertEquals("UP", cacheService.pingStatus());
        assertTrue(eventPublisher.isEnabled());

        // 1. Seed event, venue, show, and customer.
        EventResponse event = eventService.createEvent(new CreateEventRequest(
                "Redis Kafka Fest",
                "Testing caching and event streaming",
                "CONCERT",
                Instant.now().plus(10, ChronoUnit.DAYS),
                "Cloud Arena",
                "Hyderabad"));

        var venue = venueService.createVenue(new CreateVenueRequest(
                "Cloud Arena",
                "Hyderabad",
                "Tech District",
                2,
                3));

        ShowResponse show = showService.createShow(new CreateShowRequest(
                event.id(),
                venue.id(),
                Instant.now().plus(10, ChronoUnit.DAYS),
                new BigDecimal("499.00")));

        var auth = authService.register(new RegisterRequest(
                "Stream Tester",
                "stream-tester@flashtix.test",
                "StrongPass123!"));

        // 2. Verify Redis cache miss -> hit for show seats.
        long missesBefore = cacheService.getMisses();
        long hitsBefore = cacheService.getHits();

        List<ShowSeatResponse> firstRead = showService.getShowSeats(show.id());
        assertEquals(6, firstRead.size());
        assertEquals("AVAILABLE", firstRead.get(0).status());
        assertTrue(cacheService.getMisses() > missesBefore);

        List<ShowSeatResponse> cachedRead = showService.getShowSeats(show.id());
        assertEquals(6, cachedRead.size());
        assertTrue(cacheService.getHits() > hitsBefore);

        // 3. Reserve a seat -> evicts Redis seat cache & publishes RESERVATION_HELD to Kafka.
        long evictionsBefore = cacheService.getEvictions();
        var held = reservationService.createReservation(
                auth.userId(),
                new AuthenticatedReservationRequest(
                        UUID.randomUUID(),
                        show.id(),
                        List.of(firstRead.get(0).id())));

        assertEquals("HELD", held.status());
        assertTrue(cacheService.getEvictions() > evictionsBefore);

        List<ShowSeatResponse> postReserveSeats = showService.getShowSeats(show.id());
        assertEquals("HELD", postReserveSeats.get(0).status());

        // 4. Cancel reservation -> evicts Redis seat cache & publishes RESERVATION_CANCELLED to Kafka.
        var cancelled = reservationService.cancelReservation(
                auth.userId(),
                held.reservationId());
        assertEquals("CANCELLED", cancelled.status());

        List<ShowSeatResponse> postCancelSeats = showService.getShowSeats(show.id());
        assertEquals("AVAILABLE", postCancelSeats.get(0).status());

        // 5. Wait for Kafka consumer to process RESERVATION_HELD & RESERVATION_CANCELLED.
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            List<BookingDomainEvent> events = eventConsumer.getRecentEvents();
            boolean sawHeld = events.stream().anyMatch(e ->
                    "RESERVATION_HELD".equals(e.eventType())
                            && held.reservationId().equals(e.reservationId()));
            boolean sawCancelled = events.stream().anyMatch(e ->
                    "RESERVATION_CANCELLED".equals(e.eventType())
                            && held.reservationId().equals(e.reservationId()));
            if (sawHeld && sawCancelled) {
                break;
            }
            Thread.sleep(150);
        }

        List<BookingDomainEvent> consumed = eventConsumer.getRecentEvents();
        assertTrue(consumed.stream().anyMatch(e ->
                "RESERVATION_HELD".equals(e.eventType())
                        && held.reservationId().equals(e.reservationId())));
        assertTrue(consumed.stream().anyMatch(e ->
                "RESERVATION_CANCELLED".equals(e.eventType())
                        && held.reservationId().equals(e.reservationId())));

        // 6. Verify Redis distributed rate limiting (limit=3 on /api/auth/login -> 4th returns 429).
        HttpClient client = HttpClient.newHttpClient();
        String loginJson = "{\"email\":\"stream-tester@flashtix.test\",\"password\":\"WrongPass999\"}";
        int lastStatus = 0;
        for (int i = 0; i < 4; i++) {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + port + "/api/auth/login"))
                    .header("Content-Type", "application/json")
                    .header("X-Forwarded-For", "198.51.100.77")
                    .POST(HttpRequest.BodyPublishers.ofString(loginJson))
                    .build();
            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            lastStatus = resp.statusCode();
            if (i < 3) {
                assertEquals(401, lastStatus);
                assertEquals("3", resp.headers().firstValue("X-RateLimit-Limit").orElse(""));
            }
        }
        assertEquals(429, lastStatus);

        // Verify login still succeeds cleanly from a different client IP.
        var okLogin = authService.login(new LoginRequest("stream-tester@flashtix.test", "StrongPass123!"));
        assertNotNull(okLogin.accessToken());

        // 7. Verify /api/health reports Redis UP and Kafka telemetry.
        HttpResponse<String> healthResp = client.send(
                HttpRequest.newBuilder()
                        .uri(URI.create("http://localhost:" + port + "/api/health"))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, healthResp.statusCode());
        assertTrue(healthResp.body().contains("\"status\":\"UP\""));
        assertTrue(healthResp.body().contains("\"enabled\":true"));
    }
}
