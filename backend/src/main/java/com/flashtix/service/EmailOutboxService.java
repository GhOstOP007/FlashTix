package com.flashtix.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.HtmlUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

@Service
public class EmailOutboxService {

    private static final Logger log = LoggerFactory.getLogger(EmailOutboxService.class);
    private static final int BATCH_SIZE = 50;
    private static final int MAX_ERROR_LENGTH = 500;
    private static final DateTimeFormatter MAIL_DATE_FORMAT =
            DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a z")
                    .withZone(ZoneId.of("Asia/Kolkata"));

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final EmailSender emailSender;
    private final TicketQrService ticketQrService;
    private final String publicBaseUrl;
    private final int maxAttempts;

    public record OutboxProcessingResult(
            int claimed,
            int sent,
            int retried,
            int failed) {
    }

    private record ClaimedEmail(
            UUID id,
            String dedupKey,
            String notificationType,
            String recipientEmail,
            String subject,
            String bodyHtml,
            int attemptCount,
            int maxAttempts) {
    }

    private record ReservationContext(
            UUID reservationId,
            UUID userId,
            String fullName,
            String email,
            String eventTitle,
            String venueName,
            String city,
            Instant showStartTime,
            Instant expiresAt,
            BigDecimal totalPrice,
            List<String> seats) {
    }

    private record TicketSnippet(
            UUID ticketId,
            String ticketCode,
            String qrNonce,
            String seatLabel) {
    }

    private record CompensationOwner(
            UUID userId,
            UUID reservationId,
            String reason) {
    }

    public EmailOutboxService(
            JdbcTemplate jdbc,
            PlatformTransactionManager txManager,
            EmailSender emailSender,
            TicketQrService ticketQrService,
            @Value("${flashtix.mail.base-url:http://localhost:5173}") String publicBaseUrl,
            @Value("${flashtix.mail.max-attempts:5}") int maxAttempts) {

        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
        this.emailSender = emailSender;
        this.ticketQrService = ticketQrService;
        this.publicBaseUrl = publicBaseUrl.endsWith("/")
                ? publicBaseUrl.substring(0, publicBaseUrl.length() - 1)
                : publicBaseUrl;
        this.maxAttempts = Math.max(1, maxAttempts);
    }

    // =====================================================
    // TRANSACTIONAL ENQUEUE METHODS (NON-BLOCKING)
    // =====================================================

