-- =====================================================
-- FlashTix V13: Transactional Email Outbox & Reliability
-- =====================================================

CREATE TABLE email_outbox (

    id UUID PRIMARY KEY,

    dedup_key VARCHAR(160) NOT NULL,

    notification_type VARCHAR(40) NOT NULL,

    user_id UUID NOT NULL,

    recipient_email VARCHAR(255) NOT NULL,

    subject VARCHAR(255) NOT NULL,

    body_html TEXT NOT NULL,

    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',

    attempt_count INTEGER NOT NULL DEFAULT 0,

    max_attempts INTEGER NOT NULL DEFAULT 5,

    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),

    last_error TEXT,

    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),

    sent_at TIMESTAMPTZ,

    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),

    CONSTRAINT fk_email_outbox_user
        FOREIGN KEY (user_id)
        REFERENCES users (id),

    CONSTRAINT uq_email_outbox_dedup
        UNIQUE (dedup_key),

    CONSTRAINT chk_email_outbox_status
        CHECK (status IN ('PENDING', 'SENT', 'FAILED')),

    CONSTRAINT chk_email_outbox_attempts
        CHECK (attempt_count >= 0 AND max_attempts > 0),

    CONSTRAINT chk_email_outbox_sent_state
        CHECK (
            (status = 'SENT' AND sent_at IS NOT NULL)
            OR
            (status <> 'SENT' AND sent_at IS NULL)
        )
);

CREATE INDEX idx_email_outbox_pending
ON email_outbox (status, next_attempt_at, created_at)
WHERE status = 'PENDING';
