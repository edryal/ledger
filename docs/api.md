# API

JSON is `snake_case`. Money is `{"value": 2599, "currency": "EUR"}`, the amount
in minor units (25.99 EUR). Request amounts must be positive. Requests with a
body send `Content-Type: application/json`.

## Endpoints

| Method | Path | | Idempotency key |
|---|---|---|---|
| `POST` | `/v1/accounts` | open an account | |
| `GET` | `/v1/accounts/{id}` | account with balance | |
| `GET` | `/v1/accounts/{id}/postings` | statement, newest first, paged | |
| `GET` | `/v1/journal-entries` | the whole journal, newest first, paged | |
| `GET` | `/v1/journal-entries/{id}` | one entry with its postings | |
| `GET` | `/v1/system-accounts` | platform cash, holds and fees with balances | |
| `POST` | `/v1/deposits` | money comes in | required |
| `POST` | `/v1/withdrawals` | money goes out | required |
| `POST` | `/v1/transfers` | money moves between two accounts | required |
| `GET` | `/v1/transfers/{id}` | a deposit, withdrawal or transfer | |
| `POST` | `/v1/merchants` | create a merchant, returns its API key once | |
| `GET` | `/v1/merchants/{id}` | a merchant | |
| `POST` | `/v1/payments` | authorize a payment | required |
| `GET` | `/v1/payments/{id}` | a payment | |
| `POST` | `/v1/payments/{id}/capture` | pay the merchant | required |
| `POST` | `/v1/payments/{id}/void` | cancel, money goes back | required |
| `POST` | `/v1/payments/{id}/refunds` | refund all or part | required |
| `GET` | `/v1/payments/{id}/refunds` | refunds, oldest first | |
| `PUT` | `/v1/webhook-endpoint` | set the webhook URL, returns the secret | |
| `GET` | `/v1/webhook-endpoint` | the webhook URL and secret | |
| `DELETE` | `/v1/webhook-endpoint` | stop webhooks | |

Payment and webhook endpoints need `Authorization: Bearer sk_test_...` with the
merchant's API key, otherwise `401 unauthenticated`. A merchant only sees its own payments,
others are `404`. All other endpoints are open until M5 *(planned)*.

## Accounts and transfers

```http
POST /v1/accounts

{"type": "CUSTOMER_WALLET", "currency": "EUR", "owner_id": "6f1c2a9e-..."}
```

```http
201 Created
Location: /v1/accounts/ff97d58c-...

{"id": "ff97d58c-...", "balance": {"value": 0, "currency": "EUR"}}
```

`type` is `CUSTOMER_WALLET` or `MERCHANT_BALANCE`.

```http
POST /v1/transfers
Idempotency-Key: 6f1c2a9e-1b7d-4c55-9c1e-2f3d4b5a6c7d

{
  "source_account_id": "ff97d58c-...",
  "destination_account_id": "8dd0a4a0-...",
  "amount": {"value": 2500, "currency": "EUR"},
  "description": "Dinner"
}
```

```http
201 Created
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

Deposits and withdrawals take `account_id` instead of the two account fields.

## Merchants

```http
POST /v1/merchants

{"name": "Coffee Shop", "currency": "EUR", "fee_basis_points": 140, "fee_fixed": 25}
```

```http
201 Created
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

- Fee `140` and `25` means 1.4% + 0.25 EUR. `fee_basis_points` is 0 to 10000.
- `api_key` is only in this response. It can't be shown again.

## Payments

```http
POST /v1/payments
Authorization: Bearer sk_test_3q2-7wEe...
Idempotency-Key: order-1042

{
  "customer_account_id": "6bc2e353-...",
  "amount": {"value": 2599, "currency": "EUR"},
  "description": "Coffee beans"
}
```

```http
201 Created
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

- `status` is `AUTHORIZED`, or `DECLINED` if the customer can't pay. Both are
  `201`.
- `net` is `amount - fee`, what the merchant receives on capture.
- After `expires_at` (7 days) a job expires the payment and the money goes
  back.
- `description` is optional, up to 255 characters.
- `GET /v1/payments/{id}` returns the same body.

**Capture and void** have no body and return the payment:

```http
POST /v1/payments/77d5e98c-.../capture
Authorization: Bearer sk_test_3q2-7wEe...
Idempotency-Key: capture-order-1042
```

**Refund:**

```http
POST /v1/payments/77d5e98c-.../refunds
Authorization: Bearer sk_test_3q2-7wEe...
Idempotency-Key: refund-order-1042-1

{"amount": {"value": 1000, "currency": "EUR"}}
```

```http
201 Created

