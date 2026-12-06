package com.flashtix.entity;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "events")
public class Event {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 200)
    private String title;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(nullable = false, length = 50)
    private String category;

    @Column(name = "start_time", nullable = false)
    private Instant startTime;

    @Column(name = "venue_name", nullable = false)
    private String venueName;

    @Column(nullable = false)
    private String city;

    @Column(name = "poster_url", columnDefinition = "TEXT")
    private String posterUrl;

    @Column(nullable = false)
    private boolean active = true;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Event() {
        // Required by JPA
    }

    public Event(
            String title,
            String description,
            String category,
            Instant startTime,
            String venueName,
            String city) {
        this(title, description, category, startTime, venueName, city, null, true);
    }

    public Event(
            String title,
            String description,
            String category,
            Instant startTime,
            String venueName,
            String city,
            String posterUrl,
            boolean active) {
        this.title = title;
        this.description = description;
        this.category = category;
        this.startTime = startTime;
        this.venueName = venueName;
        this.city = city;
        this.posterUrl = posterUrl;
        this.active = active;
    }

    @PrePersist
    protected void onCreate() {
        createdAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public String getTitle() {
        return title;
    }

    public String getDescription() {
        return description;
    }

    public String getCategory() {
        return category;
    }

    public Instant getStartTime() {
        return startTime;
    }

    public String getVenueName() {
        return venueName;
    }

    public String getCity() {
        return city;
    }

    public String getPosterUrl() {
        return posterUrl;
    }

    public boolean isActive() {
        return active;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void updateDetails(
            String title,
            String description,
            String category,
            Instant startTime,
            String venueName,
            String city,
            String posterUrl,
            boolean active) {
        this.title = title;
        this.description = description;
        this.category = category;
        this.startTime = startTime;
        this.venueName = venueName;
        this.city = city;
        this.posterUrl = posterUrl;
        this.active = active;
    }

    public void setActive(boolean active) {
        this.active = active;
    }
}
