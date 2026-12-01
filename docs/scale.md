# Scale and resilience

The first version worked for three demo portfolios on one machine. This page covers what changes
for a book of tens of thousands of accounts, several API instances, and dependencies that fail.
Each section says what problem it solves, what was built, and what was left out.

## 1. Getting events from Postgres to Redis reliably

**Problem.** Proposing a run means two writes to two systems: insert the PENDING row (Postgres)
and put a message on `optimization.requested` (Redis). They can't share a transaction.

* Insert, then publish: if the API dies between the two, the run exists but nobody solves it.
* Publish, then insert: the worker may get a message for a row that then rolls back.

**Built: a transactional outbox.** The message is written to the `outbox_event` table in the same
transaction as the run. Either both commit or neither does. Publishing is a separate step:

1. Fast path: right after commit, `Outbox.publishNow` sends it and stamps `published_at`. The
   worker hears about the run within milliseconds.
2. Safety net: `OutboxRelay` runs every 2 seconds on every API instance and publishes any row
   older than 5 seconds that is still unpublished. Each instance locks the rows it takes with
   `FOR UPDATE SKIP LOCKED`, so they share the work instead of queueing behind each other.

Delivery becomes *at least once*: an event can be sent twice (the fast path published, then
crashed before stamping), but never zero times. That's fine because every consumer is idempotent:
the worker's first step is a conditional `UPDATE ... WHERE status = 'PENDING'`, which only one
delivery can win.

`trades.executed` goes through the outbox too: it is written inside the approval transaction and
published by an after-commit listener. A rolled-back approval never announces anything.

The existing sweeper stays. The outbox guarantees the message reaches Redis once, but Redis could
still lose it afterwards (a restart before the append-only file is flushed), and a worker can still
die mid-solve.

*Left out:* change data capture (Debezium reading the Postgres WAL). It removes the relay's polling
but adds Kafka Connect, which this project avoided on purpose (ADR 0002).

## 2. Messages that keep failing

**Problem.** A consumer that can't handle a message has two bad options: retry forever (and hold
up everything behind it) or drop it (and lose it silently).

**Built: dead-letter streams.** A failing message is moved to `<stream>.dlq` with the error, the
original message id, who parked it and when. Then it is acknowledged, so the stream moves on.

* API consumers park on the first failure (their handlers are cheap and deterministic).
* The quant worker distinguishes a bad run from a sick worker. A failing *solve* is recorded on the
  run and acknowledged. If the *worker* is in trouble (database down), the message is left pending
  and handed out again a minute later. Only after 5 deliveries is it parked, and its run marked
  FAILED if still open, so a long outage can't cycle the same message forever.
* `GET /api/v1/ops/dead-letters/{stream}` lists parked messages; `POST .../{id}/replay` puts one
  back once the cause is fixed. Replaying is safe because of the idempotent claim.

## 3. A sick quant engine

**Problem.** If the engine is down, every request waits for a timeout and holds a thread while it
does. Enough of them and the API itself stops answering.

**Built: retry and a circuit breaker (Resilience4j)** around every call in `QuantClient`.

| | Rule | Why |
| --- | --- | --- |
| Retry | Up to 3 attempts, 200 ms then 400 ms apart, only for *connection refused* and 502/503/504 | Those mean the request never ran or the engine asked us to come back |
| No retry | Read timeouts, 500s, 4xx | A timed-out solve may still be running; sending it again doubles the load on an engine that is already struggling. A 500 is a bug that will fail again |
| Breaker | Opens when half of the last 20 calls failed (once there have been 10); stays open 30 s; then lets 3 trial calls through | While open, callers get a 503 immediately instead of waiting |
| Not a failure | 404 | That's the caller asking for a portfolio that doesn't exist; the engine is fine |

The breaker's state is a Prometheus metric and shows on `GET /api/v1/ops/status`. The nightly batch
benefits most: with the breaker open, 50,000 portfolio checks fail in milliseconds instead of
50,000 timeouts.

## 4. The nightly review

`RebalanceReviewJob` runs at 17:30 New York time on weekdays, after the 16:00 close and the price
load. For each portfolio it asks the quant engine whether a rebalance is due (drift or tracking
error past its threshold) and, if so, queues a proposal for an approver to look at in the morning.

* **Prices first.** If today's closes aren't in, every answer would be yesterday's. The run is
  recorded as SKIPPED with the reason instead of producing stale proposals.
* **Keyset pages.** Portfolios are read 200 at a time with `WHERE id > :last ORDER BY id`. Unlike
  `OFFSET`, which reads and discards every earlier row, this costs the same on page 1 and page 250.
* **Bounded parallelism.** 4 checks at a time (configurable). The solves themselves go to the quant
  workers through the stream, so adding workers is how the overnight window scales.
* **Idempotent.** Portfolios with an open proposal (pending, running or awaiting approval) are
  skipped, so running the job twice doesn't double anything.
