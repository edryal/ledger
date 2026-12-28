# ledger

A double-entry ledger with a payments API on top. Java 25, Spring Boot 4,
Spring Modulith, PostgreSQL.

![Ana buys coffee beans, the shop takes the money and refunds a part. Carol's payment is voided.](docs/demo/pay.gif)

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

Open <http://localhost:8081/demo/live>. It's a small economy with five
customers and a coffee shop, running on the real API:

- **Pay.** Click a customer to buy something, a payment on hold to capture or
  void it, and the shop to refund all or part of a sale.
- **Break it.** Eight attacks, from spending the same money 50 times to faking a
  webhook. The page shows what stopped each one.
- **Take the shop offline.** Its webhooks fail, wait, and arrive once it's
  back.
- **Look inside.** Every journal entry, HTTP request and signed webhook is
  listed.

Without the `demo` profile the demo and its endpoints don't exist.
`./demo.sh` shows a deposit, a transfer and a safe retry with `curl` in the
terminal.

## What it looks like

**Spend the same money 50 times at once.** Only what the wallet can pay goes
through. The bars show how the requests waited for each other.

![50 payments at the same moment, 7 go through and 43 are declined](docs/demo/break-it.gif)

**Edit a balance in the database.** The integrity check notices, and the balance
is rebuilt from the journal. The journal itself refuses changes.

![The page shows the forged balance, repairs it, and a change to a journal entry is refused](docs/demo/forged-balance.gif)

**Take the shop offline.** It still gets its money, because webhooks only tell it
what happened. They wait, and arrive once the shop is back.

![A payment is captured while the shop is offline, its two webhooks fail and are delivered on the second try](docs/demo/shop-offline.gif)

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
