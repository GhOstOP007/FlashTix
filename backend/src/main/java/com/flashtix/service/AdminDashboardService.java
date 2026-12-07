package com.flashtix.service;

import com.flashtix.cache.FlashTixCacheService;
import com.flashtix.dto.*;
import com.flashtix.entity.Event;
import com.flashtix.repository.EventRepository;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

@Service
public class AdminDashboardService {

    private static final Set<String> ALLOWED_CATEGORIES = Set.of(
            "CONCERT", "MOVIE", "SPORTS", "COMEDY", "THEATRE");

    private static final Set<String> ALLOWED_SHOW_STATUSES = Set.of(
            "SCHEDULED", "CANCELLED", "COMPLETED");

    private static final int MAX_POSTER_LENGTH = 512 * 1024;

    private final JdbcTemplate jdbc;
    private final EventRepository eventRepository;
    private final ShowService showService;
    private final VenueService venueService;
    private final FlashTixCacheService cacheService;

    public record DeleteEventOutcome(
            boolean deleted,
            boolean deactivated,
            EventResponse event) {
    }

    public record AdminShowSummary(
            Long showId,
            Long eventId,
            String eventTitle,
            Long venueId,
            String venueName,
            String city,
            Instant startTime,
            String status,
            int totalSeats,
            int availableSeats,
            int heldSeats,
            int bookedSeats,
            BigDecimal ticketPrice) {
    }

    public record AdminBookingRow(
            UUID reservationId,
            String status,
            BigDecimal totalPrice,
            int seatCount,
            Instant expiresAt,
            Instant createdAt,
            UUID userId,
            String userFullName,
            String userEmail,
            Long showId,
            Instant showStartTime,
            Long eventId,
            String eventTitle,
            String venueName,
            String paymentStatus,
            int ticketCount) {
    }

    public record EventPerformanceRow(
            Long eventId,
            String eventTitle,
            String category,
            boolean active,
            int showCount,
            long confirmedBookings,
            long confirmedTickets,
            BigDecimal revenueCollectedInr,
            long pendingPaymentsCount) {
    }

    public record RevenueReport(
            long totalBookings,
            long heldBookings,
            long confirmedBookings,
            long cancelledBookings,
            long expiredBookings,
            long totalConfirmedTickets,
            long checkedInTickets,
            BigDecimal revenueCollectedInr,
            long pendingPaymentsCount,
            BigDecimal pendingPaymentsAmountInr,
            long failedPaymentsCount,
            long openCompensationCasesCount,
            long totalCompensationCasesCount,
            List<EventPerformanceRow> eventPerformance) {
    }

    public AdminDashboardService(
            JdbcTemplate jdbc,
            EventRepository eventRepository,
            ShowService showService,
            VenueService venueService,
            FlashTixCacheService cacheService) {

        this.jdbc = jdbc;
        this.eventRepository = eventRepository;
        this.showService = showService;
        this.venueService = venueService;
        this.cacheService = cacheService;
    }

    // =========================================
    // 1. EVENT MANAGEMENT
    // =========================================

    @Transactional(readOnly = true)
    public List<EventResponse> listAllEvents(UUID adminId) {
        verifyActiveAdmin(adminId);
        return jdbc.query("""
                SELECT id, title, description, category, start_time,
                       venue_name, city, poster_url, active, created_at
                FROM events
                ORDER BY start_time DESC, id DESC
                """,
                (rs, n) -> new EventResponse(
                        rs.getLong("id"),
                        rs.getString("title"),
                        rs.getString("description"),
                        rs.getString("category"),
                        rs.getTimestamp("start_time").toInstant(),
                        rs.getString("venue_name"),
                        rs.getString("city"),
                        rs.getString("poster_url"),
                        rs.getBoolean("active"),
                        rs.getTimestamp("created_at").toInstant()));
    }

    @Transactional
    public EventResponse createEvent(UUID adminId, AdminEventRequest request) {
        verifyActiveAdmin(adminId);

        String category = normalizeCategory(request.category());
        String posterUrl = normalizePosterUrl(request.posterUrl());
        boolean active = request.active() == null || request.active();

        Event event = new Event(
                request.title().trim(),
                trimOrNull(request.description()),
                category,
                request.startTime(),
                request.venueName().trim(),
                request.city().trim(),
                posterUrl,
                active);

        Event saved = eventRepository.saveAndFlush(event);
        cacheService.evictEventAfterCommit(saved.getId());
        return toEventResponse(saved);
    }