    public void enqueueBookingConfirmation(UUID userId, UUID reservationId) {
        ReservationContext ctx = loadReservationContext(userId, reservationId);
        if (ctx == null) {
            return;
        }

        List<TicketSnippet> tickets = jdbc.query("""
                SELECT t.id, t.ticket_code, t.qr_nonce,
                       CONCAT(s.row_label, s.seat_number) AS seat_label
                FROM tickets t
                JOIN show_seats ss
                  ON ss.id = t.show_seat_id
                 AND ss.show_id = t.show_id
                JOIN seats s ON s.id = ss.seat_id
                WHERE t.reservation_id = ?
                  AND t.user_id = ?
                  AND t.status <> 'CANCELLED'
                ORDER BY s.row_label, s.seat_number
                """,
                (rs, n) -> new TicketSnippet(
                        rs.getObject("id", UUID.class),
                        rs.getString("ticket_code"),
                        rs.getString("qr_nonce"),
                        rs.getString("seat_label")),
                reservationId,
                userId);

        StringBuilder ticketBlocks = new StringBuilder();
        for (TicketSnippet t : tickets) {
            String payload = ticketQrService.buildSignedPayload(t.ticketId(), t.ticketCode(), t.qrNonce());
            String svg = ticketQrService.renderQrSvg(payload, 140);
            String ticketLink = HtmlUtils.htmlEscape(publicBaseUrl + "/api/tickets/" + t.ticketId());
            ticketBlocks.append("""
                    <div style="border:1px solid #cbd5e1;border-radius:10px;padding:12px;margin:10px 0;background:#ffffff;">
                      <p style="margin:0 0 6px;font-weight:700;color:#0f172a;">Seat %s · Code %s</p>
                      <div>%s</div>
                      <p style="margin:6px 0 0;font-size:12px;color:#475569;">Ticket Pass: <a href="%s">%s</a></p>
                    </div>
                    """.formatted(
                    HtmlUtils.htmlEscape(t.seatLabel()),
                    HtmlUtils.htmlEscape(t.ticketCode()),
                    svg,
                    ticketLink,
                    ticketLink));
        }

        String subject = "FlashTix Booking Confirmed: " + ctx.eventTitle();
        String html = wrapEmail(
                "Booking Confirmed",
                """
                <p>Hi %s,</p>
                <p>Your booking for <strong>%s</strong> is confirmed!</p>
                <ul>
                  <li><strong>Venue:</strong> %s, %s</li>
                  <li><strong>Showtime:</strong> %s</li>
                  <li><strong>Seats:</strong> %s</li>
                  <li><strong>Total Paid:</strong> INR %s</li>
                  <li><strong>Booking Reference:</strong> <code>%s</code></li>
                </ul>
                <h3 style="margin-top:16px;">Your Entry QR Passes</h3>
                %s
                """.formatted(
                        HtmlUtils.htmlEscape(ctx.fullName()),
                        HtmlUtils.htmlEscape(ctx.eventTitle()),
                        HtmlUtils.htmlEscape(ctx.venueName()),
                        HtmlUtils.htmlEscape(ctx.city()),
                        HtmlUtils.htmlEscape(MAIL_DATE_FORMAT.format(ctx.showStartTime())),
                        HtmlUtils.htmlEscape(String.join(", ", ctx.seats())),
                        HtmlUtils.htmlEscape(ctx.totalPrice().toPlainString()),
                        HtmlUtils.htmlEscape(ctx.reservationId().toString()),
                        ticketBlocks));

        insertOutbox(
                "BOOKING_CONFIRMED:" + reservationId,
                "BOOKING_CONFIRMED",
                ctx.userId(),
                ctx.email(),
                subject,
                html);
    }

    public void enqueuePaymentSuccess(
            UUID userId,
            UUID reservationId,
            UUID orderId,
            long amountPaise) {

        ReservationContext ctx = loadReservationContext(userId, reservationId);
        if (ctx == null) {
            return;
        }

        String amountInr = BigDecimal.valueOf(amountPaise, 2).toPlainString();
        String subject = "FlashTix Payment Receipt: INR " + amountInr;
        String html = wrapEmail(
                "Payment Successful",
                """
                <p>Hi %s,</p>
                <p>We received your payment of <strong>INR %s</strong> for <strong>%s</strong>.</p>
                <ul>
                  <li><strong>Payment Order ID:</strong> <code>%s</code></li>
                  <li><strong>Booking Reference:</strong> <code>%s</code></li>
                </ul>
                """.formatted(
                        HtmlUtils.htmlEscape(ctx.fullName()),
                        HtmlUtils.htmlEscape(amountInr),
                        HtmlUtils.htmlEscape(ctx.eventTitle()),
                        HtmlUtils.htmlEscape(orderId.toString()),
                        HtmlUtils.htmlEscape(reservationId.toString())));

        insertOutbox(
                "PAYMENT_SUCCESS:" + orderId,
                "PAYMENT_SUCCESS",
                ctx.userId(),
                ctx.email(),
                subject,
                html);
    }

    public void enqueuePaymentFailure(
            UUID userId,
            UUID reservationId,
            UUID orderId,
            String attemptKey,
            String failureReason) {

        ReservationContext ctx = loadReservationContext(userId, reservationId);
        if (ctx == null) {
            return;
        }

        String safeReason = failureReason == null || failureReason.isBlank()
                ? "Payment attempt did not complete"
                : failureReason;

        String subject = "FlashTix Payment Failed for " + ctx.eventTitle();
        String html = wrapEmail(
                "Payment Attempt Failed",
                """
                <p>Hi %s,</p>
                <p>Your recent payment attempt for <strong>%s</strong> failed.</p>
                <ul>
                  <li><strong>Reason:</strong> %s</li>
                  <li><strong>Booking Reference:</strong> <code>%s</code></li>
                </ul>
                <p>If your reservation hold has not expired, you can retry checkout in FlashTix.</p>
                """.formatted(
                        HtmlUtils.htmlEscape(ctx.fullName()),
                        HtmlUtils.htmlEscape(ctx.eventTitle()),
                        HtmlUtils.htmlEscape(safeReason),
                        HtmlUtils.htmlEscape(reservationId.toString())));

        insertOutbox(
                "PAYMENT_FAILURE:" + orderId + ":" + attemptKey,
                "PAYMENT_FAILURE",
                ctx.userId(),
                ctx.email(),
                subject,
                html);
    }

