-- Where each merchant receives webhooks. Owned by the webhooks module.

CREATE TABLE webhook_endpoints (
    merchant_id  UUID        NOT NULL PRIMARY KEY,
    url          TEXT        NOT NULL,
    -- Plaintext, because signing needs it. Unlike API keys it can't be stored as a hash.
    secret       TEXT        NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL,
    updated_at   TIMESTAMPTZ NOT NULL
);
