# Development guide

## Ports

| What | Port |
|---|---|
| App | `8081` |
| PostgreSQL | `5433` |
| Debugger | `5005` |

## Run

```sh
./mvnw spring-boot:run                                    # app + Postgres
curl localhost:8081/actuator/health                       # {"status":"UP"}
```

Debug (then attach to `localhost:5005`):

```sh
./mvnw spring-boot:run -Dspring-boot.run.jvmArguments="-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=5005"
```

From the IDE, rebuild after changing `application.yaml`, or the old config in
`target/classes` is used.

## Demo

```sh
./mvnw spring-boot:run -Dspring-boot.run.profiles=demo   # http://localhost:8081/demo/live
```

The `demo` profile adds the pages and the endpoints below, runs expiry every 2
seconds and allows webhooks to `localhost`. Without it every `/demo` path is
`404`.

| Page | |
|---|---|
| `/demo/live` | the live demo, for clicking |
| `/demo` | the older one, plays scenes. `?speed=4` is faster, `?autoplay` starts right away. Goes away once the live demo can replace it. |

| Endpoint under `/demo/api` | |
|---|---|
| `GET`, `POST /economy` | the shop and its customers, `POST` starts over with new ones |
| `GET /ledger/journal-feed` | new journal entries as Server-Sent Events |
| `POST /payment-bursts` | up to 200 payments at the same moment |
| `POST /ledger/accounts/{id}/tamper`, `/repair` | change a stored balance only, rebuild it from the journal |
| `POST /ledger/journal-entries/{id}/rewrite` | try to change an entry, the database refuses (`409`) |
| `POST /payments/{id}/fast-forward` | make a payment's 7 days pass |
| `GET /shop`, `PUT /shop/online` | the shop's state, take it offline |
| `POST /shops/{merchant id}/webhooks` | the shop's webhook URL |
| `POST /webhook-deliveries/retry-now` | end the wait before the next attempt |

The economy is kept in memory. After a restart there's a new one, and the old
accounts stay in the database.

**Working on the live demo:**

- It's plain JavaScript modules with Preact in `src/main/resources/demo/live`,
  no build step. While the app runs, edit, run `./mvnw -q resources:resources`
  and reload the page. Java changes need a restart.
- Everything that can be calculated without a browser is in its own module,
  with tests (needs Node.js 22 or newer): `node --test tools/demo-tests/*.test.mjs`.
- A new sidebar tool is one more item in `tools` in `js/app.js`.
- The themes are [Catppuccin](https://catppuccin.com) Latte, Macchiato and
  Mocha, as CSS variables at the top of `live.css`.

**Try the integrity check:** change a number in `account_balances` with a
database tool. The page notices after about 3 seconds and offers a repair.

Record the GIFs in `docs/demo/` (needs Node.js, `ffmpeg`, Chromium). It clicks
through the live demo and tries every attack. It also checks health and that
every entry balances, and exits `1` if anything is off:

```sh
docker compose down                                      # fresh database, round numbers
./mvnw spring-boot:run -Dspring-boot.run.profiles=demo
cd tools/demo-recording && npm install && npm run record
```

## Database

```
postgresql://ledger:ledger@localhost:5433/ledger
jdbc:postgresql://localhost:5433/ledger
```

```sh
docker compose exec postgres psql -U ledger    # shell, no install needed
docker compose down                            # reset: deletes all data
```

| psql | |
|---|---|
| `\dt` | tables |
| `\d postings` | columns, constraints, triggers |
| `\x` | vertical output |
| `\q` | quit |

Queries: [`sql/inspect.sql`](sql/inspect.sql) (balances, entries, trial balance).

`journal_entries` and `postings` refuse `DELETE` and `TRUNCATE`. Use
`docker compose down` to clear them.

## Migrations

- `src/main/resources/db/migration/V<n>__<description>.sql`
- Never edit a pushed migration, add `V<n+1>` instead.
- Hibernate only validates (`ddl-auto: validate`).

## Tests

```sh
./mvnw test                           # all
./mvnw test -Dtest=JournalEntryTest   # one class
./mvnw test -Dtest='Money*,Posting*'  # pattern
```

Integration tests use their own throwaway Postgres, never the dev database.

`src/test/resources/config/application.yaml` turns the background jobs
(expiry, webhook dispatch) off and allows webhooks to `localhost`. Tests call
the jobs themselves with the time they want.