* **Partial failure is normal.** One portfolio failing is counted and the first few errors kept;
  the rest still run. Each run leaves a `batch_run` row.

**One instance only (ShedLock).** `@Scheduled` fires on every instance. The sweeper and the relay
are written to share work, but the review would run three times on three instances. The job takes
a named lock in the `shedlock` table first; the others see it held and skip. Lock times come from
the database clock, so two instances with drifting clocks can't both believe they hold it. If the
holder dies, the lock expires after 2 hours. `POST /api/v1/ops/batch/rebalance-review` runs it on
demand through the same lock.

## 5. Paging

API v2 adds paged lists; v1 is unchanged, because turning a JSON array into an object would
break existing clients. That is the versioning rule: a breaking change gets a new path, an additive
change (a new field, a new endpoint) stays in the current version.

* `GET /api/v2/portfolios?page=&size=`: offset paging with a total. Right for a short list a person
  pages through.
* `GET /api/v2/portfolios/{id}/trades?cursor=&limit=`: cursor paging. The cursor encodes the last
  row's (trade date, id), and the next page is "rows after that", which the index answers directly.
  Trades inserted meanwhile don't shift pages, and page 1,000 is as fast as page 1. Fetching one
  extra row tells us whether there is a next page without a `COUNT(*)`.

## 6. The price table

`price_daily` is the one table that grows without limit: every security, every trading day. V8
turns it into a table partitioned by year, with partitions for 2000 to 2040 and a default
partition for anything outside them.

* Date-range queries (a backtest window, the latest close) read only the years they touch.
* Each year's index is small enough to stay in memory.
* Archiving a year is `DETACH PARTITION`, not a multi-million-row `DELETE`.

The table keeps its name, columns and primary key, so no query in Java or Python changed. The
migration was checked against the seeded database: 39,200 rows before and after.

## 7. Read replica

Off by default. Set `REBALANCER_DATASOURCE_REPLICA_URL` and read-only transactions go to the
replica: every service method that only reads is already `@Transactional(readOnly = true)`.
`LazyConnectionDataSourceProxy` waits until the first SQL statement to fetch a real connection, and
takes it from the replica pool if Spring has marked the transaction read-only.

The trade-off is replication lag. A replica can be a moment behind, which is fine for dashboards
and reports. Anything that reads and then decides (approving, trading) runs in a read-write
transaction, so it always sees the primary.

## 8. Market data checks

Every answer the engine gives is "as of the latest close". `market_data.check` compares the
latest date in `price_daily` with the date that *should* be there by now:

* The **expected date** is the last NYSE trading day whose close should be loaded, judged on New
  York time. It's the same answer whether the server runs in UTC or Mumbai, and through
  daylight-saving changes. Before 17:00 New York (close plus an hour for the load) it is the
  previous trading day.
* The **calendar** (`market_calendar.py`) is rule-based: New Year, MLK Day, Presidents' Day, Good
  Friday (from the date of Easter), Memorial Day, Juneteenth from 2022, Independence Day, Labor
  Day, Thanksgiving, Christmas, with weekend observance and the New Year's Day exception.
* **STALE**: the latest close is older than expected. **INCOMPLETE**: some listed securities have
  no price on the latest date. **Suspect moves**: one-day moves over 25%, often a bad tick or an
  unadjusted split. These are flagged but don't fail the check.

The nightly batch skips on STALE or INCOMPLETE. A solve logs a warning by default, or fails with
`PRICE_STALENESS_POLICY=block`. `GET /api/v1/market-data/health` shows the result.

## 9. Observability

* **Metrics.** `/actuator/prometheus` (API) and `/metrics/` (quant). Request latency histograms (so
  percentiles can be combined across instances), outbox backlog, circuit breaker state and calls,
  batch runs, and solve time. Routes are labelled by template (`/optimize`), never by raw path, so
  ids in URLs can't create a time series per portfolio.
* **Dashboard.** Grafana at http://localhost:3001 with the provisioned "Rebalancer overview".
* **Traces.** Micrometer Tracing with the OpenTelemetry bridge. Every API log line carries
  `[traceId-spanId]`. Spans go to Jaeger when `MANAGEMENT_OTLP_TRACING_ENDPOINT` is set (compose
  sets it). The trace context also rides in the stream message as a W3C `traceparent` field, so
  the worker's "picked up" log line has the same trace id as the HTTP request that proposed the
  run. One id finds the whole story across both services.
* **Load test.** `loadtest/propose-and-read.js` (k6) mixes dashboard reads with queued proposals
  and fails if read p95 exceeds 500 ms or errors exceed 1%.

## What's still not here

* Multi-region and disaster recovery beyond Postgres backups.
* Autoscaling the workers on queue depth (KEDA can scale on Redis Stream lag).
* Per-tenant rate limiting at the gateway.
* A real market-data vendor feed with corrections and late prints.
