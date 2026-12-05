-- Refunds of captured payments. Owned by the payments module and mapped with JPA as part of Payment.

CREATE TABLE payment_refunds (
    id          UUID        NOT NULL PRIMARY KEY,
    payment_id  UUID        NOT NULL REFERENCES payments (id),
    -- 1 for the first refund of a payment, 2 for the second, ... Used in the ledger reference
    -- payment:<id>:refund:<number>, which is unique, so the ledger already refuses a number used twice.
    number      INT         NOT NULL,
    amount      BIGINT      NOT NULL,
    currency    CHAR(3)     NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL,

    CONSTRAINT payment_refunds_amount_positive CHECK (amount > 0),

    CONSTRAINT payment_refunds_number_positive CHECK (number > 0)
);

CREATE INDEX payment_refunds_payment_idx ON payment_refunds (payment_id);
