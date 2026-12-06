-- =====================================================
-- FlashTix V11: Staff Roles & Venue Check-in Assignments
-- =====================================================

ALTER TABLE users
    DROP CONSTRAINT chk_user_role;

ALTER TABLE users
    ADD CONSTRAINT chk_user_role
        CHECK (role IN ('USER', 'STAFF', 'ADMIN'));

CREATE TABLE staff_venue_assignments (

    id UUID PRIMARY KEY,

    user_id UUID NOT NULL,

    venue_id BIGINT NOT NULL,

    event_id BIGINT,

    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),

    CONSTRAINT fk_staff_assignment_user
        FOREIGN KEY (user_id)
        REFERENCES users (id),

    CONSTRAINT fk_staff_assignment_venue
        FOREIGN KEY (venue_id)
        REFERENCES venues (id),

    CONSTRAINT fk_staff_assignment_event
        FOREIGN KEY (event_id)
        REFERENCES events (id),

    CONSTRAINT uq_staff_venue_event
        UNIQUE NULLS NOT DISTINCT (user_id, venue_id, event_id)
);

CREATE INDEX idx_staff_assignments_user
ON staff_venue_assignments (user_id, venue_id);