    @Transactional
    public EventResponse updateEvent(
            UUID adminId,
            Long eventId,
            AdminEventRequest request) {

        verifyActiveAdmin(adminId);

        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Event not found"));

        String category = normalizeCategory(request.category());
        String posterUrl = normalizePosterUrl(request.posterUrl());
        boolean active = request.active() == null ? event.isActive() : request.active();

        event.updateDetails(
                request.title().trim(),
                trimOrNull(request.description()),
                category,
                request.startTime(),
                request.venueName().trim(),
                request.city().trim(),
                posterUrl,
                active);

        Event saved = eventRepository.saveAndFlush(event);
        cacheService.evictEventAfterCommit(saved.getId());
        return toEventResponse(saved);
    }

    @Transactional
    public EventResponse deactivateEvent(UUID adminId, Long eventId) {
        verifyActiveAdmin(adminId);

        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Event not found"));

        event.setActive(false);
        cacheService.evictEventAfterCommit(eventId);
        return toEventResponse(eventRepository.saveAndFlush(event));
    }

    @Transactional
    public DeleteEventOutcome deleteOrDeactivateEvent(UUID adminId, Long eventId) {
        verifyActiveAdmin(adminId);

        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Event not found"));

        Integer showCount = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM event_shows
                WHERE event_id = ?
                """,
                Integer.class,
                eventId);

        if (showCount != null && showCount > 0) {
            event.setActive(false);
            Event saved = eventRepository.saveAndFlush(event);
            cacheService.evictEventAfterCommit(eventId);
            return new DeleteEventOutcome(false, true, toEventResponse(saved));
        }

        eventRepository.delete(event);
        eventRepository.flush();
        cacheService.evictEventAfterCommit(eventId);
        return new DeleteEventOutcome(true, false, null);
    }

    // =========================================
    // 2. VENUE & SHOW MANAGEMENT
    // =========================================

    @Transactional(readOnly = true)
    public List<VenueResponse> listVenues(UUID adminId) {
        verifyActiveAdmin(adminId);
        return venueService.getAllVenues();
    }

    @Transactional
    public VenueResponse createVenue(UUID adminId, CreateVenueRequest request) {
        verifyActiveAdmin(adminId);
        return venueService.createVenue(request);
    }

    @Transactional(readOnly = true)
    public List<AdminShowSummary> listShows(UUID adminId) {
        verifyActiveAdmin(adminId);

        return jdbc.query("""
                SELECT
                    es.id AS show_id,
                    es.event_id,
                    e.title AS event_title,
                    es.venue_id,
                    v.name AS venue_name,
                    v.city,
                    es.start_time,
                    es.status,
                    COUNT(ss.id) AS total_seats,
                    COUNT(*) FILTER (WHERE ss.status = 'AVAILABLE') AS available_seats,
                    COUNT(*) FILTER (WHERE ss.status = 'HELD') AS held_seats,
                    COUNT(*) FILTER (WHERE ss.status = 'BOOKED') AS booked_seats,
                    COALESCE(MIN(ss.price), 0) AS ticket_price
                FROM event_shows es
                JOIN events e ON e.id = es.event_id
                JOIN venues v ON v.id = es.venue_id
                LEFT JOIN show_seats ss ON ss.show_id = es.id
                GROUP BY es.id, es.event_id, e.title, es.venue_id, v.name, v.city, es.start_time, es.status
                ORDER BY es.start_time DESC, es.id DESC
                """,
                (rs, n) -> new AdminShowSummary(
                        rs.getLong("show_id"),
                        rs.getLong("event_id"),
                        rs.getString("event_title"),
                        rs.getLong("venue_id"),
                        rs.getString("venue_name"),
                        rs.getString("city"),
                        rs.getTimestamp("start_time").toInstant(),
                        rs.getString("status"),
                        rs.getInt("total_seats"),
                        rs.getInt("available_seats"),
                        rs.getInt("held_seats"),
                        rs.getInt("booked_seats"),
                        rs.getBigDecimal("ticket_price")));
    }

    @Transactional
    public ShowResponse createShow(UUID adminId, CreateShowRequest request) {
        verifyActiveAdmin(adminId);
        ensureNoSchedulingConflict(request.venueId(), request.startTime(), null);
        return showService.createShow(request);
    }

    @Transactional
    public AdminShowSummary updateShow(
            UUID adminId,
            Long showId,
            AdminUpdateShowRequest request) {

        verifyActiveAdmin(adminId);

        List<Long> venueIds = jdbc.query("""
                SELECT venue_id
                FROM event_shows
                WHERE id = ?
                FOR UPDATE
                """,
                (rs, n) -> rs.getLong("venue_id"),
                showId);

        if (venueIds.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Show not found");
        }

        Long venueId = venueIds.get(0);

        String nextStatus = null;
        if (request.status() != null && !request.status().isBlank()) {
            nextStatus = request.status().trim().toUpperCase(Locale.ROOT);
            if (!ALLOWED_SHOW_STATUSES.contains(nextStatus)) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Invalid show status: " + nextStatus);
            }
        }

        if (request.startTime() != null) {
            if (!request.startTime().isAfter(Instant.now())
                    && !"COMPLETED".equals(nextStatus)
                    && !"CANCELLED".equals(nextStatus)) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Scheduled show start time must be in the future");
            }
            if (!"CANCELLED".equals(nextStatus) && !"COMPLETED".equals(nextStatus)) {
                ensureNoSchedulingConflict(venueId, request.startTime(), showId);
            }
            jdbc.update("""
                    UPDATE event_shows
                    SET start_time = ?
                    WHERE id = ?
                    """,
                    Timestamp.from(request.startTime()),
                    showId);
        }

        if (nextStatus != null) {
            jdbc.update("""
                    UPDATE event_shows
                    SET status = ?
                    WHERE id = ?
                    """,
                    nextStatus,
                    showId);
        }

        if (request.ticketPrice() != null) {
            // Only reprice unsold seats; booked/held seats preserve original pricing.
            jdbc.update("""
                    UPDATE show_seats
                    SET price = ?
                    WHERE show_id = ?
                      AND status IN ('AVAILABLE', 'BLOCKED')
                    """,
                    request.ticketPrice(),
                    showId);
        }

        cacheService.evictShowSeatsAfterCommit(showId);

        return listShows(adminId).stream()
                .filter(s -> s.showId().equals(showId))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Updated show missing"));
    }

    // =========================================
    // 3. BOOKING MANAGEMENT
    // =========================================

    @Transactional(readOnly = true)
    public List<AdminBookingRow> listBookings(
            UUID adminId,
            String statusFilter,
            Long eventId,
            String searchQuery,
            Integer limit) {

        verifyActiveAdmin(adminId);

        int clampedLimit = limit == null ? 100 : Math.max(1, Math.min(limit, 200));

        StringBuilder sql = new StringBuilder("""
                SELECT
                    r.id AS reservation_id,
                    r.status,
                    r.total_price,
                    r.expires_at,
                    r.created_at,
                    u.id AS user_id,
                    u.full_name AS user_full_name,
                    u.email AS user_email,
                    es.id AS show_id,
                    es.start_time AS show_start_time,
                    e.id AS event_id,
                    e.title AS event_title,
                    v.name AS venue_name,
                    (SELECT COUNT(*) FROM reservation_seats rs WHERE rs.reservation_id = r.id) AS seat_count,
                    (SELECT po.status FROM payment_orders po WHERE po.reservation_id = r.id LIMIT 1) AS payment_status,
                    (SELECT COUNT(*) FROM tickets t WHERE t.reservation_id = r.id) AS ticket_count
                FROM reservations r
                LEFT JOIN users u ON u.id = r.user_id
                JOIN event_shows es ON es.id = r.show_id
                JOIN events e ON e.id = es.event_id
                JOIN venues v ON v.id = es.venue_id
                WHERE 1 = 1
                """);

        List<Object> params = new ArrayList<>();

        if (statusFilter != null
                && !statusFilter.isBlank()
                && !"ALL".equalsIgnoreCase(statusFilter.trim())) {
            sql.append(" AND r.status = ? ");
            params.add(statusFilter.trim().toUpperCase(Locale.ROOT));
        }

        if (eventId != null) {
            sql.append(" AND e.id = ? ");
            params.add(eventId);
        }

        if (searchQuery != null && !searchQuery.isBlank()) {
            String pattern = "%" + searchQuery.trim().toLowerCase(Locale.ROOT) + "%";
            sql.append("""
                     AND (
                         LOWER(CAST(r.id AS TEXT)) LIKE ?
                         OR LOWER(COALESCE(u.email, '')) LIKE ?
                         OR LOWER(COALESCE(u.full_name, '')) LIKE ?
                         OR LOWER(e.title) LIKE ?
                     )
                    """);
            params.add(pattern);
            params.add(pattern);
            params.add(pattern);
            params.add(pattern);
        }

        sql.append(" ORDER BY r.created_at DESC LIMIT ? ");
        params.add(clampedLimit);

        return jdbc.query(
                sql.toString(),
                (rs, n) -> new AdminBookingRow(
                        rs.getObject("reservation_id", UUID.class),
                        rs.getString("status"),
                        rs.getBigDecimal("total_price"),
                        rs.getInt("seat_count"),
                        rs.getTimestamp("expires_at").toInstant(),
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getObject("user_id", UUID.class),
                        rs.getString("user_full_name"),
                        rs.getString("user_email"),
                        rs.getLong("show_id"),
                        rs.getTimestamp("show_start_time").toInstant(),
                        rs.getLong("event_id"),
                        rs.getString("event_title"),
                        rs.getString("venue_name"),
                        rs.getString("payment_status"),
                        rs.getInt("ticket_count")),
                params.toArray());
    }

    // =========================================
    // 4. REVENUE & OPERATIONS REPORT
    // =========================================

    @Transactional(readOnly = true)
    public RevenueReport getRevenueReport(UUID adminId) {
        verifyActiveAdmin(adminId);

        long totalBookings = countLong("SELECT COUNT(*) FROM reservations");
        long heldBookings = countLong("SELECT COUNT(*) FROM reservations WHERE status = 'HELD'");
        long confirmedBookings = countLong("SELECT COUNT(*) FROM reservations WHERE status = 'CONFIRMED'");
        long cancelledBookings = countLong("SELECT COUNT(*) FROM reservations WHERE status = 'CANCELLED'");
        long expiredBookings = countLong("SELECT COUNT(*) FROM reservations WHERE status = 'EXPIRED'");

        long totalConfirmedTickets = countLong(
                "SELECT COUNT(*) FROM tickets WHERE status IN ('ISSUED', 'USED')");
        long checkedInTickets = countLong(
                "SELECT COUNT(*) FROM tickets WHERE status = 'USED'");

        BigDecimal revenueCollected = paiseToInr(countLong(
                "SELECT COALESCE(SUM(amount_paise), 0) FROM payment_orders WHERE status = 'SUCCEEDED'"));
        long pendingPaymentsCount = countLong(
                "SELECT COUNT(*) FROM payment_orders WHERE status IN ('CREATED', 'PENDING')");
        BigDecimal pendingPaymentsAmount = paiseToInr(countLong(
                "SELECT COALESCE(SUM(amount_paise), 0) FROM payment_orders WHERE status IN ('CREATED', 'PENDING')"));
        long failedPaymentsCount = countLong(
                "SELECT COUNT(*) FROM payment_orders WHERE status = 'FAILED'");

        long openCompensationCases = countLong(
                "SELECT COUNT(*) FROM payment_compensation_cases WHERE status <> 'RESOLVED'");
        long totalCompensationCases = countLong(
                "SELECT COUNT(*) FROM payment_compensation_cases");

        List<EventPerformanceRow> eventPerformance = jdbc.query("""
                SELECT
                    e.id AS event_id,
                    e.title AS event_title,
                    e.category,
                    e.active,
                    COUNT(DISTINCT es.id) AS show_count,
                    COUNT(DISTINCT r.id) FILTER (WHERE r.status = 'CONFIRMED') AS confirmed_bookings,
                    (
                        SELECT COUNT(*)
                        FROM tickets t
                        JOIN event_shows es_t ON es_t.id = t.show_id
                        WHERE es_t.event_id = e.id
                          AND t.status IN ('ISSUED', 'USED')
                    ) AS confirmed_tickets,
                    COALESCE((
                        SELECT SUM(po.amount_paise)
                        FROM payment_orders po
                        JOIN reservations r_po ON r_po.id = po.reservation_id
                        JOIN event_shows es_po ON es_po.id = r_po.show_id
                        WHERE es_po.event_id = e.id
                          AND po.status = 'SUCCEEDED'
                    ), 0) AS revenue_paise,
                    (
                        SELECT COUNT(*)
                        FROM payment_orders po
                        JOIN reservations r_po ON r_po.id = po.reservation_id
                        JOIN event_shows es_po ON es_po.id = r_po.show_id
                        WHERE es_po.event_id = e.id
                          AND po.status IN ('CREATED', 'PENDING')
                    ) AS pending_payments_count
                FROM events e
                LEFT JOIN event_shows es ON es.event_id = e.id
                LEFT JOIN reservations r ON r.show_id = es.id
                GROUP BY e.id, e.title, e.category, e.active, e.start_time
                ORDER BY revenue_paise DESC, e.start_time DESC
                """,
                (rs, n) -> new EventPerformanceRow(
                        rs.getLong("event_id"),
                        rs.getString("event_title"),
                        rs.getString("category"),
                        rs.getBoolean("active"),
                        rs.getInt("show_count"),
                        rs.getLong("confirmed_bookings"),
                        rs.getLong("confirmed_tickets"),
                        paiseToInr(rs.getLong("revenue_paise")),
                        rs.getLong("pending_payments_count")));

        return new RevenueReport(
                totalBookings,
                heldBookings,
                confirmedBookings,
                cancelledBookings,
                expiredBookings,
                totalConfirmedTickets,
                checkedInTickets,
                revenueCollected,
                pendingPaymentsCount,
                pendingPaymentsAmount,
                failedPaymentsCount,
                openCompensationCases,
                totalCompensationCases,
                eventPerformance);
    }

    // =========================================
    // HELPERS
    // =========================================

    private void verifyActiveAdmin(UUID adminId) {
        if (adminId == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Admin authentication required");
        }

        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM users
                WHERE id = ?
                  AND role = 'ADMIN'
                  AND enabled = TRUE
                """,
                Integer.class,
                adminId);

