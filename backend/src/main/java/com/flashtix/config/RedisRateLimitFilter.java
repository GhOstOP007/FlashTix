package com.flashtix.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;

/**
 * Distributed Redis fixed-window rate limiter protecting authentication and
 * seat-reservation write endpoints. Falls back cleanly (fail-open) if Redis
 * is disabled or temporarily unreachable so core booking stays available.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RedisRateLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RedisRateLimitFilter.class);

    private final StringRedisTemplate redisTemplate;
    private final boolean enabled;
    private final int authMaxRequests;
    private final int bookingMaxRequests;
    private final Duration window;

    public RedisRateLimitFilter(
            ObjectProvider<StringRedisTemplate> redisProvider,
            @Value("${flashtix.redis.enabled:true}") boolean redisEnabled,
            @Value("${flashtix.ratelimit.enabled:true}") boolean rateLimitEnabled,
            @Value("${flashtix.ratelimit.auth-max-requests:60}") int authMaxRequests,
            @Value("${flashtix.ratelimit.booking-max-requests:120}") int bookingMaxRequests,
            @Value("${flashtix.ratelimit.window-seconds:60}") long windowSeconds) {

        this.redisTemplate = redisProvider.getIfAvailable();
        this.enabled = redisEnabled && rateLimitEnabled && this.redisTemplate != null;
        this.authMaxRequests = Math.max(1, authMaxRequests);
        this.bookingMaxRequests = Math.max(1, bookingMaxRequests);
        this.window = Duration.ofSeconds(Math.max(1, windowSeconds));
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        if (!enabled || !"POST".equalsIgnoreCase(request.getMethod())) {
            filterChain.doFilter(request, response);
            return;
        }

        String path = request.getRequestURI();
        String bucket = resolveBucket(path);
        if (bucket == null) {
            filterChain.doFilter(request, response);
            return;
        }

        int limit = "auth".equals(bucket) ? authMaxRequests : bookingMaxRequests;
        String key = "flashtix:rl:" + bucket + ":" + resolveClientKey(request);

        try {
            Long current = redisTemplate.opsForValue().increment(key);
            if (current != null && current == 1L) {
                redisTemplate.expire(key, window);
            }

            long count = current == null ? 1L : current;
            long remaining = Math.max(0L, limit - count);
            response.setHeader("X-RateLimit-Limit", String.valueOf(limit));
            response.setHeader("X-RateLimit-Remaining", String.valueOf(remaining));

            if (count > limit) {
                response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
                response.setHeader("Retry-After", String.valueOf(window.toSeconds()));
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                response.getWriter().write(
                        "{\"status\":429,\"error\":\"Too Many Requests\",\"detail\":\"Rate limit exceeded. Please retry shortly.\"}");
                return;
            }
        } catch (DataAccessException ex) {
            log.debug("Redis rate limiter skipped (Redis unavailable): {}", ex.getMessage());
        }

        filterChain.doFilter(request, response);
    }

    private static String resolveBucket(String path) {
        if (path == null) {
            return null;
        }
        if (path.equals("/api/auth/login")
                || path.equals("/api/auth/register")
                || path.equals("/api/auth/forgot-password")) {
            return "auth";
        }
        if (path.equals("/api/reservations")) {
            return "booking";
        }
        return null;
    }

    private static String resolveClientKey(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr() != null ? request.getRemoteAddr() : "unknown";
    }
}