    public void enqueuePaymentPending(UUID userId, UUID reservationId, UUID orderId) {
        ReservationContext ctx = loadReservationContext(userId, reservationId);
        if (ctx == null) {
            return;
        }

        String subject = "FlashTix Payment Pending Confirmation";
        String html = wrapEmail(
                "Payment Pending",
                """
                <p>Hi %s,</p>
                <p>Your payment for <strong>%s</strong> is authorized and awaiting final provider confirmation.</p>
                <p>Booking Reference: <code>%s</code></p>
                """.formatted(
                        HtmlUtils.htmlEscape(ctx.fullName()),
                        HtmlUtils.htmlEscape(ctx.eventTitle()),
                        HtmlUtils.htmlEscape(reservationId.toString())));

        insertOutbox(
                "PAYMENT_PENDING:" + orderId,
                "PAYMENT_PENDING",
                ctx.userId(),
                ctx.email(),
                subject,
                html);
    }

    public void enqueueRefundInitiated(
            UUID userId,
            UUID reservationId,
            String providerPaymentId,
            String reason) {

        ReservationContext ctx = loadReservationContext(userId, reservationId);
        if (ctx == null || providerPaymentId == null || providerPaymentId.isBlank()) {
            return;
        }

        String subject = "FlashTix Refund Initiated for " + ctx.eventTitle();
        String html = wrapEmail(
                "Refund Initiated",
                """
                <p>Hi %s,</p>
                <p>A refund review/initiation has been opened for your payment on <strong>%s</strong>.</p>
                <ul>
                  <li><strong>Payment Reference:</strong> <code>%s</code></li>
                  <li><strong>Reason:</strong> %s</li>
                </ul>
                """.formatted(
                        HtmlUtils.htmlEscape(ctx.fullName()),
                        HtmlUtils.htmlEscape(ctx.eventTitle()),
                        HtmlUtils.htmlEscape(providerPaymentId),
                        HtmlUtils.htmlEscape(reason == null ? "LATE_CAPTURE" : reason)));

        insertOutbox(
                "REFUND_INITIATED:" + providerPaymentId,
                "REFUND_INITIATED",
                ctx.userId(),
                ctx.email(),
                subject,
                html);
    }

    public void enqueueRefundCompletedByPaymentId(String providerPaymentId) {
        if (providerPaymentId == null || providerPaymentId.isBlank()) {
            return;
        }

        List<CompensationOwner> rows = jdbc.query("""
                SELECT po.user_id, po.reservation_id, c.reason
                FROM payment_compensation_cases c
                JOIN payment_orders po ON po.id = c.payment_order_id
                WHERE c.provider = 'RAZORPAY'
                  AND c.provider_payment_id = ?
                """,
                (rs, n) -> new CompensationOwner(
                        rs.getObject("user_id", UUID.class),
                        rs.getObject("reservation_id", UUID.class),
                        rs.getString("reason")),
                providerPaymentId);

        if (rows.isEmpty()) {
            return;
        }

        CompensationOwner owner = rows.get(0);
        ReservationContext ctx = loadReservationContext(owner.userId(), owner.reservationId());
        if (ctx == null) {
            return;
        }

        String subject = "FlashTix Refund Completed for " + ctx.eventTitle();
        String html = wrapEmail(
                "Refund Completed",
                """
                <p>Hi %s,</p>
                <p>Your refund for <strong>%s</strong> has been processed.</p>
                <ul>
                  <li><strong>Payment Reference:</strong> <code>%s</code></li>
                  <li><strong>Booking Reference:</strong> <code>%s</code></li>
                </ul>
                """.formatted(
                        HtmlUtils.htmlEscape(ctx.fullName()),
                        HtmlUtils.htmlEscape(ctx.eventTitle()),
                        HtmlUtils.htmlEscape(providerPaymentId),
                        HtmlUtils.htmlEscape(owner.reservationId().toString())));

        insertOutbox(
                "REFUND_COMPLETED:" + providerPaymentId,
                "REFUND_COMPLETED",
                ctx.userId(),
                ctx.email(),
                subject,
                html);
    }

