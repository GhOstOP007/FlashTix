-- ================================================
-- FlashTix V10: Unique QR Ticket Management
-- ================================================

CREATE TABLE tickets (

    id UUID PRIMARY KEY,

    reservation_id UUID NOT NULL,

    show_id BIGINT NOT NULL,

    show_seat_id BIGINT NOT NULL,

    user_id UUID NOT NULL,

    ticket_code VARCHAR(32) NOT NULL,

    qr_nonce VARCHAR(32) NOT NULL,

    qr_token_hash VARCHAR(64) NOT NULL,

    status VARCHAR(20) NOT NULL DEFAULT 'ISSUED',

    issued_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),

    checked_in_at TIMESTAMPTZ,

    checked_in_by UUID,

    CONSTRAINT fk_tickets_reservation_owner
        FOREIGN KEY (reservation_id, user_id)
        REFERENCES reservations (id, user_id),

    CONSTRAINT fk_tickets_reservation_show
        FOREIGN KEY (reservation_id, show_id)
        REFERENCES reservations (id, show_id),

    CONSTRAINT fk_tickets_reservation_seat
        FOREIGN KEY (reservation_id, show_seat_id)
        REFERENCES reservation_seats (reservation_id, show_seat_id),

    CONSTRAINT fk_tickets_show_seat
        FOREIGN KEY (show_seat_id, show_id)
        REFERENCES show_seats (id, show_id),

    CONSTRAINT fk_tickets_checked_in_by
        FOREIGN KEY (checked_in_by)
        REFERENCES users (id),

    CONSTRAINT uq_tickets_reservation_seat
        UNIQUE (reservation_id, show_seat_id),

    CONSTRAINT uq_tickets_code
        UNIQUE (ticket_code),

    CONSTRAINT uq_tickets_qr_hash
        UNIQUE (qr_token_hash),

    CONSTRAINT chk_tickets_status
        CHECK (
            status IN (
                'ISSUED',
                'USED',
                'CANCELLED'
            )
        ),

    CONSTRAINT chk_tickets_qr_hash
        CHECK (qr_token_hash ~ '^[0-9a-f]{64}$'),

    CONSTRAINT chk_tickets_qr_nonce
        CHECK (qr_nonce ~ '^[0-9a-f]{32}$'),

    CONSTRAINT chk_tickets_checkin_state
        CHECK (
            (status = 'USED' AND checked_in_at IS NOT NULL)
            OR
            (status <> 'USED' AND checked_in_at IS NULL)
        )
);

CREATE INDEX idx_tickets_user
ON tickets (user_id, issued_at DESC, id);

CREATE INDEX idx_tickets_reservation
ON tickets (reservation_id, show_seat_id);

CREATE INDEX idx_tickets_show
ON tickets (show_id, status);
