package com.flashtix.controller;

import com.flashtix.cache.FlashTixCacheService;
import com.flashtix.messaging.BookingEventConsumer;
import com.flashtix.messaging.BookingEventPublisher;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class HealthController {

    private final JdbcTemplate jdbc;
    private final FlashTixCacheService cacheService;
    private final BookingEventPublisher eventPublisher;
    private final BookingEventConsumer eventConsumer;

    public HealthController(
            JdbcTemplate jdbc,
            FlashTixCacheService cacheService,
            BookingEventPublisher eventPublisher,
            BookingEventConsumer eventConsumer) {
        this.jdbc = jdbc;
        this.cacheService = cacheService;
        this.eventPublisher = eventPublisher;
        this.eventConsumer = eventConsumer;
    }

    @GetMapping("/health")
    public Map<String, Object> getHealth() {
        String dbStatus;
        try {
            Integer ok = jdbc.queryForObject("SELECT 1", Integer.class);
            dbStatus = (ok != null && ok == 1) ? "UP" : "DOWN";
        } catch (Exception ex) {
            dbStatus = "DOWN";
        }

        Map<String, Object> redisInfo = new LinkedHashMap<>();
        redisInfo.put("enabled", cacheService.isEnabled());
        redisInfo.put("status", cacheService.pingStatus());
        redisInfo.put("cacheHits", cacheService.getHits());
        redisInfo.put("cacheMisses", cacheService.getMisses());
        redisInfo.put("cacheEvictions", cacheService.getEvictions());

        Map<String, Object> kafkaInfo = new LinkedHashMap<>();
        kafkaInfo.put("enabled", eventPublisher.isEnabled());
        kafkaInfo.put("publishedEvents", eventPublisher.getPublishedCount());
        kafkaInfo.put("failedEvents", eventPublisher.getFailedCount());
        kafkaInfo.put("lastPublishedType", eventPublisher.getLastPublishedType());
        kafkaInfo.put("consumedEvents", eventConsumer.getConsumedCount());
        kafkaInfo.put("lastConsumedType", eventConsumer.getLastConsumedType());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("application", "FlashTix");
        body.put("status", "UP".equals(dbStatus) ? "UP" : "DEGRADED");
        body.put("database", dbStatus);
        body.put("redis", redisInfo);
        body.put("kafka", kafkaInfo);
        body.put("message", "Backend is running successfully");
        return body;
    }
}
