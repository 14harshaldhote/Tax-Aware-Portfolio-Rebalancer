# Operations runbook

What to check, and what to do, when the system misbehaves. The commands assume `docker compose`
locally. In a deployment the same SQL and endpoints apply.

## Health

| Check | Healthy |
| --- | --- |
| `GET :8080/actuator/health` | `{"status":"UP"}` (includes the database and Redis) |
| `GET :8000/health` | `{"status":"ok","database":"up"}`; `degraded` means the engine can't reach Postgres |
| `docker compose ps` | every service `healthy`; `seed` exits 0 after loading prices |
| `GET /api/v1/admin/audit/verify` (admin) | `{"valid": true, ...}` |

## A proposal is stuck in PENDING or RUNNING

1. Is a worker running? `docker compose ps quant-worker` and `docker compose logs quant-worker`.
2. Is the message there? `docker compose exec redis redis-cli XINFO GROUPS optimization.requested`.
   `pending` above 0 for long means a worker took it and died. It is handed out again after 60 s.
3. The **sweeper** in the API re-queues runs stuck for 2 minutes and fails them after 30
   (`rebalancer.sweeper.*`). Its log line is `Sweeper: re-queued N stuck runs`.
4. To look by hand:
   ```sql
   SELECT id, status, claimed_by, claimed_at, created_at, error
   FROM optimization_run WHERE status IN ('PENDING','RUNNING') ORDER BY id;
   ```
   Don't flip a status by hand. Let the sweeper do it, because it also re-publishes the message.

## An approval fails

| Message | Meaning | Action |
| --- | --- | --- |
| 409 `Portfolio N has traded since proposal M` | The portfolio version moved: a trade, corporate action or sibling wash sale | Ask for a new proposal |
| 403 `Four-eyes rule: you proposed run M` | The maker tried to approve their own run | A different APPROVER or ADMIN approves |
| 422 `Insufficient cash` / `Lot N has only X shares open` | The proposal no longer fits the holdings | New proposal |
| 422 `only COMPLETED runs can be approved` | Already approved, rejected, failed or still solving | Check the run's status |
| Error after about 5 s | `lock_timeout`: another transaction held the household's locks | Retry. If it repeats, look for a long transaction (below) |

```sql
-- who is holding locks right now
SELECT pid, state, now() - xact_start AS age, left(query, 80)
FROM pg_stat_activity WHERE state <> 'idle' ORDER BY xact_start;
```

## The audit chain reports `valid: false`

`firstBrokenId` is the first row whose hash doesn't match its content plus the previous hash. That
means a row was edited or deleted outside the application, which is an incident. Keep the database
as is, take a snapshot, and compare with the latest backup. The table refuses `UPDATE` and `DELETE`,
so this needs superuser access.

## A signed record fails its check (`RECORD_CHECK_FAILED`)

The tax report or a download answered 409 and the `SignedRecordCheckFailed` alert fired. Its
`reason` says why: `CHANGED` (a row under the record was edited outside the app), `BAD_SIGNATURE`,
`UNKNOWN_KEY`, `WRONG_SUBJECT` or `MISSING`. Treat it like a broken audit chain: snapshot the
database, run `GET /api/v1/admin/integrity` for the full list, and compare with the latest backup
and the broker's statements. Never re-sign to make the alert go away.

`PENDING` records (download answers 503) mean signing was down when the trade was booked. They are
signed within a minute of signing coming back, as long as the facts haven't changed since.

## Prices and caches

- A new price load publishes `prices.eod.loaded`, and the API clears cached backtests.
- To clear by hand: `redis-cli --scan --pattern 'rebalancer:backtest*' | xargs redis-cli del`.
- A stock split must be recorded as a corporate action (`POST /api/v1/admin/corporate-actions`),
  or lots keep the pre-split quantity. Prices use `adj_close` for returns, so risk numbers are
  right either way.

## Secrets and keys

