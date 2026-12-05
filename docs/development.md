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

> Launching from the IDE? Rebuild after changing `application.yaml`,
> otherwise the old config from `target/classes` is used.

## Demo dashboard

```sh
./mvnw spring-boot:run -Dspring-boot.run.profiles=demo
```

Then open <http://localhost:8081/demo>. Add `?speed=4` to run the scenes
faster, or `?autoplay` to start them right away.

The `demo` profile (`application-demo.yaml`) adds:

- the page itself, from `src/main/resources/demo/` (plain HTML, CSS and JS, no
  build step)
- `POST /demo/api/payment-bursts`: sends many payments at once from server
  threads, because a browser opens only about 6 connections per site
- `POST /demo/api/ledger/accounts/{id}/tamper` and `.../repair`: change a
  stored balance by hand, and rebuild it from the postings
- `POST /demo/api/ledger/journal-entries/{id}/rewrite`: tries to change
  postings, always refused by the database
- `POST /demo/api/payments/{id}/fast-forward`: moves `expires_at` to now
- the expiry job every 2 seconds instead of every minute, first run 1 second
  after startup instead of 10

Without the profile none of this exists, and every `/demo` path is `404`.

### Recording the GIFs

`tools/demo-recording` plays all scenes in Chromium, checks the result through
the API (health UP, every entry balanced), and writes the GIFs in `docs/demo/`.
It needs Node.js, `ffmpeg` and Chromium. Start with a fresh database so the
numbers are round:

```sh
docker compose down                                      # fresh database
./mvnw spring-boot:run -Dspring-boot.run.profiles=demo
cd tools/demo-recording && npm install && npm run record
```

It exits with `1` if a scene fails or a check doesn't hold, so it also works
as an end-to-end smoke test. `BASE_URL` and `CHROMIUM` change where it looks.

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

> `journal_entries` and `postings` are append-only: `DELETE`/`TRUNCATE` fail.
> Use `docker compose down` to clear them.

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
