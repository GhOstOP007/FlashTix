package com.flashtix.cache;

import com.flashtix.dto.EventResponse;
import com.flashtix.dto.ShowSeatResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Cache-aside Redis layer for high-traffic read endpoints (event catalog & seat maps).
 * PostgreSQL remains the authoritative lock & transactional source of truth; Redis
 * errors or unavailability degrade gracefully to direct PostgreSQL queries.
 */
@Service
public class FlashTixCacheService {

    private static final Logger log = LoggerFactory.getLogger(FlashTixCacheService.class);
    private static final String UPCOMING_EVENTS_KEY = "flashtix:events:upcoming";

    private final StringRedisTemplate redisTemplate;
    private final JsonMapper jsonMapper;
    private final boolean enabled;
    private final Duration eventsTtl;
    private final Duration seatsTtl;

    private final AtomicLong hits = new AtomicLong();
    private final AtomicLong misses = new AtomicLong();
    private final AtomicLong evictions = new AtomicLong();

    public FlashTixCacheService(
            ObjectProvider<StringRedisTemplate> redisProvider,
            JsonMapper jsonMapper,
            @Value("${flashtix.redis.enabled:true}") boolean enabled,
            @Value("${flashtix.redis.events-ttl-seconds:60}") long eventsTtlSeconds,
            @Value("${flashtix.redis.seats-ttl-seconds:5}") long seatsTtlSeconds) {

        this.redisTemplate = redisProvider.getIfAvailable();
        this.jsonMapper = jsonMapper;
        this.enabled = enabled && this.redisTemplate != null;
        this.eventsTtl = Duration.ofSeconds(Math.max(1, eventsTtlSeconds));
        this.seatsTtl = Duration.ofSeconds(Math.max(1, seatsTtlSeconds));
    }

    public boolean isEnabled() {
        return enabled;
    }

    public Optional<List<EventResponse>> getUpcomingEvents() {
        return readArray(UPCOMING_EVENTS_KEY, EventResponse[].class);
    }

    public void putUpcomingEvents(List<EventResponse> events) {
        if (!enabled || events == null) {
            return;
        }
        writeJson(UPCOMING_EVENTS_KEY, events, eventsTtl);
    }

    public Optional<EventResponse> getEvent(Long eventId) {
        if (!enabled || eventId == null) {
            return Optional.empty();
        }
        return readObject(eventKey(eventId), EventResponse.class);
    }

    public void putEvent(EventResponse event) {
        if (!enabled || event == null || event.id() == null) {
            return;
        }
        writeJson(eventKey(event.id()), event, eventsTtl);
    }

    public Optional<List<ShowSeatResponse>> getShowSeats(Long showId) {
        if (!enabled || showId == null) {
            return Optional.empty();
        }
        return readArray(showSeatsKey(showId), ShowSeatResponse[].class);
    }

    public void putShowSeats(Long showId, List<ShowSeatResponse> seats) {
        if (!enabled || showId == null || seats == null) {
            return;
        }
        writeJson(showSeatsKey(showId), seats, seatsTtl);
    }

    public void evictUpcomingEventsAfterCommit() {
        runAfterCommit(() -> deleteKey(UPCOMING_EVENTS_KEY));
    }

    public void evictEventAfterCommit(Long eventId) {
        if (eventId == null) {
            return;
        }
        runAfterCommit(() -> {
            deleteKey(UPCOMING_EVENTS_KEY);
            deleteKey(eventKey(eventId));
        });
    }

    public void evictShowSeatsAfterCommit(Long showId) {
        if (showId == null) {
            return;
        }
        runAfterCommit(() -> deleteKey(showSeatsKey(showId)));
    }

    public void evictShowSeatsNow(Long showId) {
        if (showId == null) {
            return;
        }
        deleteKey(showSeatsKey(showId));
    }

    public String pingStatus() {
        if (!enabled) {
            return "DISABLED";
        }
        try {
            String pong = redisTemplate.execute((RedisConnection connection) -> connection.ping());
            return "PONG".equalsIgnoreCase(pong) ? "UP" : "DOWN";
        } catch (Exception ex) {
            return "DOWN";
        }
    }

    public long getHits() {
        return hits.get();
    }

    public long getMisses() {
        return misses.get();
    }

    public long getEvictions() {
        return evictions.get();
    }

    private <T> Optional<T> readObject(String key, Class<T> type) {
        if (!enabled) {
            return Optional.empty();
        }
        try {
            String raw = redisTemplate.opsForValue().get(key);
            if (raw == null) {
                misses.incrementAndGet();
                return Optional.empty();
            }
            T parsed = jsonMapper.readValue(raw, type);
            hits.incrementAndGet();
            return Optional.ofNullable(parsed);
        } catch (DataAccessException ex) {
            log.debug("Redis read unavailable for key {}: {}", key, ex.getMessage());
            return Optional.empty();
        } catch (Exception ex) {
            log.warn("Failed to deserialize cached object for key {}", key, ex);
            deleteKey(key);
            return Optional.empty();
        }
    }

    private <T> Optional<List<T>> readArray(String key, Class<T[]> arrayType) {
        if (!enabled) {
            return Optional.empty();
        }
        try {
            String raw = redisTemplate.opsForValue().get(key);
            if (raw == null) {
                misses.incrementAndGet();
                return Optional.empty();
            }
            T[] parsed = jsonMapper.readValue(raw, arrayType);
            hits.incrementAndGet();
            return Optional.of(Arrays.asList(parsed));
        } catch (DataAccessException ex) {
            log.debug("Redis read unavailable for key {}: {}", key, ex.getMessage());
            return Optional.empty();
        } catch (Exception ex) {
            log.warn("Failed to deserialize cached list for key {}", key, ex);
            deleteKey(key);
            return Optional.empty();
        }
    }

    private void writeJson(String key, Object value, Duration ttl) {
        if (!enabled) {
            return;
        }
        try {
            String json = jsonMapper.writeValueAsString(value);
            redisTemplate.opsForValue().set(key, json, ttl);
        } catch (DataAccessException ex) {
            log.debug("Redis write unavailable for key {}: {}", key, ex.getMessage());
        } catch (Exception ex) {
            log.warn("Failed to serialize value for Redis key {}", key, ex);
        }
    }

    private void deleteKey(String key) {
        if (!enabled) {
            return;
        }
        try {
            redisTemplate.delete(key);
            evictions.incrementAndGet();
        } catch (DataAccessException ex) {
            log.debug("Redis delete unavailable for key {}: {}", key, ex.getMessage());
        }
    }

    private void runAfterCommit(Runnable action) {
        if (!enabled) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            action.run();
                        }
                    });
        } else {
            action.run();
        }
    }

    private static String eventKey(Long eventId) {
        return "flashtix:event:" + eventId;
    }

    private static String showSeatsKey(Long showId) {
        return "flashtix:show:" + showId + ":seats";
    }
}
