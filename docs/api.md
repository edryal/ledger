# API

All endpoints are under `/v1`. JSON uses `snake_case`. Endpoints marked
*(planned)* don't exist yet.

## Money

Money is always an object with the amount in minor units:

```json
{ "value": 2599, "currency": "EUR" }
```

That's 25.99 EUR. In requests, `value` must be positive. The operation decides
which way the money moves.

## Endpoints

| Method | Path | What it does | Idempotency key |
|---|---|---|---|
| `POST` | `/v1/accounts` | open an account | - |
| `GET` | `/v1/accounts/{id}` | account with its balance | - |
| `GET` | `/v1/accounts/{id}/postings` | statement, newest first, paginated | - |
| `GET` | `/v1/journal-entries` | the whole journal, newest first, paginated | - |
| `GET` | `/v1/journal-entries/{id}` | one entry with all its postings | - |
| `GET` | `/v1/system-accounts` | the platform's cash, holds and fees accounts with balances | - |
| `POST` | `/v1/deposits` | money comes in | required |
| `POST` | `/v1/withdrawals` | money goes out | required |
| `POST` | `/v1/transfers` | money moves between two accounts | required |
| `GET` | `/v1/transfers/{id}` | a deposit, withdrawal or transfer | - |
| `POST` | `/v1/merchants` | create a merchant, returns its API key once | - |
| `GET` | `/v1/merchants/{id}` | a merchant, without its API key | - |
| `POST` | `/v1/payments` | authorize a payment | required |
| `GET` | `/v1/payments/{id}` | one of the merchant's payments | - |
| `POST` | `/v1/payments/{id}/capture` | pay the merchant | required |
| `POST` | `/v1/payments/{id}/void` | cancel and give the money back | required |
| `POST` | `/v1/payments/{id}/refunds` | refund all or part | required |
| `GET` | `/v1/payments/{id}/refunds` | the payment's refunds, oldest first | - |
| `PUT` | `/v1/webhook-endpoint` *(planned)* | set the merchant's webhook URL | - |

