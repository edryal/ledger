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
./mvnw spring-boot:run -Dspring-boot.run.profiles=demo   # http://localhost:8081/demo
```

- `?speed=4` plays faster, `?autoplay` starts right away.
- The profile adds the page, `/demo/api/**` endpoints (payment bursts,
  tamper, repair, rewrite, fast-forward) and runs expiry every 2 seconds.
  Without it every `/demo` path is `404`.

Record the GIFs in `docs/demo/` (needs Node.js, `ffmpeg`, Chromium). It also
checks health and that every entry balances, and exits `1` if not:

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
