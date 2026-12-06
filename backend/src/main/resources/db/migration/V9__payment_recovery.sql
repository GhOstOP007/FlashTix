-- =====================================================
-- FlashTix V9: Durable Webhook & Payment Recovery
-- =====================================================

-- 1. Durable webhook processing state and retry tracking
ALTER TABLE payment_webhook_events
    ADD COLUMN payload_json TEXT,
    ADD COLUMN provider_order_id VARCHAR(160),
    ADD COLUMN provider_payment_id VARCHAR(160),
    ADD COLUMN attempt_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    ADD COLUMN last_error TEXT,
    ADD COLUMN updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW();

ALTER TABLE payment_webhook_events
    ADD CONSTRAINT chk_payment_webhook_attempt_count
        CHECK (attempt_count >= 0);

CREATE INDEX idx_payment_webhook_retry
ON payment_webhook_events (
    processing_status,
    next_attempt_at,
    received_at
)
WHERE processing_status = 'RECEIVED';

CREATE INDEX idx_payment_webhook_provider_order
ON payment_webhook_events (
    provider,
    provider_order_id
)
WHERE provider_order_id IS NOT NULL;


-- 2. Scheduled payment order reconciliation backoff tracking
ALTER TABLE payment_orders
    ADD COLUMN reconciliation_attempts INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN last_reconciled_at TIMESTAMPTZ,
    ADD COLUMN next_reconcile_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    ADD COLUMN last_reconciliation_error TEXT;

ALTER TABLE payment_orders
    ADD CONSTRAINT chk_payment_order_reconcile_attempts
        CHECK (reconciliation_attempts >= 0);

CREATE INDEX idx_payment_orders_reconcile
ON payment_orders (
    status,
    next_reconcile_at,
    created_at
)
WHERE provider = 'RAZORPAY'
  AND status IN ('CREATED', 'PENDING');
