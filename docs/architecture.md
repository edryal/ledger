# Architecture

How the code is organized, how the core works, and why it's built this way.

## Modular monolith

The application is one deployable split into **modules**. Spring Modulith checks
the boundaries on every build (`ModularityTests`): if a module uses another
module's internals, the build fails.

It's not split into microservices because moving money and recording why it
moved must happen in **one database transaction**. Across services that would
need distributed transactions or sagas, which add failure modes without solving
a real problem at this size. Side effects that don't need to be atomic, like
webhooks, will go through events, so they're the natural first candidates to
split out later.

## Modules

```mermaid
flowchart LR
    transfers --> bookkeeping
    payments --> bookkeeping
    payments --> merchants
    webhooks -.-> merchants
    merchants --> bookkeeping
    bookkeeping --> common
    transfers --> common
    merchants --> common
    payments --> common
    demo --> common
```

Dashed lines are planned.

| Module | Responsibility | Status |
|---|---|---|
| `common` | `Money`, JSON shapes for money, Problem Details helper, idempotency keys. Every module may use it. | done |
| `bookkeeping` | Accounts, journal entries, postings, balances, statements, integrity checks. Knows nothing about transfers or payments, only entries with references. | done |
| `transfers` | Deposits, withdrawals and transfers between accounts. | done |
| `merchants` | Merchants, fee schedules and API keys. Opens each merchant's balance account through `Ledger`. Webhook settings are planned. | done |
| `payments` | The payment state machine: authorize, capture, void, refunds, expiry. Holds integrity check. Publishes payment events. | done |
| `webhooks` | Turns payment events into signed HTTP calls with retries. | planned |
| `demo` | The demo dashboard and its payment bursts. Only with the `demo` profile. Calls the app over HTTP like any client. | done |

Rules between modules:

- **Moving money is a direct call** inside the caller's transaction.
  `transfers` and `payments` call the `Ledger` interface and wait for the
  result. `payments` finds merchants through `MerchantDirectory`.
- **Side effects are events**, stored in the same transaction (transactional
  outbox) and delivered after commit. `payments` publishes them, the
  `webhooks` module will listen *(planned)*.
- No dependency cycles. Each module owns its tables and never reads another
  module's tables.