| Secret | Env var | Rotation |
| --- | --- | --- |
| JWT signing key (≥ 32 bytes) | `JWT_SECRET` | Changing it signs everyone out. Refresh tokens survive, so clients just sign in again |
| Field encryption key (AES-256, base64) | `DATA_KEY` | Ciphertexts are prefixed `v1:`. To rotate, add a `v2` key and re-encrypt on read, then retire `v1` |
| Database password | `SPRING_DATASOURCE_PASSWORD`, `DATABASE_URL` | Standard |
| Record signing key (ML-DSA-65 + Ed25519) | `SIGNING_CURRENT_KEY_ID`, `SIGNING_PRIVATE_KEY`, public keys under `REBALANCER_SIGNING_KEYS_<ID>_*` | Make `k2` with `RecordTool keygen`, list its public key, switch the current id, and keep `k1`'s public key so old records verify. If a key leaks, do the same at once and review records signed since. See [signed-records.md](signed-records.md) |
| TLS certificate | mounted at `/etc/nginx/tls` in the web container | Replace the files and restart `web`. Without them a self-signed one is made |
| Internal certificates (ML-DSA-65; ECDSA for the metrics ports only) | the `pki` volume, made by the `pki` service | Each start renews any that expire within 30 days (they last a year). To replace the authority itself, remove the volume (`docker volume rm <project>_pki`) and start again: every certificate is reissued |
| Service signing keys (ML-DSA-65 + Ed25519) | `/pki/keys` in the `pki` volume | Delete `/pki/keys/<id>.key` and `.pub` and restart the stack; each service gets the new key and every public key |
| Backup key (age, ML-KEM-768 + X25519) | public recipient in `BACKUP_RECIPIENTS` or `backup-keys/recipients.txt`; the identity is offline | Make a new pair, add its recipient next to the old one, and keep the old identity for as long as you keep backups made with it |

The defaults in `application.yml` are for local use only.

## Backups

Backups are encrypted to **post-quantum keys only**: age with a hybrid ML-KEM-768 + X25519
recipient (`age1pq1...`). A dump kept for years must stay unreadable even to someone who copies it
now and has a quantum computer later. The job refuses a classical (`age1...`) recipient.

1. **Make the key once, off the server:**
   `docker compose --profile backup run --rm --entrypoint make-backup-key.sh backup > backup-identity.txt`.
   Keep `backup-identity.txt` offline, in two places. That file is the only way to read a backup.
2. **Give the server the public half:** put the printed `age1pq1...` recipient in
   `backup-keys/recipients.txt` (one per line, several allowed) or in `BACKUP_RECIPIENTS`.
3. **Back up on a schedule** (cron, a Kubernetes CronJob):
   `docker compose --profile backup run --rm backup`. It streams `pg_dump` over the internal TLS
   into `age`, so no plain dump is written anywhere. Each run writes
   `rebalancer-<UTC time>.dump.age` and a `.sha256` to the `backups` volume and keeps the newest
   `BACKUP_KEEP` (14). Copy that volume off the machine.
4. **Restore:** `restore.sh BACKUP.dump.age backup-identity.txt [database]` in the same image. It
   checks the checksum, decrypts and runs `pg_restore`.

CI runs `backup-drill` after the end-to-end tests. It makes a throwaway key, backs the seeded
database up, checks the file is encrypted to an ML-KEM recipient, that another key can't open it
and a changed file isn't restored, then restores it into a scratch database and compares every
table's row count.

## Logs worth grepping

| Line | Where | Means |
| --- | --- | --- |
| `Queued optimisation run` | API | A proposal was accepted |
| `run_id=... not claimable` | worker | A duplicate delivery, safely skipped |
| `no longer owned by this worker` | worker | Another worker took over; this result was discarded |
| `Wash sale: closure ... washed by lot` | API | A loss was deferred into a replacement lot |
| `Replaying idempotent response` | API | A client retried a POST; the first response was returned |
