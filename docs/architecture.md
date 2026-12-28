# Architecture

## Modules

One deployable, split into Spring Modulith modules. `ModularityTests` fails the
build if a module uses another module's internals.

```mermaid
flowchart LR
    transfers --> bookkeeping
    payments --> bookkeeping
    payments --> merchants
    webhooks --> payments
    webhooks --> merchants
    webhooks --> common
    merchants --> bookkeeping
    bookkeeping --> common
    transfers --> common
    merchants --> common
    payments --> common
    demo --> common
```

| Module | Responsibility |
|---|---|
| `common` | `Money`, JSON shapes for money, Problem Details, idempotency keys |
| `bookkeeping` | Accounts, entries, postings, balances, statements, integrity checks. Knows nothing about transfers or payments. |
| `transfers` | Deposits, withdrawals, transfers |
| `merchants` | Merchants, fee schedules, API keys |
| `payments` | Payment state machine, holds integrity check, payment events |
| `demo` | The demo pages, and a shop that receives webhooks. Only with the `demo` profile. Calls the app over HTTP and has no tables. |
| `webhooks` | Webhook endpoints, signed deliveries of payment events with retries |

- **Moving money is a direct call** to `Ledger` inside the caller's
  transaction. `payments` finds merchants through `MerchantDirectory`.
- **Side effects are events**, stored in the same transaction and delivered
  after commit.
- Each module owns its tables. No foreign keys or queries across modules.
- Only types in a module's base package are public. Sub-packages are internal.
- `bookkeeping` is split into `domain/`, `application/`, `infrastructure/` and
  `web/`. The smaller modules keep everything in one package.
- Demo hooks that change data directly live in the module that owns the table,
  behind `@Profile("demo")`.

## Ledger API

```java
public interface Ledger {
    AccountId open(OpenAccount command);
    Money balanceOf(AccountId id);
    AccountId systemAccount(SystemAccount account, Currency currency);
    PostResult post(PostEntry command);      // Posted | Rejected
    Set<Currency> supportedCurrencies();
}
```

Insufficient funds is a **value** (`PostResult.Rejected`), not an exception. A
thrown exception would mark the shared transaction for rollback, and payments
couldn't save a `DECLINED` payment in it. Programming errors, like an
unbalanced entry, still throw.

## Posting an entry

```mermaid
sequenceDiagram
    participant C as Client
    participant I as Idempotency
    participant T as TransferService
    participant L as Ledger
    participant DB as PostgreSQL

    C->>I: POST /v1/transfers (Idempotency-Key)
    I->>DB: INSERT key ... ON CONFLICT DO NOTHING
    alt key already used
        I->>DB: SELECT stored response
        I-->>C: replay (or 422 if the body differs)
    else new key
        I->>T: run the transfer
        T->>L: post(entry)
        L->>DB: SELECT balances ... ORDER BY account_id FOR UPDATE
        L->>DB: INSERT entry and postings, UPDATE balances (one statement)
        L-->>T: Posted
        T->>DB: INSERT transfer
        I->>DB: store response on the key
        I-->>C: 201 Created
    end
    Note over I,DB: one transaction: everything commits or nothing does
```

1. **Validate:** two or more postings, positive amounts, debits equal credits
   per currency.
2. **Lock** the balance rows with `SELECT ... FOR UPDATE`, **ordered by account
   ID**. One fixed order means no deadlocks.
3. **Compute** the new balances. If an account would go below zero, return
   `Rejected` before writing anything.
4. **Write** the entry, postings and balances in one statement: data-modifying
   `WITH` parts, with the rows passed as arrays and expanded by `unnest`. Two
   round trips per post however many postings, about 45% faster than one per
   row even against a local database.

A `CHECK` constraint refuses negative balances even if step 3 had a bug.

## Idempotency

- The key is inserted **in the same transaction** as the business change
  (`INSERT ... ON CONFLICT DO NOTHING`).
- A concurrent request with the same key waits on the unique index until the
  first commits, then reads the stored response.
- Stored: a SHA-256 of the endpoint and parsed body, the status, `Location` and
  body.
- A failed request rolls the key back with it, so a retry runs again.
- An hourly job deletes keys older than 24 hours.

## Payments

Controllers declare a `Merchant` parameter. `MerchantAuthentication` in
`merchants` fills it from the API key, or answers `401` before the method runs
(until M5 moves this into Spring Security). The merchant ID scopes the
idempotency key.

