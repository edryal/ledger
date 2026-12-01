-- Merchants and their API keys. Owned by the merchants module.

CREATE TABLE merchants (
    id                  UUID        NOT NULL PRIMARY KEY,
    name                TEXT        NOT NULL,
    currency            CHAR(3)     NOT NULL,
    balance_account_id  UUID        NOT NULL,
    fee_basis_points    INT         NOT NULL,
    fee_fixed           BIGINT      NOT NULL,
    created_at          TIMESTAMPTZ NOT NULL,

    CONSTRAINT merchants_balance_account_key UNIQUE (balance_account_id),

    -- 0 to 100 percent, in hundredths of a percent: 140 = 1.4%.
    CONSTRAINT merchants_fee_basis_points_check CHECK (fee_basis_points BETWEEN 0 AND 10000),

    CONSTRAINT merchants_fee_fixed_check CHECK (fee_fixed >= 0)
);

-- Only a hash of each key is stored. The key itself is shown once, when it's created.
CREATE TABLE api_keys (
    id           UUID        NOT NULL PRIMARY KEY,
    merchant_id  UUID        NOT NULL REFERENCES merchants (id),
    key_hash     BYTEA       NOT NULL,
    key_prefix   TEXT        NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL,
    revoked_at   TIMESTAMPTZ,

    CONSTRAINT api_keys_key_hash_key UNIQUE (key_hash)
);

CREATE INDEX api_keys_merchant_idx ON api_keys (merchant_id);