    public void enqueuePasswordReset(
            UUID tokenId,
            UUID userId,
            String recipientEmail,
            String fullName,
            String rawResetToken) {

        String resetUrl = publicBaseUrl + "/?resetToken=" + rawResetToken;
        String safeUrl = HtmlUtils.htmlEscape(resetUrl);
        String safeToken = HtmlUtils.htmlEscape(rawResetToken);

        String subject = "FlashTix Password Reset Request";
        String html = wrapEmail(
                "Reset Your Password",
                """
                <p>Hi %s,</p>
                <p>We received a request to reset your FlashTix password. This link expires in 15 minutes.</p>
                <p><a href="%s" style="display:inline-block;padding:10px 16px;background:#22c55e;color:#052e16;font-weight:700;border-radius:8px;text-decoration:none;">Reset Password</a></p>
                <p>Or paste this reset token in the FlashTix sign-in dialog:</p>
                <p><code>%s</code></p>
                <p>If you did not request a password reset, you can safely ignore this email.</p>
                """.formatted(
                        HtmlUtils.htmlEscape(fullName),
                        safeUrl,
                        safeToken));

        insertOutbox(
                "PASSWORD_RESET:" + tokenId,
                "PASSWORD_RESET",
                userId,
                recipientEmail,
                subject,
                html);
    }

    public void enqueueReservationCreated(UUID userId, UUID reservationId) {
        ReservationContext ctx = loadReservationContext(userId, reservationId);
        if (ctx == null) {
            return;
        }

        String subject = "FlashTix Seats Held: " + ctx.eventTitle();
        String html = wrapEmail(
                "Reservation Hold Created",
                """
                <p>Hi %s,</p>
                <p>Your seats for <strong>%s</strong> are temporarily held.</p>
                <ul>
                  <li><strong>Venue:</strong> %s, %s</li>
                  <li><strong>Seats:</strong> %s</li>
                  <li><strong>Hold Expires:</strong> %s</li>
                  <li><strong>Total:</strong> INR %s</li>
                </ul>
                <p>Please complete payment before the hold expires to receive your QR tickets.</p>
                """.formatted(
                        HtmlUtils.htmlEscape(ctx.fullName()),
                        HtmlUtils.htmlEscape(ctx.eventTitle()),
                        HtmlUtils.htmlEscape(ctx.venueName()),
                        HtmlUtils.htmlEscape(ctx.city()),
                        HtmlUtils.htmlEscape(String.join(", ", ctx.seats())),
                        HtmlUtils.htmlEscape(MAIL_DATE_FORMAT.format(ctx.expiresAt())),
                        HtmlUtils.htmlEscape(ctx.totalPrice().toPlainString())));

        insertOutbox(
                "RESERVATION_CREATED:" + reservationId,
                "RESERVATION_CREATED",
                ctx.userId(),
                ctx.email(),
                subject,
                html);
    }

    public void enqueueReservationCancelled(UUID userId, UUID reservationId) {
        ReservationContext ctx = loadReservationContext(userId, reservationId);
        if (ctx == null) {
            return;
        }

        String subject = "FlashTix Reservation Cancelled: " + ctx.eventTitle();
        String html = wrapEmail(
                "Reservation Cancelled",
                """
                <p>Hi %s,</p>
                <p>Your reservation for <strong>%s</strong> has been cancelled and your held seats have been released.</p>
                <p>Booking Reference: <code>%s</code></p>
                """.formatted(
                        HtmlUtils.htmlEscape(ctx.fullName()),
                        HtmlUtils.htmlEscape(ctx.eventTitle()),
                        HtmlUtils.htmlEscape(reservationId.toString())));

        insertOutbox(
                "RESERVATION_CANCELLED:" + reservationId,
                "RESERVATION_CANCELLED",
                ctx.userId(),
                ctx.email(),
                subject,
                html);
    }