**Authorize:** check the currency, calculate the fee, build the `AUTHORIZED`
payment (its constructor checks amount > fee), post Dr customer, Cr holds. On
`Rejected`, save a `DECLINED` payment instead.

**Capture, void, refund, expire:**

1. Load the payment, only if it belongs to the merchant.
2. Call the state method (`capture()`, `voidAuthorization()`, `refund()`,
   `expire()`). It checks the status first.
3. **Flush**, so `UPDATE ... WHERE version = ?` runs now. A concurrent change
   fails here, before money moves.
4. Post the entry:

| Step | Entry |
|---|---|
| capture | Dr holds amount, Cr merchant net, Cr fees fee |
| void, expire | Dr holds amount, Cr customer amount |
| refund | Dr merchant refund, Cr customer refund |

Capture and void can't be rejected, because holds always has the money. A
refund can: then the whole transaction, payment change included, rolls back.

### JPA

The ledger is append-only, so it uses plain SQL. A payment changes over time,
which is what JPA is for.

- `Payment` has **no setters**. Every change goes through a state method.
- **`@Version Long version`**: a conflicting `UPDATE` matches 0 rows and
  becomes `409 concurrent-modification`. `Long`, not `long`, so `null` marks a
  new entity for `save()`.
- Refunds are a `@OneToMany` with `cascade = ALL`, loaded lazily inside the
  service transaction (`open-in-view` is off).
- `ddl-auto: validate`. Flyway owns the schema.

### Expiry

`AuthorizationExpiryScheduler` calls `AuthorizationExpiry.expireDue(now)` every
minute, first 10 seconds after startup (`ledger.payments.expiry.interval`,
`initial-delay`).

- Takes up to 100 due `AUTHORIZED` payments, oldest first, through a partial
  index.
- Expires each in **its own transaction**, so one failure doesn't undo the
  rest.
- A concurrent void is stopped by `@Version` or the status check, and the job
  skips the payment.
- `ledger.payments.expiry.enabled=false` turns it off. Tests do that and call
  `AuthorizationExpiry` directly.

### Events

Each change publishes one `PaymentEvent` (sealed interface: `Authorized`,
`Declined`, `Captured`, `Voided`, `Expired`, `Refunded`).

```mermaid
sequenceDiagram
    participant S as PaymentService
    participant R as Event registry
    participant DB as PostgreSQL
    participant L as Listener (webhooks)

    S->>R: publishEvent(Captured)
    R->>DB: INSERT event_publication (same transaction)
    S->>DB: COMMIT
    R-)L: on(Captured), async, after commit
    L-->>R: done
    R->>DB: mark the publication completed
```

- Spring Modulith stores one `event_publication` row per listener before the
  commit. A rollback removes it, and no listener runs.
- Listeners use `@ApplicationModuleListener`: async, after commit, in their own
  transaction.
- A failed listener leaves its publication incomplete, so the event isn't lost
  (transactional outbox). It's handled again on the next start
  (`republish-outstanding-events-on-restart`).
- `CompletedEventCleanup` deletes completed publications after 7 days.

## Webhooks

```mermaid
sequenceDiagram
    participant P as payments
    participant L as WebhookListener
    participant DB as PostgreSQL
    participant D as WebhookDispatcher
    participant M as Merchant

    P-)L: PaymentEvent, after commit
    L->>DB: INSERT webhook_deliveries ON CONFLICT (event_key) DO NOTHING
    loop every second
        D->>DB: claim due rows, lease them for 30 s
        D-)M: POST signed body, no transaction open
        D->>DB: DELIVERED, or attempts + 1 and the next attempt time
    end
```

- **Outbox.** The listener only writes a row. A slow merchant never holds a
  transaction or a listener thread.
- **Claim.** One statement selects due rows `FOR UPDATE OF d SKIP LOCKED`,
  moves `next_attempt_at` 30 s ahead (the lease) and returns them. A second
  dispatcher skips them. If the app dies mid-send, the lease ends and they're
  sent again.
- **Send.** Up to 50 at once on virtual threads. A full batch runs the next
  one right away. Each attempt has 10 s in total (`sendAsync().get(timeout)`),
  less than the lease. `HttpRequest.timeout` alone only covers the status line.
- **Record.** Only if `attempts` is still what was claimed, so a late answer
  can't overwrite a newer attempt.
- **Retry by hand.** Locks the endpoint row (`FOR KEY SHARE`) before the webhook
  goes back to `PENDING`. So a `DELETE` of the endpoint either comes first and
  the retry is refused, or waits and then cancels the webhook.