{
  "id": "fa25e000-...",
  "payment_id": "77d5e98c-...",
  "amount": {"value": 1000, "currency": "EUR"},
  "created_at": "2026-12-05T08:53:38.818523Z"
}
```

Which states allow what, and what each step books: [rules.md](rules.md#payments).

## Statements and the journal

```http
GET /v1/accounts/ff97d58c-.../postings?limit=2
```

```json
{
  "data": [
    {"posting_id": "...", "entry_id": "...", "reference": "transfer:d85a3f44-...",
     "description": "Dinner", "direction": "DEBIT",
     "amount": {"value": 2500, "currency": "EUR"}, "posted_at": "2026-11-24T15:21:07.412345Z"}
  ],
  "next_cursor": "MjAyNi0xMS0yNFQxNTo..."
}
```

```http
GET /v1/journal-entries?limit=1
```

```json
{
  "data": [
    {"id": "0193a1c4-...", "reference": "payment:77d5e98c-...:capture", "description": "Coffee beans",
     "posted_at": "2026-12-05T08:23:41.120345Z",
     "postings": [
       {"account_id": "...", "direction": "DEBIT", "amount": {"value": 2599, "currency": "EUR"}},
       {"account_id": "...", "direction": "CREDIT", "amount": {"value": 2538, "currency": "EUR"}},
       {"account_id": "...", "direction": "CREDIT", "amount": {"value": 61, "currency": "EUR"}}
     ]}
  ],
  "next_cursor": "MjAyNi0xMi0wNVQwODoy..."
}
```

- `limit` is 1 to 100, default 50.
- Pass `next_cursor` back as `?cursor=...`. No `next_cursor` means the last
  page. Cursors are opaque.
- Journal postings list debits first.

`GET /v1/system-accounts` returns one account per currency and kind, sorted by
code:

```json
{"data": [{"account_id": "...", "code": "platform.cash.EUR", "account": "CASH", "balance": {"value": 100000, "currency": "EUR"}}]}
```

## Idempotency keys

| You send | You get |
|---|---|
| a new key | the request runs |
| the same key and body again | the first response, with `Idempotent-Replayed: true` |
| the same key with another body or endpoint | `422 idempotency-key-reused` |
| no key | `400 missing-idempotency-key` |

- 1 to 255 characters. Kept 24 hours.
- Failed requests aren't stored, so retry them with the same key.
- Payment keys are per merchant. A `DECLINED` payment is stored, so trying
  again needs a new key.

## Errors

RFC 9457 Problem Details:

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
| 400 | `invalid-cursor` | a cursor this API didn't produce |
| 400 | *(none)* | invalid JSON, missing field, bad UUID, value out of range |
| 401 | `unauthenticated` | no valid merchant API key |
| 404 | `not-found` | unknown resource, or another merchant's payment |
| 409 | `duplicate-reference` | an entry with this reference exists |
| 409 | `invalid-state-transition` | the payment's status doesn't allow it |
| 409 | `authorization-expired` | capture after `expires_at` |
| 409 | `concurrent-modification` | another request changed the payment at the same moment |
| 422 | `insufficient-funds` | not enough money, also for a refund from the merchant |
| 422 | `currency-mismatch` | wrong currency for the account or merchant |
| 422 | `unsupported-currency` | no system accounts for this currency |
| 422 | `account-not-allowed` | a system account, or a merchant balance as a payment's customer |
| 422 | `same-account` | transfer to the same account |
| 422 | `amount-below-fee` | payment amount not above the fee |
| 422 | `refund-exceeds-captured` | refunds above the payment's amount |
| 422 | `idempotency-key-reused` | key reused for a different request |
| 422 | `invalid-webhook-url` | not `https`, a private address, or a host that doesn't resolve |

## Webhooks

```http
PUT /v1/webhook-endpoint
Authorization: Bearer sk_test_3q2-7wEe...

{"url": "https://shop.example/hooks"}
```

```http
200 OK

{
  "url": "https://shop.example/hooks",
  "secret": "whsec_Jx3...",
  "created_at": "2026-12-06T10:00:00.123456Z",
  "updated_at": "2026-12-06T10:00:00.123456Z"
}
```

- One endpoint per merchant. `PUT` again changes the URL and keeps the secret.
- The URL must be `https` on a public address, else `422 invalid-webhook-url`.
- `DELETE` removes it. Creating it again gives a new secret.

Sending events *(planned, M4)*: `payment.authorized`, `.declined`, `.captured`,
`.voided`, `.expired` and `.refunded`, signed with `Ledger-Signature`, retried
with backoff, then marked `DEAD`.