Payment endpoints need the merchant's API key, see
[Authentication](#authentication). The others are open for now.

## Examples

### Open an account

```http
POST /v1/accounts
Content-Type: application/json

{"type": "CUSTOMER_WALLET", "currency": "EUR", "owner_id": "6f1c2a9e-1b7d-4c55-9c1e-2f3d4b5a6c7d"}
```

```http
HTTP/1.1 201 Created
Location: /v1/accounts/ff97d58c-6b06-4503-bf0d-2006ef48b27f

{"id": "ff97d58c-6b06-4503-bf0d-2006ef48b27f", "balance": {"value": 0, "currency": "EUR"}}
```

`type` is `CUSTOMER_WALLET` or `MERCHANT_BALANCE`.

### Transfer

```http
POST /v1/transfers
Content-Type: application/json
Idempotency-Key: 6f1c2a9e-1b7d-4c55-9c1e-2f3d4b5a6c7d

{
  "source_account_id": "ff97d58c-...",
  "destination_account_id": "8dd0a4a0-...",
  "amount": {"value": 2500, "currency": "EUR"},
  "description": "Dinner"
}
```

```http
HTTP/1.1 201 Created
Location: /v1/transfers/d85a3f44-...

{
  "id": "d85a3f44-...",
  "kind": "TRANSFER",
  "source_account_id": "ff97d58c-...",
  "destination_account_id": "8dd0a4a0-...",
  "amount": {"value": 2500, "currency": "EUR"},
  "description": "Dinner",
  "journal_entry_id": "0193a1c4-...",
  "created_at": "2026-11-24T15:21:07.412345Z"
}
```

Deposits take `account_id` instead of the two account fields, and so do
withdrawals. Their responses leave out the missing side.

### Create a merchant

```http
POST /v1/merchants
Content-Type: application/json

{"name": "Coffee Shop", "currency": "EUR", "fee_basis_points": 140, "fee_fixed": 25}
```

```http
HTTP/1.1 201 Created
Location: /v1/merchants/5c0e2f1a-...

{
  "id": "5c0e2f1a-...",
  "name": "Coffee Shop",
  "currency": "EUR",
  "balance_account_id": "a41d7c09-...",
  "fee_basis_points": 140,
  "fee_fixed": 25,
  "created_at": "2026-12-01T16:45:10.123456Z",
  "api_key": "sk_test_3q2-7wEe..."
}
```

- The fee is `fee_basis_points` hundredths of a percent plus `fee_fixed` minor
  units, both in the merchant's currency. `140` and `25` mean 1.4% + 0.25 EUR.
- `fee_basis_points` is 0 to 10000, `fee_fixed` is 0 or more.
- Creating a merchant also opens its balance account, where captured payments
  will be paid in.
- `api_key` is only in this response. Only a hash is stored, so it can't be
  shown again.

### Authorize a payment

The merchant charges a customer's wallet. The money moves into the platform's
holds account, where it waits for capture or void.

```http
POST /v1/payments
Content-Type: application/json
Authorization: Bearer sk_test_3q2-7wEe...
Idempotency-Key: order-1042

{
  "customer_account_id": "6bc2e353-...",
  "amount": {"value": 2599, "currency": "EUR"},
  "description": "Coffee beans"
}
```

```http
HTTP/1.1 201 Created
Location: /v1/payments/77d5e98c-...

{
  "id": "77d5e98c-...",
  "status": "AUTHORIZED",
  "merchant_id": "1688227c-...",
  "customer_account_id": "6bc2e353-...",
  "amount": {"value": 2599, "currency": "EUR"},
  "fee": {"value": 61, "currency": "EUR"},
  "net": {"value": 2538, "currency": "EUR"},
  "refunded": {"value": 0, "currency": "EUR"},
  "description": "Coffee beans",
  "created_at": "2026-12-05T08:23:30.971987Z",
  "expires_at": "2026-12-12T08:23:30.971987Z"
}
```

- `status` is `AUTHORIZED` if the customer had the money, or `DECLINED` if
  not. Both are `201 Created`: a decline is a valid answer, not an error. A
  declined payment moves no money but is saved, so it can be looked up.
- `fee` is calculated from the merchant's fee schedule and stored on the
  payment. `net` is what the merchant will receive: `amount - fee`.
- `amount` must be in the merchant's currency and more than the fee.
- `expires_at` is 7 days after `created_at`. From then on the payment can't be
  captured (`409 authorization-expired`), but it can still be voided. Within
  about a minute a background job expires it: the amount goes back to the
  customer and the status becomes `EXPIRED`.
- `description` is optional, up to 255 characters.

### Get a payment

```http
GET /v1/payments/77d5e98c-...
Authorization: Bearer sk_test_3q2-7wEe...
```

Returns the same body as the authorization. A merchant only sees its own
payments. Another merchant's payment is `404 not-found`, as if it didn't exist.
That also holds for capture, void and refunds.

### Capture or void

```http
POST /v1/payments/77d5e98c-.../capture
Authorization: Bearer sk_test_3q2-7wEe...
Idempotency-Key: capture-order-1042
```

```http
HTTP/1.1 200 OK

{"id": "77d5e98c-...", "status": "CAPTURED", "amount": {"value": 2599, "currency": "EUR"}, ...}
```

- **Capture** pays the merchant: the `net` goes to its balance account and the
  `fee` to the platform. Only the full amount can be captured.
- **Void** (`POST /v1/payments/{id}/void`) cancels the authorization and the
  amount goes back to the customer. The status becomes `VOIDED`.
- Both need an `AUTHORIZED` payment, otherwise `409 invalid-state-transition`.
- Capture must happen before `expires_at`, otherwise `409 authorization-expired`.
- Neither has a body. The response is the payment, like `GET`.

### Refund

```http
POST /v1/payments/77d5e98c-.../refunds
Content-Type: application/json
Authorization: Bearer sk_test_3q2-7wEe...
Idempotency-Key: refund-order-1042-1

{"amount": {"value": 1000, "currency": "EUR"}}
```

```http
HTTP/1.1 201 Created

{
  "id": "fa25e000-...",
  "payment_id": "77d5e98c-...",
  "amount": {"value": 1000, "currency": "EUR"},
  "created_at": "2026-12-05T08:53:38.818523Z"
}
```

- The payment must be `CAPTURED` or `PARTIALLY_REFUNDED`. It becomes
  `PARTIALLY_REFUNDED`, or `REFUNDED` once the whole amount is back.
- Refunds add up to at most the payment's `amount`, otherwise
  `422 refund-exceeds-captured`. The payment's `refunded` shows the total so far.
- The money comes out of the merchant's balance and the fee is not returned.
  So a full refund needs the merchant to have the whole amount, not just the
  `net` it received. If not, `422 insufficient-funds`.
- `GET /v1/payments/{id}/refunds` lists them as `{"data": [...]}`, oldest first.

### Statement

```http
GET /v1/accounts/ff97d58c-.../postings?limit=2
```

```json
{
  "data": [
    {"posting_id": "...", "entry_id": "...", "reference": "transfer:d85a3f44-...",
     "description": "Dinner", "direction": "DEBIT",
     "amount": {"value": 2500, "currency": "EUR"}, "posted_at": "2026-11-24T15:21:07.412345Z"},
    {"posting_id": "...", "entry_id": "...", "reference": "transfer:4b1e...",
     "description": "Salary", "direction": "CREDIT",
     "amount": {"value": 10000, "currency": "EUR"}, "posted_at": "2026-11-24T15:20:51.100230Z"}
  ],
  "next_cursor": "MjAyNi0xMS0yNFQxNTo..."
}
```

- `limit` is 1 to 100, default 50.
- Pass `next_cursor` back as `?cursor=...` to get the next page. When it's
  missing, you've reached the end.
- Cursors are opaque. Don't build or change them yourself.

### Journal

```http
GET /v1/journal-entries?limit=1
```

```json
{
  "data": [
    {"id": "0193a1c4-...", "reference": "payment:77d5e98c-...:capture", "description": "Coffee beans",
     "posted_at": "2026-12-05T08:23:41.120345Z",
     "postings": [
       {"account_id": "...holds", "direction": "DEBIT", "amount": {"value": 2599, "currency": "EUR"}},
       {"account_id": "...coffee shop", "direction": "CREDIT", "amount": {"value": 2538, "currency": "EUR"}},
       {"account_id": "...fees", "direction": "CREDIT", "amount": {"value": 61, "currency": "EUR"}}
     ]}
  ],
  "next_cursor": "MjAyNi0xMi0wNVQwODoy..."
}
```

- Every entry in the ledger, newest first, each with all its postings, debits
  first. Each entry looks like `GET /v1/journal-entries/{id}`.
- Paged like a statement: `limit` 1 to 100, default 50, and `next_cursor`.

### System accounts

```http
GET /v1/system-accounts
```

```json
{
  "data": [
    {"account_id": "...", "code": "platform.cash.EUR", "account": "CASH", "balance": {"value": 100000, "currency": "EUR"}},
    {"account_id": "...", "code": "platform.fees.EUR", "account": "FEES", "balance": {"value": 61, "currency": "EUR"}},
    {"account_id": "...", "code": "platform.holds.EUR", "account": "HOLDS", "balance": {"value": 0, "currency": "EUR"}}
  ]
}
```

One per supported currency and kind (`CASH`, `HOLDS`, `FEES`), sorted by code.
The IDs are what postings in the journal refer to.

Both endpoints show the whole platform. They're open until operator
authentication exists *(planned, M5)*.

## Retries and idempotency keys

Requests that move money need an `Idempotency-Key` header (1 to 255
characters, a UUID works well).

| You send | You get |
|---|---|
| a new key | the request runs normally |
| the same key and the same body again | the first response again, with `Idempotent-Replayed: true` |
| the same key with a different body or endpoint | `422 idempotency-key-reused` |
| no key | `400 missing-idempotency-key` |

Failed requests aren't stored, so you can retry them with the same key. Keys
expire after 24 hours. For capture, void and refunds the endpoint includes the
payment ID, so a key already used on another payment is `422 idempotency-key-reused`.

For payments, keys are **per merchant**: two merchants can both send
`order-1`. All other endpoints share one key space until they get
authentication too. A `DECLINED` payment is a successful response, so a retry
with the same key returns the same decline. To try again, use a new key.

## Errors

Errors follow RFC 9457 Problem Details (`application/problem+json`):

```json
{
  "type": "/problems/insufficient-funds",
  "title": "Insufficient funds",
  "status": 422,
  "detail": "account ff97d58c-... has 75.00 EUR available, 500.00 EUR required"
}
```

| Status | Type | When |
|---|---|---|
| 400 | `missing-idempotency-key` | no or invalid `Idempotency-Key` |
| 400 | `invalid-cursor` | a `cursor` this API didn't produce |
| 400 | *(no type)* | invalid JSON, a missing field, a bad UUID, a value out of range |
| 401 | `unauthenticated` | payment request without a valid merchant API key |
| 404 | `not-found` | unknown account, entry, transfer, merchant or payment, or another merchant's payment |
| 409 | `duplicate-reference` | an entry with this reference was already posted |
| 409 | `invalid-state-transition` | the payment's status doesn't allow it, e.g. capturing a voided payment |
| 409 | `authorization-expired` | capturing a payment whose `expires_at` has passed |
| 409 | `concurrent-modification` | another request changed the payment at the same moment. Load it and try again. |
| 422 | `insufficient-funds` | not enough money, also a merchant balance that doesn't cover a refund |
| 422 | `currency-mismatch` | the amount's currency isn't the account's, or a payment isn't in the merchant's currency |
| 422 | `unsupported-currency` | no system accounts for this currency |
| 422 | `same-account` | transfer source and destination are the same |
| 422 | `amount-below-fee` | a payment amount not more than the merchant's fee |
| 422 | `refund-exceeds-captured` | refunds would add up to more than the payment's amount |
| 422 | `idempotency-key-reused` | key reused for a different request |

Planned: `403` once operator roles exist.

## Authentication

- **Merchants** send their API key on payment endpoints:
  `Authorization: Bearer sk_test_...`. A missing, unknown or revoked key gets
  `401 unauthenticated`. Today the payments controller checks the key itself.
  In M5 this moves into Spring Security *(planned)*.
- **Operators** (back office) *(planned)*: OAuth2 JWTs from Keycloak, with
  roles. Until then, the other endpoints are open.

## Webhooks *(planned)*

The app already publishes an event for every payment change (see
[architecture](architecture.md#payment-events)). Sending them to the
merchant's URL is planned:

- `payment.authorized`, `payment.declined`, `payment.captured`,
  `payment.voided`, `payment.expired`, `payment.refunded`

```http
POST https://merchant.example/hooks
Content-Type: application/json
Ledger-Signature: t=1764000000,v1=5f2b6c...

{
  "id": "0193a1d0-...",
  "type": "payment.captured",
  "created_at": "2026-11-24T15:30:00Z",
  "data": {
    "payment_id": "0193a1c9-...",
    "amount": {"value": 2599, "currency": "EUR"},
    "fee": {"value": 61, "currency": "EUR"},
    "net": {"value": 2538, "currency": "EUR"}
  }
}
```

- **Signature:** `v1 = hex(HMAC-SHA256(secret, t + "." + raw_body))`. Receivers
  recompute it, compare in constant time and reject timestamps older than
  5 minutes.
- **Delivery:** any `2xx` is success. Anything else is retried with exponential
  backoff and jitter (30s, 1m, 2m, 4m, ...) up to 10 times, about 8.5 hours.
  After that the delivery is marked `DEAD` and can be retried by hand.
- Delivery is at least once, so receivers should ignore an event `id` they've
  already seen.