- **SSRF.** The merchant picks the URL, the app calls it. So only `https`, and
  the host must resolve to public addresses only (no loopback, private,
  link-local, `100.64/10` or multicast), checked when set and before every
  attempt. No redirects, the response body is thrown away.
- `ledger.webhooks.dispatch.enabled=false` turns the scheduler off. Tests do
  that and call `WebhookDispatcher.dispatchDue(now)` with the time they want.

## Live demo

```mermaid
sequenceDiagram
    participant B as Browser
    participant A as Public API
    participant DB as PostgreSQL
    participant F as JournalFeed (demo profile)

    B->>F: GET /demo/api/ledger/journal-feed?since=...
    F-->>B: event: history
    B->>A: POST /v1/payments
    A->>DB: journal entry, committed
    loop every 100 ms, one virtual thread per browser
        F->>DB: new entries?
        F-->>B: event: entries
    end
```

- The page gets only journal entries and works out balances and open payments
  itself. The journal is enough to rebuild everything else.
- Server-Sent Events: one long HTTP response. The browser reconnects by itself
  and skips entries it already has.
- `posted_at` is set before an entry waits for the balance locks, so entries
  can commit out of order. The feed looks back 10 seconds each time and skips
  what it already sent.
- What isn't in the journal comes from the API: a payment's fee before the
  capture, webhook deliveries (every second) and the integrity checks (every 3
  seconds).

**Breaking things.** The attacks are real requests, and the page judges only by
the answers. If the ledger got one wrong, the page would say so.

- A browser opens about 6 connections per site, so the server sends the bursts
  of 50 to itself. Each request has a virtual thread that waits at a latch, so
  they start together.
- Stored balances never come from the page's own calculation. A forged one is
  found by the integrity checks, like in production.

**The shop.** `DemoShop` plays a merchant: it knows only its webhook secret and
what arrives over HTTP.

```mermaid
sequenceDiagram
    participant D as WebhookDispatcher
    participant DB as PostgreSQL
    participant S as DemoShop

    D-)S: POST signed body
    S-->>D: 503, offline
    D->>DB: attempts + 1, next attempt in about 30 s
    Note over DB,S: the shop comes back, "Retry now" can end the wait
    D-)S: POST the same body, new signature
    S->>S: check the signature, then remember the event ID
    S-->>D: 200
    D->>DB: DELIVERED
```

- It checks signatures with its own code, written from [api.md](api.md) and not
  shared with `webhooks`. So the demo also tests that the documentation is
  enough for a merchant.
- The waits between attempts are the real ones. "Retry now" only moves
  `next_attempt_at`, the dispatcher does the rest as usual.

## Integrity checks

Each runs in one `REPEATABLE READ` snapshot.

| Endpoint | Check |
|---|---|
| `/actuator/health/ledger` | every entry balances per currency |
| | every stored balance equals the sum of its postings |
| | total debits equal total credits per currency |
| `/actuator/health/payments` | each holds account equals its open authorizations |

The holds check lives in `payments` because `bookkeeping` must not know about
payments. The checks read every posting, so at scale they should run on a
schedule instead.

## Data model

```mermaid
erDiagram
    accounts ||--|| account_balances : "has one"
    accounts ||--o{ postings : "has many"
    journal_entries ||--|{ postings : "has 2 or more"
    merchants ||--o{ api_keys : "has many"
    payments ||--o{ payment_refunds : "has many"
```

The schema is in `src/main/resources/db/migration`. Notes that aren't obvious
from the SQL:

- `journal_entries` and `postings` are append-only: triggers refuse `UPDATE`,
  `DELETE` and `TRUNCATE`. `account_balances` is the only ledger table that
  changes.
- `postings` references `accounts` by `(account_id, currency)`, so a posting
  can't use another currency than its account.
- `postings.posted_at` is copied from the entry, so statements sort without a
  join. Indexes: `(account_id, posted_at DESC, id DESC)` for statements,
  `journal_entries (posted_at DESC, id DESC)` for the journal.
- `api_keys` stores a SHA-256 of the key and its first 12 characters, never
  the key.
- `webhook_endpoints.secret` is stored as plaintext, because signing needs it.
- `webhook_deliveries.event_key` is unique. A partial index on
  `next_attempt_at WHERE status = 'PENDING'` keeps the dispatcher's query
  small however many webhooks were sent.
