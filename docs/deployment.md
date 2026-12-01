# Deployment, backups and recovery

How this system would be released and recovered in production. Locally it runs with
`docker compose up`. The target is Azure (Container Apps for the services, Database for
PostgreSQL Flexible Server, Azure Cache for Redis), but the practices apply anywhere.

## 1. What has to survive

| Store | What's in it | Source of truth? | If it's lost |
| --- | --- | --- | --- |
| PostgreSQL | Lots, trades, runs, audit chain, outbox, prices | **Yes**, for everything | Restore from backup (section 2) |
| Redis | Caches, stream messages in flight, the JWT deny-list | No | Caches refill. Pending runs are re-queued by the sweeper, and unpublished events by the outbox relay. Revoked access tokens could work again until they expire (15 min) |
| Container images | The services | No: rebuilt from git | Rebuild, or pull the previous tag |

Because Redis holds nothing that can't be rebuilt, recovery is a Postgres problem. This was a design
goal: the outbox and the sweeper exist partly so Redis can be thrown away.

## 2. Backups and targets

**Targets for a wealth-management ledger:**

- **RPO** (data you can afford to lose): **5 minutes**. Trades must not vanish.
- **RTO** (time to be back up): **1 hour**. Clients don't trade intraday through this, but advisors
  need the morning's proposals.

**How the RPO is met:** continuous WAL archiving gives point-in-time recovery (PITR) to any second.
Flexible Server does this with automatic backups (retention set to 35 days) and geo-redundant
storage. Self-managed, the equivalent is pgBackRest: a weekly full backup, daily differentials, and
WAL archived to object storage. A nightly `pg_dump` of the schema and reference data is a second,
independent copy that's easy to inspect.

**How the RTO is met:** a restore creates a new server from a point in time, typically 15 to 40
minutes for a database this size. Repointing the API is one connection-string secret plus a
restart. The API runs Flyway on start, which is a no-op on a restored database at the same version.

**After a restore:**

1. Check the audit chain: `GET /api/v1/admin/audit/verify` must report `valid: true`.
2. Check the outbox: `GET /api/v1/ops/status` shows unpublished events. The relay sends them, and
   the worker's claim makes any duplicates harmless.
3. Runs left PENDING or RUNNING are re-queued by the sweeper, or failed after 30 minutes.
4. Compare the last trade time with the custodian's records. Anything executed after the restore
   point has to be re-booked from the custodian's file. That's the cost of a non-zero RPO.

**Restore drills.** An untested backup is only a hope. Once a quarter, restore to a scratch server,
run the checks above, and record how long it took. That number is your real RTO.

**Region loss:** geo-redundant backups restore into the paired region. A warm read replica in the
second region, promoted on failure, would cut the RTO to minutes. It isn't built here (cost).

## 3. Releasing without downtime (blue-green)

Two copies of the API run side by side: **blue** (live) and **green** (new).

1. Deploy green with the new image. It starts in about 3.5 s (AOT + CDS) and runs Flyway, so the
   schema change happens first. That's why every migration must be backward compatible (section 4).
2. Green's health check (`/actuator/health`; set `management.endpoint.health.probes.enabled` to get
   separate liveness and readiness endpoints) must pass, then smoke tests run against
   green directly: sign in, list portfolios, market-data health.
3. Shift traffic: 10%, watch the Grafana dashboard (error rate, p95) for 10 minutes, then 100%.
   Container Apps does this with revision traffic weights.
4. Keep blue running for an hour. Rolling back is moving the weight back, which takes seconds and
   needs no database change.

Things that make this safe here:

- **Stateless API.** Sessions are JWTs, so a request can land on either colour.
- **Graceful shutdown.** Spring Boot 3.5 finishes in-flight requests before stopping. The worker
  traps SIGTERM and stops between messages, and an unacknowledged message is just redelivered.
- **One nightly job.** ShedLock keeps the review on one instance even while both colours are up.
- **Workers last.** The quant workers are upgraded after the API, and a message carries only plain
  fields, so old and new workers can share a stream during the switch.

## 4. Database changes: expand, then contract

Blue and green share one database, so for a while the *old* code runs against the *new* schema. A
migration must never break the version before it. The rule is to split every breaking change into
releases that are each safe on their own.

**Example: renaming `portfolio.cash` to `cash_balance`.**

| Release | Migration | Code |
| --- | --- | --- |
| 1. Expand | Add `cash_balance`, backfill it, and keep the two in sync with a trigger | Still reads and writes `cash` |
| 2. Switch | None | Reads and writes `cash_balance` |
| 3. Contract | Drop the trigger and `cash`, once no running version uses it | Only `cash_balance` |

The same pattern covers:

- **Making a column NOT NULL:** add it nullable, backfill, then add the constraint `NOT VALID` and
  `VALIDATE` it separately, so the table isn't locked while every row is checked.
- **Adding an index on a big table:** `CREATE INDEX CONCURRENTLY` in a migration of its own (Flyway
  must run it outside a transaction). A plain `CREATE INDEX` blocks writes for the whole build.
- **Changing a stream message:** add the new field and keep sending the old one until every
  consumer reads the new one.

**Rules for this repo's migrations:**

- Never edit a migration that has been applied. Flyway's checksum check would refuse to start.
  Write a new one.
- Every migration runs in CI against a fresh database twice: once through Flyway in the Java tests,
  and once through `psql` for the Python tests.
- Test a big data migration on a restored copy of production first, and time it. V8 (partitioning
  `price_daily`) rewrites the whole price table, so it needs a maintenance window or the expand
  and contract treatment at real volumes.
- `lock_timeout` is 5 s on every connection, so a migration stuck behind a long query fails fast
  instead of queueing every request behind it.

## 5. Configuration and secrets

| Secret | Where in production | Rotation |
| --- | --- | --- |
| `JWT_SECRET` | Key Vault, injected as an environment variable | Rotate by deploying with the new key. Access tokens last 15 minutes, so users simply sign in again |
| `DATA_KEY` (account-number encryption) | Key Vault | Needs a re-encryption job: decrypt with the old key, encrypt with the new. See `docs/operations.md` |
| Database and Redis credentials | Managed identity where supported, otherwise Key Vault | Per platform policy |

The defaults in `application.yml` are for a laptop only. A production profile should refuse to
start with them. That check isn't built yet.