- Demo hooks that must change data directly (tampering with a balance,
  skipping an authorization's 7 days) live in the module that owns the table,
  behind `@Profile("demo")`.

## Package layout

In Spring Modulith, **only the types in a module's top package are public**.
Every sub-package is internal to the module.

```
org.codeberg.edryal.ledger
|-- common/                 # Money, plus web/ and idempotency/ (open to all modules)
|-- bookkeeping/            # public API: Ledger, commands, results, IDs, exceptions
|   |-- domain/             # pure Java model and rules, no Spring
|   |-- application/        # LedgerService, LedgerQueries, integrity checks
|   |-- infrastructure/     # repositories (JdbcClient, plain SQL)
|   `-- web/                # REST endpoints
|-- transfers/              # everything in one package, most classes package-private
|-- merchants/              # same: public MerchantDirectory, FeeSchedule, Merchant, MerchantId
`-- payments/               # same, with Payment as a JPA entity
```

Only `bookkeeping` has the full split into domain, application and
infrastructure, because that's where the complex rules are. Smaller modules
keep everything in one package.

## The Ledger API

Other modules use `bookkeeping` only through this interface:

```java
public interface Ledger {
    AccountId open(OpenAccount command);
    Money balanceOf(AccountId id);
    AccountId systemAccount(SystemAccount account, Currency currency);
    PostResult post(PostEntry command);      // Posted | Rejected
    Set<Currency> supportedCurrencies();
}
```

`supportedCurrencies()` lists the currencies that have system accounts. The
payments integrity check uses it to visit every holds account without reading
bookkeeping's tables.

Insufficient funds comes back as a **value** (`PostResult.Rejected`), not an
exception. If it were thrown, Spring would mark the shared transaction for
rollback, and a caller like payments couldn't save a `DECLINED` payment in the
same transaction. Programming errors, such as an unbalanced entry, still throw.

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
        L->>DB: INSERT entry and postings, UPDATE balances
        L-->>T: Posted
        T->>DB: INSERT transfer
        I->>DB: store response on the key
        I-->>C: 201 Created
    end
    Note over I,DB: one transaction: everything commits or nothing does
```

Inside `Ledger.post`:

1. **Validate** the entry: at least two postings, positive amounts, debits equal
   credits per currency.
2. **Lock** the balance rows of all accounts involved with `SELECT ... FOR UPDATE`,
   **ordered by account ID**. With one fixed order, two transactions can never
   each hold a lock the other one needs, so there are no deadlocks.
3. **Compute** the new balances. A posting on the account's normal side adds,
   otherwise it subtracts. If an account would go below what it allows, return
   `Rejected` before writing anything.
4. **Write** the entry, its postings and the new balances.

A `CHECK` constraint on balances is the backstop: if a bug ever skipped step 3,
the database would still refuse a negative balance.

## Idempotency

- The key is stored **in the same transaction** as the business change, with an
  `INSERT ... ON CONFLICT DO NOTHING`.
- A second request with the same key waits on the unique index until the first
  commits, then reads the stored response. No locking code is needed for this.
- The stored record has a SHA-256 hash of the endpoint and the parsed request
  body, the response status, the `Location` header and the response body.
- If the request fails, the key rolls back with it, so a retry runs again.
- An hourly job deletes keys older than 24 hours.

## Authorizing a payment

First the controller finds the merchant from the API key
(`MerchantAuthentication`, temporary until M5). Its ID scopes the idempotency
key. The rest runs inside the idempotency transaction, like a transfer:

1. Check the amount is in the merchant's currency.
2. Calculate the fee from the merchant's `FeeSchedule`.
3. Build the `AUTHORIZED` payment first. Its constructor checks that the
   amount is more than the fee, so nothing is posted for an invalid payment.
4. Post Dr customer, Cr holds, with the reference `payment:<id>:authorize`.
5. Switch on the `PostResult`: `Posted` saves the authorized payment,
   `Rejected` saves a `DECLINED` one instead. The transaction is still usable
   because the rejection is a value, not an exception.

## Capture, void and refund

Each one follows the same steps inside the idempotency transaction:

1. Load the payment, only if it belongs to the merchant.
2. Call the state method (`capture()`, `voidAuthorization()`, `refund()`). It
   checks the status and changes the payment in memory.
3. **Flush.** Hibernate runs the `UPDATE ... WHERE version = ?` now instead of
   at commit. If another request changed the payment first, this fails before
   any money moves.
4. Post the entry:

| Step | Entry |
|---|---|
| capture | Dr holds amount, Cr merchant balance net, Cr fees fee |
| void | Dr holds amount, Cr customer amount |
| refund | Dr merchant balance refund, Cr customer refund |
| expire | Dr holds amount, Cr customer amount |

Capture and void can't be rejected, because holds always contains the money
of an `AUTHORIZED` payment. A refund can be: if the merchant's balance is too
low, the service throws and the whole transaction, including the payment
change, rolls back.

## Expiring authorizations

`AuthorizationExpiryScheduler` runs every minute and calls
`AuthorizationExpiry.expireDue(now)`. The first run is 10 seconds after
startup. Both are settings (`ledger.payments.expiry.interval` and
`initial-delay`), which the demo profile shortens.

1. Find up to 100 `AUTHORIZED` payments with `expires_at <= now`, oldest
   first. The partial index `WHERE status = 'AUTHORIZED'` keeps this fast,
   however many old payments there are.
2. Expire each one in **its own transaction**, the same way as a void. One
   failure doesn't undo the others.
3. A merchant may void at the same moment. Then `@Version` or the status check
   stops one of the two, and the job skips the payment.

The scheduler is only a trigger. `ledger.payments.expiry.enabled=false` turns
it off, which the tests do (`src/test/resources/config/application.yaml`), so a
background run never changes a payment in the middle of a test. Tests call
`AuthorizationExpiry` directly instead.

## Payment events

Each change publishes a `PaymentEvent`: a sealed interface with one record per
change (`Authorized`, `Declined`, `Captured`, `Voided`, `Expired`,
`Refunded`), like `PostResult`. The records are in the `payments` base package,
so other modules can listen to them.

```mermaid
sequenceDiagram
    participant S as PaymentService
    participant R as Event registry
    participant DB as PostgreSQL
    participant L as Listener (webhooks, planned)

    S->>R: publishEvent(Captured)
    R->>DB: INSERT event_publication (same transaction)
    S->>DB: COMMIT
    R-)L: on(Captured), async, after commit
    L-->>R: done
    R->>DB: mark the publication completed
