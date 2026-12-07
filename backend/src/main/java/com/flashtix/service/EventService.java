
package com.flashtix.service;

import com.flashtix.cache.FlashTixCacheService;
import com.flashtix.dto.CreateEventRequest;
import com.flashtix.dto.EventResponse;
import com.flashtix.entity.Event;
import com.flashtix.repository.EventRepository;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;

@Service
public class EventService {

    private final EventRepository repository;
    private final FlashTixCacheService cacheService;

    public EventService(
            EventRepository repository,
            FlashTixCacheService cacheService) {
        this.repository = repository;
        this.cacheService = cacheService;
    }

    @Transactional
    public EventResponse createEvent(
            CreateEventRequest request) {

        Event event = new Event(
            request.title(),
            request.description(),
            request.category(),
            request.startTime(),
            request.venueName(),
            request.city()
        );

        Event saved = repository.saveAndFlush(event);
        cacheService.evictUpcomingEventsAfterCommit();
        return toResponse(saved);
    }

    @Transactional(readOnly = true)
    public List<EventResponse> getUpcomingEvents() {

        var cached = cacheService.getUpcomingEvents();
        if (cached.isPresent()) {
            return cached.get();
        }

        List<EventResponse> events = repository
            .findByActiveTrueAndStartTimeAfterOrderByStartTimeAsc(
                Instant.now()
            )
            .stream()
            .map(this::toResponse)
            .toList();

        cacheService.putUpcomingEvents(events);
        return events;
    }

    @Transactional(readOnly = true)
    public EventResponse getEvent(Long id) {

        var cached = cacheService.getEvent(id);
        if (cached.isPresent()) {
            return cached.get();
        }

        Event event = repository.findById(id)
            .orElseThrow(() ->
                new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Event not found"
                )
            );

        EventResponse response = toResponse(event);
        cacheService.putEvent(response);
        return response;
    }

    private EventResponse toResponse(Event event) {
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
            event.getCreatedAt()
        );
    }
}
