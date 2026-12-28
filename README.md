# ledger

A double-entry ledger with a payments API on top. Java 25, Spring Boot 4,
Spring Modulith, PostgreSQL.

![A payment is authorized, captured, partly refunded, and another one is voided](docs/demo/lifecycle.gif)

- **Double-entry journal.** Every money movement is an entry whose debits equal
  its credits. Entries are append-only, enforced by database triggers.
- **No double spending.** Balances are locked in a fixed order, so concurrent
  payments queue up instead of overdrawing or deadlocking.
- **Safe retries.** Requests that move money take an `Idempotency-Key`. A retry
  gets the first response back.
- **Card-style payments.** Authorize, capture with fees, void, partial refunds,
  expiry after 7 days, and an event for every change.
- **Signed webhooks.** Every payment change is sent to the merchant's URL,
  signed with HMAC-SHA256, and retried with backoff for about 4 hours.
- **Self-checking.** Health checks recompute every balance from the journal and
  compare holds with open authorizations.

## Run

Needs JDK 25 and Docker.

```sh
./mvnw spring-boot:run -Dspring-boot.run.profiles=demo
```

Open <http://localhost:8081/demo> and click **Run all scenes**. Without the
`demo` profile the dashboard and its endpoints don't exist.

`./demo.sh` runs a shorter demo with `curl` in the terminal.

## Scenes

<details>
<summary>No double spending: 50 payments of 10.00 against a wallet with 100.00, at the same instant</summary>

![Exactly 10 are authorized and the balance ends at 0.00](docs/demo/double-spend.gif)
</details>

<details>
<summary>Retry storm: one payment sent 20 times at once with the same key</summary>

![One payment is created, 19 responses are replays](docs/demo/retry-storm.gif)
</details>

<details>
<summary>Tamper detection: a balance edited by hand in the database</summary>

![The integrity check names the account, the balance is rebuilt, a journal rewrite is refused](docs/demo/tamper.gif)
</details>

<details>
<summary>Expiry: an authorization nobody captures</summary>

![The job expires it and the money goes back](docs/demo/expiry.gif)
</details>

## Status

| Milestone | |
|---|---|
| M1 bookkeeping core | done |
| M2 deposits, withdrawals, transfers, idempotency | done |
| M3 merchants and payments | done |
| M4 signed webhooks with retries | done |
| M5 Keycloak, API keys in Spring Security, OpenAPI | planned |

## Docs

- [concepts.md](docs/concepts.md): debits, credits and worked examples
- [rules.md](docs/rules.md): the exact rules for money, entries and payments
- [api.md](docs/api.md): endpoints, examples and errors
- [architecture.md](docs/architecture.md): modules, internals and design decisions
- [development.md](docs/development.md): ports, database, tests