```

- `ApplicationEventPublisher.publishEvent` is called inside the business
  transaction. Spring Modulith stores one row per listener in
  `event_publication` before the commit. If the transaction rolls back, the
  row goes with it and no listener runs.
- Listeners use `@ApplicationModuleListener`: after commit, asynchronously, in
  their own transaction. Spring Modulith turns on async execution by itself.
- If a listener fails, its publication stays incomplete in the table. That's
  the transactional outbox: an event can't be lost between the commit and the
  listener. Sending incomplete publications again (on restart or on a
  schedule) comes with the webhooks listener *(planned)*.
- With no listener, nothing is stored. Rows appear once the webhooks module
  listens.

## Payments with JPA

The ledger is append-only, so plain SQL fits it. A payment changes over time
(`AUTHORIZED` -> `CAPTURED` -> `REFUNDED`), which is what JPA is good at:
load an object, change it, and Hibernate writes the `UPDATE` at commit.

- `Payment` is an `@Entity` with **no setters**. Every change goes through a
  method like `capture()` or `refund()` that checks the current status first,
  so an invalid transition can't happen by accident.
- **`@Version Long version`** gives optimistic locking. Each `UPDATE` adds
  `WHERE version = ?` and increments it. If another transaction changed the
  row in between, 0 rows match and Spring throws
  `ObjectOptimisticLockingFailureException`, which becomes
  `409 concurrent-modification`.
- The version is a `Long`, not a `long`: `null` tells Spring Data the payment
  is new, so `save()` inserts it instead of looking for an existing row.
- **Refunds belong to the payment**: a `@OneToMany` list with
  `cascade = ALL`. `Payment.refund()` creates the `Refund` and adds it, so the
  rule "refunds never add up to more than the amount" lives in one class.
  Hibernate inserts the new refund when the payment is flushed.
- The list is loaded lazily, the first time it's used. `open-in-view` is off,
  so it must be read inside the service's transaction, never in the controller.
- `PaymentRepository` extends `JpaRepository`. `findByIdAndMerchantId` is a
  derived query, and the sum of open authorizations is a JPQL query.
- Hibernate runs with `ddl-auto: validate`. Flyway owns the schema, and
  Hibernate only checks at startup that the entity matches it.

## Integrity checks

Two health indicators each run their checks in one `REPEATABLE READ` snapshot,
so they see one moment even while entries are being posted.

`/actuator/health/ledger`, in `bookkeeping`:

1. Every entry balances, per currency.
2. Every stored balance equals the balance recomputed from postings.
3. Per currency, total debits equal total credits.

`/actuator/health/payments`, in `payments`:

4. Every holds account equals the total of the `AUTHORIZED` payments in its
   currency.

Check 4 lives in `payments` because it needs payments data, and `bookkeeping`
must not depend on `payments`. Both show up in `/actuator/health`.

These read every posting, which is fine now. With millions of rows they should
run on a schedule instead of on every health request.

## Data model

```mermaid
erDiagram
    accounts ||--|| account_balances : "has one"
    accounts ||--o{ postings : "has many"
    journal_entries ||--|{ postings : "has 2 or more"
    merchants ||--o{ api_keys : "has many"
    payments ||--o{ payment_refunds : "has many"
```

`transfers`, `merchants`, `payments` and `idempotency_keys` belong to other
modules, so they have no foreign keys into the ledger tables or each other. A
transfer stores its `journal_entry_id` and account IDs as plain values, a
merchant its `balance_account_id`, and a payment its `merchant_id` and
`customer_account_id`.

### accounts

| Column | Type | Notes |
|---|---|---|
| `id` | uuid | primary key |
| `code` | text | only system accounts have one, e.g. `platform.cash.EUR`, unique |
| `type` | text | `CUSTOMER_WALLET`, `MERCHANT_BALANCE`, `PLATFORM_CASH`, `PLATFORM_HOLDS`, `PLATFORM_FEES` |
| `category` | text | `ASSET`, `LIABILITY`, `REVENUE` |
| `currency` | char(3) | ISO 4217 |
| `owner_id` | uuid | customer or merchant, empty for system accounts |
| `created_at` | timestamptz | |

### account_balances

The only ledger table that is ever updated.

| Column | Type | Notes |
|---|---|---|
| `account_id` | uuid | primary key, references `accounts` |
| `balance` | bigint | minor units |
| `allow_negative` | boolean | if false, the database refuses a balance below 0 |
| `updated_at` | timestamptz | |

### journal_entries

Append-only: triggers refuse `UPDATE`, `DELETE` and `TRUNCATE`.

| Column | Type | Notes |
|---|---|---|
| `id` | uuid | primary key |
| `reference` | text | unique, e.g. `transfer:<id>` |
| `description` | text | |
| `posted_at` | timestamptz | |

### postings

Append-only, like `journal_entries`.

| Column | Type | Notes |
|---|---|---|
| `id` | uuid | primary key |
| `entry_id` | uuid | references `journal_entries` |
| `account_id` | uuid | together with `currency`, references `accounts`, so the currency must match the account's |
| `direction` | text | `DEBIT` or `CREDIT` |
| `amount` | bigint | minor units, always above 0 |
| `currency` | char(3) | |
| `posted_at` | timestamptz | copied from the entry, so statements need no join to sort |

Indexed on `(account_id, posted_at DESC, id DESC)` for statements.

`journal_entries` is indexed on `(posted_at DESC, id DESC)`, so the journal
list reads one page at a time. A page loads its postings with one more query
(`WHERE entry_id IN (...)`), not one query per entry.

### transfers

| Column | Type | Notes |
|---|---|---|
| `id` | uuid | primary key |
| `kind` | text | `DEPOSIT`, `WITHDRAWAL`, `TRANSFER` |
| `source_account_id` | uuid | empty for deposits |
| `destination_account_id` | uuid | empty for withdrawals |
| `amount` | bigint | minor units, above 0 |
| `currency` | char(3) | |
| `description` | text | |
| `journal_entry_id` | uuid | the entry that moved the money, unique |
| `created_at` | timestamptz | |

### idempotency_keys

| Column | Type | Notes |
|---|---|---|
| `client_id` | text | primary key together with `idempotency_key` |
| `idempotency_key` | text | |
| `request_hash` | bytea | SHA-256 of the endpoint and request body |
| `response_status` | int | |
| `response_location` | text | the `Location` header, if any |
| `response_body` | jsonb | |
| `created_at` | timestamptz | indexed, used to delete keys after 24 hours |

### merchants

| Column | Type | Notes |
|---|---|---|
| `id` | uuid | primary key |
| `name` | text | |
| `currency` | char(3) | the only currency the merchant takes payments in |
| `balance_account_id` | uuid | the merchant's `MERCHANT_BALANCE` account, unique |
| `fee_basis_points` | int | 0 to 10000, hundredths of a percent: `140` = 1.4% |
| `fee_fixed` | bigint | minor units, 0 or more |
| `created_at` | timestamptz | |

### api_keys

| Column | Type | Notes |
|---|---|---|
| `id` | uuid | primary key |
| `merchant_id` | uuid | references `merchants`, indexed |
| `key_hash` | bytea | SHA-256 of the key, unique. The key itself is never stored. |
| `key_prefix` | text | the first 12 characters, e.g. `sk_test_AbCd`, to tell keys apart |
| `created_at` | timestamptz | |
| `revoked_at` | timestamptz | empty while the key is active |

### payments

Mapped with JPA.

| Column | Type | Notes |
|---|---|---|
| `id` | uuid | primary key |
| `merchant_id` | uuid | indexed |
| `customer_account_id` | uuid | the wallet that pays |
| `amount` | bigint | minor units, above 0 |
| `currency` | char(3) | the merchant's currency |
| `fee` | bigint | stored at authorization, 0 or more and below `amount` |
| `refunded_amount` | bigint | 0 to `amount` |
| `description` | text | |
| `status` | text | `AUTHORIZED`, `DECLINED`, `CAPTURED`, `VOIDED`, `EXPIRED`, `PARTIALLY_REFUNDED`, `REFUNDED` |
| `version` | bigint | for optimistic locking |
| `created_at` | timestamptz | |
| `expires_at` | timestamptz | 7 days after `created_at`, partial index where `status = 'AUTHORIZED'` for the expiry job |
| `updated_at` | timestamptz | |

### payment_refunds

Mapped with JPA as part of `Payment`. Rows are only inserted.

| Column | Type | Notes |
|---|---|---|
| `id` | uuid | primary key |
| `payment_id` | uuid | references `payments`, indexed |
| `number` | int | 1 for the payment's first refund, 2 for the second, ... used in the reference `payment:<id>:refund:<n>` |
| `amount` | bigint | minor units, above 0 |
| `currency` | char(3) | the payment's currency |
| `created_at` | timestamptz | |

`(payment_id, number)` has no unique constraint on purpose. Hibernate inserts
the refund before it updates the payment, so with one, two concurrent refunds
would fail on the constraint (`500`) before `@Version` could answer `409`. The
unique ledger reference already refuses a number used twice.

`event_publication` is Spring Modulith's own table for events: one row per
event and listener, the event as JSON, and when it was completed. The schema is
created by Flyway migrations in `src/main/resources/db/migration`.

## Testing

| Level | What | How |
|---|---|---|
| Domain | `Money`, entry rules, accounts, fee rounding, payment state machine | Plain JUnit and AssertJ, no Spring |
| Module | `bookkeeping` on its own | `@ApplicationModuleTest` with Testcontainers PostgreSQL |
| HTTP | endpoints, errors, idempotency, merchants, payments | `@SpringBootTest` with `RestTestClient` |
| Architecture | module boundaries | `ModularityTests` |
| Concurrency | no double spending, no deadlocks | 400 random transfers on 8 threads, then check no balance is negative and the total is unchanged. Concurrent capture and void, and concurrent refunds, then check only the winners moved money. |
| Integrity | the health checks catch bad data | tests write a wrong balance, or an authorization without holds, on purpose and expect the check to fail |
| Expiry | due payments expire, others don't, races with void | tests move one payment's `expires_at` into the past and call `AuthorizationExpiry` themselves |
| Events | exact payloads, none for failed or replayed requests, stored and read back | a test `@ApplicationModuleListener` records events, and the `event_publication` rows are counted |
| Demo | nothing exists without the profile, tampering is caught and repaired, bursts give exact counts | `@ActiveProfiles("demo")` with a real server port, since the burst sends real HTTP requests |
| End to end | the dashboard's scenes in a browser | `tools/demo-recording`, run by hand, not part of `./mvnw test` |

## Design decisions

| Decision | Instead of | Why |
|---|---|---|
| Modular monolith | Microservices | One team, one transaction across ledger and business record, simpler to run. |
| `long` minor units | `BigDecimal` or `NUMERIC` | Exact, fast, maps to JSON integers. `BigDecimal` only for fee math. |
| Stored balances, locked in ID order | Summing postings on every read, or optimistic locking | Fast reads. Optimistic retries would keep failing on busy wallets. A fixed lock order prevents deadlocks. |
| Append-only entries and reversals | Editing rows | Full history, and corrections stay visible. |
| `Rejected` as a value | An exception | Keeps the transaction usable so a decline can be saved. |
| Idempotency key in the business transaction | A separate "in progress" record | One commit, no orphaned keys, and the database handles concurrent duplicates. |
| Plain SQL (`JdbcClient`) for the ledger | JPA everywhere | Append-only tables and an explicit locking query. |
| JPA for payments | Plain SQL | A payment changes state over time, and JPA tracks the changes and writes the `UPDATE`. |
| Optimistic locking (`@Version`) on payments | `SELECT ... FOR UPDATE` | Conflicts on one payment are rare. When they happen, the second change should fail, not wait and then run on a payment that has changed. |
| `DECLINED` saved and returned as `201` | An error response | The merchant can look the decline up later, and a retry with the same key gives the same answer. |
| Holds check in `payments` | In `bookkeeping` with the other checks | `bookkeeping` must not know about payments. |
| A `payment_refunds` table | Only a `refunded_amount` total | Each refund needs its own ledger reference, and merchants (and webhooks later) need to see each one. |
| Flush the payment before posting | Letting Hibernate write it at commit | A conflict is found before money moves, and concurrent changes to one payment wait on its row lock instead of both posting. |
| Supported currencies from system accounts | A configured list | The database already knows which currencies have accounts, so there's nothing to keep in sync. |
| Fees in basis points (`140` = 1.4%) | A decimal percentage | Integers are exact, like amounts in cents. |
| API keys stored as SHA-256 hashes | Storing keys, or a slow hash like bcrypt | A leaked database doesn't leak keys. Keys are 32 random bytes, so a fast hash is safe and can be looked up through a unique index. |
| Payment events as a sealed interface of records | One class per event, or a generic event with a type field | Like `PostResult`: one type to listen to, and an exhaustive `switch` in the listener. |
| One transaction per expired payment | One transaction for the whole batch | A payment the merchant changed at the same moment fails alone, and the rest still expire. |
| Capture refused from `expires_at`, void allowed | Allowing both until the job runs | An expired authorization must not pay the merchant. Voiding gives the money back like expiring does. |
| Holds as a liability account | A "reserved" column on the wallet | Every movement stays double-entry and shows up in statements. |

## Known limitations

- **Busy system accounts.** Every deposit and withdrawal locks
  `platform.cash.<CCY>`, so they run one at a time per currency. Payments do
  the same with `platform.holds.<CCY>` and `platform.fees.<CCY>`. Possible
  fixes: splitting system accounts into several sub-accounts, or not keeping a
  locked running balance for them.
- No currency conversion, partial captures, chargebacks or disputes.
- Only payment endpoints check a merchant API key, and they do it in the
  controller instead of Spring Security. Every other endpoint is open until
  M5 adds Keycloak.
- One currency per merchant.
