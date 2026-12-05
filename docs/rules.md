# Rules

The exact rules the ledger follows. Rules marked *(planned)* apply once that
part is built.

## Money

- Amounts are a **`long` count of minor units** (cents) plus an **ISO 4217
  currency**: `2599 EUR` means 25.99 EUR. Never `double` or `float`.
- The number of decimals comes from the currency: EUR and RON have 2, JPY has 0.
- A currency is **supported** if the platform has system accounts for it, which
  a migration creates. Today that's EUR, USD and RON. Anything else is refused
  with `422 unsupported-currency`.
- Amounts in different currencies are never added or compared. There is no
  currency conversion.
- Overflow throws instead of wrapping around.
- Rounding only happens when calculating fees: `HALF_EVEN` to the currency's
  minor unit, computed with `BigDecimal`.

## Ledger

1. An entry has **at least two postings**.
2. Every posting amount is **positive**. The direction says which way the money
   moves.
3. For each currency in an entry, **debits equal credits**.
4. A posting's currency must be its account's currency, otherwise
   `422 currency-mismatch`.
5. Entries and postings are **never changed or deleted**. Database triggers
   refuse `UPDATE`, `DELETE` and `TRUNCATE`. Mistakes are fixed with a new
   reversal entry.
6. Every entry has a unique **reference**, such as `transfer:<id>`. Posting the
   same reference twice is refused, so a business event can't be booked twice.
7. Customer and merchant accounts can't go **below zero**. An entry that would
   cause that is refused as a whole, and nothing is written.

The application checks rules 1 to 7. The database checks 2, 4, 5, 6 and 7 again
on its own, as a safety net.

## Transfers

- A **deposit** books Dr platform cash, Cr the account.
- A **withdrawal** books Dr the account, Cr platform cash.
- A **transfer** books Dr the source, Cr the destination. Source and destination
  must differ.
- A transfer is only saved once its entry is posted. A refused transfer leaves
  nothing behind.

## Idempotency

- `POST /v1/deposits`, `/v1/withdrawals`, `/v1/transfers` and `/v1/payments`
  require an `Idempotency-Key` header of 1 to 255 characters.
- Keys are unique per client. For payments the client is the merchant, so two
  merchants can use the same key. Deposits, withdrawals and transfers have no
  authentication yet, so their requests all count as one client.
- The same key with the same request returns the stored response with an extra
  `Idempotent-Replayed: true` header.
- The same key with a different request, or on a different endpoint, gets
  `422 idempotency-key-reused`.
- Only successful requests are stored. A failed request, such as one with
  insufficient funds, leaves no key, so a retry runs again.
- A `DECLINED` payment is a successful response (`201`), so it is stored. A
  retry with the same key returns the same decline, even if the customer has
  the money by then. Trying again needs a new key.
- Keys are deleted 24 hours after they were created.

## Payments

- Every payment request carries the merchant's API key. Without a valid one
  it's refused with `401 unauthenticated`.
- A merchant takes payments in **one currency**, its own. A payment in another
  currency is refused with `422 currency-mismatch`.
- Fee = `percentage x amount`, rounded `HALF_EVEN`, `+ fixed`, from the
  merchant's fee schedule. It's calculated and **stored when the payment is
  authorized**, so changing the schedule later never affects existing payments.
- The amount must be **more than the fee**, so the merchant always receives
  something. Otherwise `422 amount-below-fee`. The `payments` table checks
  this again (`fee < amount`).
- **Authorize** books Dr customer, Cr `platform.holds`, with the reference
  `payment:<id>:authorize`. The money leaves the customer's balance but doesn't
  reach the merchant yet.
- If the customer can't afford it, nothing is posted and the payment is saved
  as `DECLINED`, in the same transaction.
- A merchant can only see its own payments. Another merchant's payment is
  `404`, so its existence isn't revealed.
- Each holds account must always equal the total of the `AUTHORIZED` payments
  in its currency. `/actuator/health/payments` checks this.
- **Capture** books Dr holds the amount, Cr merchant balance the net, Cr
  `platform.fees` the fee, with the reference `payment:<id>:capture`. A zero
  fee gets no posting. Only full captures.
- **Void** books Dr holds, Cr customer, with the reference `payment:<id>:void`.
- Capture and void need an `AUTHORIZED` payment, refunds a `CAPTURED` or
  `PARTIALLY_REFUNDED` one. Anything else is `409 invalid-state-transition`.
- **Refund** books Dr merchant balance, Cr customer, with the reference
  `payment:<id>:refund:<n>`, where `n` counts the payment's refunds from 1.
- Refunds can be partial, but their total can never exceed the amount
  (`422 refund-exceeds-captured`). They must be in the payment's currency.
- Refunds don't return the fee. The merchant pays it, so a full refund needs
  the whole amount in the merchant's balance. Otherwise
  `422 insufficient-funds` and nothing changes.
- Two changes to the same payment at the same time: one wins, the other gets a
  `409`. Only one of them ever moves money.

- Authorizations not captured within **7 days** (`expires_at`) expire. A job
  checks every minute and books Dr holds, Cr customer, with the reference
  `payment:<id>:expire`. The status becomes `EXPIRED`.
- From `expires_at` on, capture is refused with `409 authorization-expired`,
  even before the job has run. Void still works, it gives the money back just
  like expiring.
- If a merchant voids while the job expires the same payment, only one of them
  happens and the money goes back once.

## Payment events

- Every successful change publishes exactly one event:
  `PaymentEvent.Authorized`, `Declined`, `Captured`, `Voided`, `Expired` or
  `Refunded`.
- The event is published in the same transaction as the change. If the
  request fails, it isn't published, even if the payment was already changed
  in memory.
- An idempotent replay returns the stored response and publishes nothing.
- An event's `occurredAt` is the same instant the payment or refund stores.

## Time and identifiers

- All timestamps are UTC: `Instant` in Java, `timestamptz` in PostgreSQL, ISO
  8601 with `Z` in JSON.
- Timestamps are stored to the microsecond, which is what PostgreSQL keeps.
- IDs are random UUIDs, created in Java so an object has its ID before it's
  saved. They're unguessable, so they're safe in URLs. Sorting always uses
  timestamps, never IDs.
- In Java, IDs are typed records (`AccountId`, `TransferId`, ...), never a bare
  `UUID` or `String`.