        if (count == null || count != 1) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Active administrator role is required");
        }
    }

    private void ensureNoSchedulingConflict(Long venueId, Instant startTime, Long excludeShowId) {
        Timestamp windowStart = Timestamp.from(startTime.minus(59, ChronoUnit.MINUTES));
        Timestamp windowEnd = Timestamp.from(startTime.plus(59, ChronoUnit.MINUTES));
        Integer conflicts;
        if (excludeShowId == null) {
            conflicts = jdbc.queryForObject("""
                    SELECT COUNT(*)
                    FROM event_shows
                    WHERE venue_id = ?
                      AND status = 'SCHEDULED'
                      AND start_time BETWEEN ? AND ?
                    """,
                    Integer.class,
                    venueId,
                    windowStart,
                    windowEnd);
        } else {
            conflicts = jdbc.queryForObject("""
                    SELECT COUNT(*)
                    FROM event_shows
                    WHERE venue_id = ?
                      AND id <> ?
                      AND status = 'SCHEDULED'
                      AND start_time BETWEEN ? AND ?
                    """,
                    Integer.class,
                    venueId,
                    excludeShowId,
                    windowStart,
                    windowEnd);
        }

        if (conflicts != null && conflicts > 0) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Scheduling conflict: another show is scheduled at this venue within 60 minutes");
        }
    }

    private long countLong(String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        return value == null ? 0L : value;
    }

    private static BigDecimal paiseToInr(long paise) {
        return BigDecimal.valueOf(paise, 2);
    }

    private static String normalizeCategory(String category) {
        String normalized = category.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_CATEGORIES.contains(normalized)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Unsupported category: " + normalized);
        }
        return normalized;
    }

    private static String normalizePosterUrl(String posterUrl) {
        if (posterUrl == null || posterUrl.isBlank()) {
            return null;
        }
        String trimmed = posterUrl.trim();
        if (trimmed.length() > MAX_POSTER_LENGTH) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Poster URL or image payload exceeds maximum size");
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        boolean safe = lower.startsWith("https://")
                || lower.startsWith("http://")
                || lower.startsWith("/")
                || lower.startsWith("data:image/png;base64,")
                || lower.startsWith("data:image/jpeg;base64,")
                || lower.startsWith("data:image/jpg;base64,")
                || lower.startsWith("data:image/webp;base64,")
                || lower.startsWith("data:image/gif;base64,");
        if (!safe) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid poster URL scheme");
        }
        return trimmed;
    }

    private static String trimOrNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static EventResponse toEventResponse(Event event) {
        return new EventResponse(
                event.getId(),
                event.getTitle(),
                event.getDescription(),
                event.getCategory(),
                event.getStartTime(),
                event.getVenueName(),
                event.getCity(),
                event.getPosterUrl(),
                event.isActive(),
                event.getCreatedAt());
    }
}
