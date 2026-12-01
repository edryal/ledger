-- Card-style payments. Owned by the payments module and mapped with JPA.

CREATE TABLE payments (
    id                   UUID        NOT NULL PRIMARY KEY,
    merchant_id          UUID        NOT NULL,
    customer_account_id  UUID        NOT NULL,
    amount               BIGINT      NOT NULL,
    currency             CHAR(3)     NOT NULL,
    fee                  BIGINT      NOT NULL,
    refunded_amount      BIGINT      NOT NULL,
    description          TEXT,
    status               TEXT        NOT NULL,
    version              BIGINT      NOT NULL,
    created_at           TIMESTAMPTZ NOT NULL,
    expires_at           TIMESTAMPTZ NOT NULL,
    updated_at           TIMESTAMPTZ NOT NULL,

    CONSTRAINT payments_status_check CHECK (status IN
        ('AUTHORIZED', 'DECLINED', 'CAPTURED', 'VOIDED', 'EXPIRED', 'PARTIALLY_REFUNDED', 'REFUNDED')),

    CONSTRAINT payments_amount_positive CHECK (amount > 0),

    -- The merchant must receive something: the fee is always less than the amount.
    CONSTRAINT payments_fee_check CHECK (fee >= 0 AND fee < amount),

    CONSTRAINT payments_refunded_check CHECK (refunded_amount BETWEEN 0 AND amount)
);

CREATE INDEX payments_merchant_idx ON payments (merchant_id);

-- The expiry job looks for open authorizations whose time is up.
CREATE INDEX payments_expiry_idx ON payments (expires_at) WHERE status = 'AUTHORIZED';