    // =====================================================
    // BACKGROUND OUTBOX DELIVERY & RETRIES
    // =====================================================

    public OutboxProcessingResult processPendingBatch() {
        List<ClaimedEmail> claimed = tx.execute(status -> claimBatch());
        if (claimed == null || claimed.isEmpty()) {
            return new OutboxProcessingResult(0, 0, 0, 0);
        }

        int sent = 0;
        int retried = 0;
        int failed = 0;

        for (ClaimedEmail item : claimed) {
            try {
                emailSender.send(item.recipientEmail(), item.subject(), item.bodyHtml());
                tx.executeWithoutResult(status -> markSent(item.id()));
                log.info("Email delivery succeeded: id={}, type={}, dedupKey={}, to={}",
                        item.id(), item.notificationType(), item.dedupKey(), item.recipientEmail());
                sent++;
            } catch (Exception ex) {
                if (item.attemptCount() >= item.maxAttempts()) {
                    tx.executeWithoutResult(status -> markFailed(item.id(), ex.getMessage()));
                    log.warn("Email delivery failed permanently after {} attempt(s): id={}, dedupKey={}, error={}",
                            item.attemptCount(), item.id(), item.dedupKey(), ex.getMessage());
                    failed++;
                } else {
                    int backoffSeconds = computeBackoffSeconds(item.attemptCount());
                    tx.executeWithoutResult(status -> scheduleRetry(item.id(), ex.getMessage(), backoffSeconds));
                    log.warn("Email delivery failed transiently (attempt {}/{}), retrying in {}s: id={}, dedupKey={}, error={}",
                            item.attemptCount(), item.maxAttempts(), backoffSeconds,
                            item.id(), item.dedupKey(), ex.getMessage());
                    retried++;
                }
            }
        }

        return new OutboxProcessingResult(claimed.size(), sent, retried, failed);
    }

    private List<ClaimedEmail> claimBatch() {
        List<ClaimedEmail> rows = jdbc.query("""
                SELECT id, dedup_key, notification_type, recipient_email,
                       subject, body_html, attempt_count, max_attempts
                FROM email_outbox
                WHERE status = 'PENDING'
                  AND next_attempt_at <= clock_timestamp()
                ORDER BY next_attempt_at, created_at, id
                LIMIT ?
                FOR UPDATE SKIP LOCKED
                """,
                (rs, n) -> new ClaimedEmail(
                        rs.getObject("id", UUID.class),
                        rs.getString("dedup_key"),
                        rs.getString("notification_type"),
                        rs.getString("recipient_email"),
                        rs.getString("subject"),
                        rs.getString("body_html"),
                        rs.getInt("attempt_count") + 1,
                        rs.getInt("max_attempts")),
                BATCH_SIZE);

        for (ClaimedEmail row : rows) {
            jdbc.update("""
                    UPDATE email_outbox
                    SET attempt_count = ?,
                        next_attempt_at = clock_timestamp() + INTERVAL '60 seconds',
                        updated_at = clock_timestamp()
                    WHERE id = ?
                      AND status = 'PENDING'
                    """,
                    row.attemptCount(),
                    row.id());
        }

        return rows;
    }

    private void markSent(UUID id) {
        jdbc.update("""
                UPDATE email_outbox
                SET status = 'SENT',
                    sent_at = clock_timestamp(),
                    last_error = NULL,
                    updated_at = clock_timestamp()
                WHERE id = ?
                """,
                id);
    }

    private void scheduleRetry(UUID id, String error, int backoffSeconds) {
        jdbc.update("""
                UPDATE email_outbox
                SET status = 'PENDING',
                    next_attempt_at = clock_timestamp() + (? * INTERVAL '1 second'),
                    last_error = ?,
                    updated_at = clock_timestamp()
                WHERE id = ?
                """,
                backoffSeconds,
                truncateError(error),
                id);
    }

