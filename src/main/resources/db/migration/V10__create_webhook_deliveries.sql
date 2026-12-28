-- Webhooks waiting to be sent, and what happened to them. Owned by the webhooks module.
-- A row is written when a payment event arrives, and the dispatcher sends it (an outbox).

CREATE TABLE webhook_deliveries (
    id               UUID        NOT NULL PRIMARY KEY,
    merchant_id      UUID        NOT NULL,
    -- One delivery per event, e.g. payment:<id>:captured. Stops a repeated event from being sent twice.
    event_key        TEXT        NOT NULL,
    event_type       TEXT        NOT NULL,
    -- The exact JSON body that is sent, the same on every attempt.
    payload          TEXT        NOT NULL,
    status           TEXT        NOT NULL,
    attempts         INT         NOT NULL DEFAULT 0,
    next_attempt_at  TIMESTAMPTZ NOT NULL,
    last_attempt_at  TIMESTAMPTZ,
    last_error       TEXT,
    created_at       TIMESTAMPTZ NOT NULL,
    delivered_at     TIMESTAMPTZ,

    CONSTRAINT webhook_deliveries_event_key_key UNIQUE (event_key),

    CONSTRAINT webhook_deliveries_status_check CHECK (status IN ('PENDING', 'DELIVERED', 'DEAD', 'CANCELLED')),

    CONSTRAINT webhook_deliveries_attempts_check CHECK (attempts >= 0)
);

-- The dispatcher's query: pending deliveries that are due, oldest first. Stays small however many were sent.
CREATE INDEX webhook_deliveries_due_idx ON webhook_deliveries (next_attempt_at) WHERE status = 'PENDING';

-- A merchant's deliveries, newest first.
CREATE INDEX webhook_deliveries_merchant_idx ON webhook_deliveries (merchant_id, created_at DESC);
