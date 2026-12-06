-- =====================================================
-- FlashTix V12: Admin Event Posters & Activation State
-- =====================================================

ALTER TABLE events
    ADD COLUMN poster_url TEXT,
    ADD COLUMN active BOOLEAN NOT NULL DEFAULT TRUE;

CREATE INDEX idx_events_active_start
ON events (active, start_time);