    private void markFailed(UUID id, String error) {
        jdbc.update("""
                UPDATE email_outbox
                SET status = 'FAILED',
                    last_error = ?,
                    updated_at = clock_timestamp()
                WHERE id = ?
                """,
                truncateError(error),
                id);
    }

    private void insertOutbox(
            String dedupKey,
            String notificationType,
            UUID userId,
            String recipientEmail,
            String subject,
            String bodyHtml) {

        jdbc.update("""
                INSERT INTO email_outbox (
                    id, dedup_key, notification_type, user_id,
                    recipient_email, subject, body_html, status, max_attempts
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING', ?)
                ON CONFLICT (dedup_key) DO NOTHING
                """,
                UUID.randomUUID(),
                dedupKey,
                notificationType,
                userId,
                recipientEmail,
                subject,
                bodyHtml,
                maxAttempts);
    }

    private ReservationContext loadReservationContext(UUID userId, UUID reservationId) {
        List<ReservationContext> rows = jdbc.query("""
                SELECT r.id AS reservation_id,
                       u.id AS user_id,
                       u.full_name,
                       u.email,
                       e.title AS event_title,
                       v.name AS venue_name,
                       v.city,
                       es.start_time AS show_start_time,
                       r.expires_at,
                       r.total_price
                FROM reservations r
                JOIN users u ON u.id = r.user_id
                JOIN event_shows es ON es.id = r.show_id
                JOIN events e ON e.id = es.event_id
                JOIN venues v ON v.id = es.venue_id
                WHERE r.id = ?
                  AND r.user_id = ?
                """,
                (rs, n) -> new ReservationContext(
                        rs.getObject("reservation_id", UUID.class),
                        rs.getObject("user_id", UUID.class),
                        rs.getString("full_name"),
                        rs.getString("email"),
                        rs.getString("event_title"),
                        rs.getString("venue_name"),
                        rs.getString("city"),
                        rs.getTimestamp("show_start_time").toInstant(),
                        rs.getTimestamp("expires_at").toInstant(),
                        rs.getBigDecimal("total_price"),
                        List.of()),
                reservationId,
                userId);

        if (rows.isEmpty()) {
            return null;
        }

        ReservationContext base = rows.get(0);
        List<String> seatLabels = jdbc.queryForList("""
                SELECT CONCAT(s.row_label, s.seat_number)
                FROM reservation_seats rs
                JOIN show_seats ss
                  ON ss.id = rs.show_seat_id
                 AND ss.show_id = rs.show_id
                JOIN seats s ON s.id = ss.seat_id
                WHERE rs.reservation_id = ?
                ORDER BY s.row_label, s.seat_number
                """,
                String.class,
                reservationId);

        return new ReservationContext(
                base.reservationId(),
                base.userId(),
                base.fullName(),
                base.email(),
                base.eventTitle(),
                base.venueName(),
                base.city(),
                base.showStartTime(),
                base.expiresAt(),
                base.totalPrice(),
                seatLabels);
    }

    private static String wrapEmail(String heading, String innerHtml) {
        return """
                <!DOCTYPE html>
                <html lang="en">
                <body style="font-family:system-ui,-apple-system,sans-serif;background:#f8fafc;color:#0f172a;padding:24px;">
                  <div style="max-width:560px;margin:0 auto;background:#ffffff;border:1px solid #e2e8f0;border-radius:12px;padding:24px;">
                    <div style="font-size:12px;font-weight:700;letter-spacing:0.12em;text-transform:uppercase;color:#0284c7;">FlashTix</div>
                    <h2 style="margin:8px 0 14px;">%s</h2>
                    %s
                  </div>
                </body>
                </html>
                """.formatted(HtmlUtils.htmlEscape(heading), innerHtml);
    }

    private static int computeBackoffSeconds(int attemptCount) {
        long seconds = 5L * (1L << Math.min(6, Math.max(0, attemptCount - 1)));
        return (int) Math.min(300L, seconds);
    }

    private static String truncateError(String error) {
        if (error == null) {
            return null;
        }
        return error.length() <= MAX_ERROR_LENGTH
                ? error
                : error.substring(0, MAX_ERROR_LENGTH);
    }
}