- `payment_refunds.number` has no unique constraint on purpose. Hibernate
  inserts the refund before updating the payment, so concurrent refunds would
  hit the constraint (`500`) before `@Version` (`409`). The unique ledger
  reference refuses a duplicate number anyway.
- `event_publication` is Spring Modulith's table.

## Testing

| Level | How |
|---|---|
| Domain rules | Plain JUnit and AssertJ, no Spring |
| Database and HTTP | `@SpringBootTest` or `@ApplicationModuleTest` with Testcontainers, `RestTestClient` |
| Module boundaries | `ModularityTests` |
| Concurrency | 400 random transfers on 8 threads, concurrent capture and void, concurrent refunds |
| Integrity | write bad data on purpose, expect the check to fail, clean up |
| Events | a test listener records payloads, `event_publication` rows are counted |
| Webhooks | a JDK `HttpServer` receives them, the dispatcher runs with chosen times |
| Demo | `@ActiveProfiles("demo")` with a real port, bursts give exact counts, the journal feed is read like a browser does, webhooks fail and arrive at the demo's shop |
| Demo page | everything that needs no browser with `node --test`, run by hand |
| End to end | `tools/demo-recording` clicks through the live demo, tries every attack and records the GIFs, run by hand |

## Design decisions

| Decision | Instead of | Why |
|---|---|---|
| Modular monolith | Microservices | Moving money and recording why must be one ACID transaction. No sagas needed. |
| `long` minor units | `BigDecimal`, `double` | Exact and fast. `BigDecimal` only for fee math. |
| Append-only journal | Updating a balance column | Every balance is explainable. Mistakes are fixed with reversal entries. |
| Stored balances, locked in ID order | Summing on every read, optimistic locking | Fast reads. Busy wallets would keep failing optimistic retries. |
| `Rejected` as a value | An exception | The transaction stays usable to save a decline. |
| Idempotency key in the business transaction | A separate "in progress" record | One commit, no orphaned keys. |
| `JdbcClient` for the ledger | JPA | Append-only tables and an explicit locking query. |
| JPA for payments | Plain SQL | Payments change state, JPA tracks it. |
| `@Version` on payments | `SELECT ... FOR UPDATE` | Conflicts are rare, and the loser should fail, not run on changed data. |
| Flush before posting | Writing at commit | Conflicts surface before money moves. |
| `DECLINED` as `201` | An error | It can be looked up, and a retry gives the same answer. |
| Holds as a liability account | A "reserved" column | Every movement stays double-entry. |
| A `payment_refunds` table | Only a total | Each refund needs its own ledger reference. |
| Fees in basis points | Decimal percentages | Integers are exact. |
| API keys as SHA-256 | Plain keys, bcrypt | A leaked database leaks no keys. Keys are random, so a fast hash is safe. |
| Supported currencies from system accounts | A config list | Nothing to keep in sync. |
| One transaction per expired payment | One per batch | A conflict fails alone. |
| Capture refused from `expires_at`, void allowed | Both until the job runs | An expired authorization must not pay the merchant. |
| Webhook outbox table and a dispatcher | Sending from the listener | Retries need state, and no network call inside a transaction. |
| A lease on claimed webhooks | Holding the row lock while sending | No transaction stays open during network calls. |
| Webhook key from the event | A random ID per publication | An event handled twice gives one webhook. |
| HMAC-SHA256 with a timestamp | Signing only the body | Receivers can refuse replayed requests. |
| Preact without a build step for the demo | React or Svelte with Node.js | Running the demo needs only a JDK and Docker. |
| Server-Sent Events for the demo | WebSockets | Data only goes one way, and it's plain HTTP. |
| The demo's shop has its own signature check | Calling `WebhookSignature` | A merchant has only the docs. Shared code would hide a mistake in them. |

## Known limitations

- Every deposit, withdrawal and payment locks a system account
  (`platform.cash|holds|fees.<CCY>`), so they serialize per currency, also for
  different customers. Sub-accounts would fix it.
- No currency conversion, partial captures, chargebacks or disputes.
- One currency per merchant.
- Only payment and webhook endpoints are authenticated, with an argument
  resolver instead of Spring Security. The rest are open until M5.
- Webhook secrets are stored as plaintext. Encrypting them needs a key kept
  outside the database.
- DNS rebinding: the URL's host is checked, then the HTTP client resolves it
  again to connect. A host that answers differently the second time gets
  through. Pinning the checked address needs a custom connection layer.
- A webhook listener that fails (e.g. the database is down) is retried only on
  the next start.
