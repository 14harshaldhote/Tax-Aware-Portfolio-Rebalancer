# Developer guide

How the system is built: architecture, events, the rules it enforces, the code layout, the API,
and how to test it. The [README](../README.md) covers what the project does and how to run it.

**More docs:** [architecture](architecture.md) · [quant methodology](quant-methodology.md) ·
[design decisions](adr/README.md) · [operations runbook](operations.md) · [scale](scale.md) ·
[deployment](deployment.md) · [testing](testing.md) · [walkthrough and Q&A](walkthrough.md)

## Architecture

```
React dashboard ──REST+JWT──▶ Spring Boot API (Java 21) ◀──internal REST──▶ Quant engine (FastAPI)
                                   │  owns lots, trades,           │  covariance, tracking error,
                                   │  wash-sale enforcement         │  harvest scan, optimizer
                                   ▼                                ▼
                              PostgreSQL (source of truth)     Redis (cache + Streams events)
```

* **Spring owns the money.** Only the API changes lots and trades, in database transactions.
* **Python owns the maths.** The quant engine reads prices and lots and writes only proposals.
* **Events use Redis Streams** (instead of Kafka): Redis is already here for caching, and the
  volume is a few hundred events a night.

### Events and the worker

| Stream | From → to | Why |
| --- | --- | --- |
| `optimization.requested` | API → quant worker | Proposals are asynchronous: the API stores a PENDING run, returns 202, and the worker solves it |
| `optimization.completed` | worker → API | Logged with the run id; the dashboard polls the run |
| `prices.eod.loaded` | price job → API | Clears the cached backtests, whose answer depends on prices |
| `trades.executed` | API → anyone | Published after an approval commits (audit, notifications) |

Each reader uses a consumer group, so a crashed worker's message is handed out again
(`XAUTOCLAIM`) and several workers share the load (`docker compose up --scale quant-worker=3`).
Handling is idempotent because delivery is at-least-once.

### Backtest and tax alpha

`GET /api/v1/portfolios/{id}/backtest` starts two portfolios from the same cash in the benchmark
and rebalances them monthly over the price history: a naive rebalancer (trims overweights FIFO,
ignores tax) and the tax-aware optimizer. On the seeded data (2 years, λ = 1, 5 bp spread):

| | Naive | Tax-aware |
| --- | --- | --- |
| Tax paid over the period | +$28,655 | −$58,556 (losses offset gains elsewhere) |
| Tax if everything were sold at the end | $5,910 | $75,307 |
| Realised tracking error | 0.25% | 2.49% |

Tax alpha is **4.29% a year before liquidation, 0.88% after**. (Prices are synthetic and generated
for the two years up to the seed date, so the exact numbers change from one seed run to another.) The gap is the honest lesson:
harvesting mostly *defers* tax, because replacements are bought at lower prices. Results are
cached in Redis for 12 hours or until new prices load.

The backtest is survivorship-free: the benchmark is read point in time from `benchmark_weight.as_of`
(both books trade to each new weight set on its date), and a security with `delisted_on` is sold on
that day at its last price instead of quietly vanishing from history. Both books pay `spreadBps`
(default 5 bp) on every dollar traded. `trigger=threshold` makes the tax-aware book trade only when
something has changed since its last rebalance (a name drifted 2 points from the weights it chose,
idle cash, or a new harvestable loss) instead of every month. It usually trades more often than
monthly, because losses appear between month-ends.

### Portfolio construction and analytics

| Feature | How it works | Where |
| --- | --- | --- |
| Trading costs | Each dollar traded costs `spread_bps` (half the bid-ask spread plus fees) in the objective, so the optimizer skips trades that don't pay for themselves; the proposal reports `estTradingCost`. | `optimizer.py` |
| Whole shares | The QP works in dollars; with `wholeShares` every trade is rounded down to whole shares and leftover cash tops up the most underweight names one share at a time. | `optimizer._top_up_whole_shares` |
| Sector limits | `maxSectorActive` keeps every sector within that many points of the index. If frozen lots make it impossible, it solves without the limit and says so in the message. | `optimizer.py` |
| Exclusions (ESG) | `portfolio_exclusion` holds names a client won't own. They are never bought, the benchmark is renormalised without them, and existing positions are wound down as taxes allow. | `ExclusionController`, `V6__quant_upgrades.sql` |
| Cash reserve | `cashTarget` keeps a share of the account in cash after trading. | `optimizer.py` |
| Risk models | Ledoit-Wolf shrinkage (default: blends the noisy sample covariance toward a scaled identity by the optimal amount) or a 5-factor PCA model (common factors plus specific risk). The plain sample covariance is still available. | `risk.py` |
| Rebalance trigger | `GET .../rebalance-check`: tracking error, the largest single-name drift, idle cash and harvestable losses against limits, with the reasons in words. Loss lots frozen by a recent purchase don't count. | `analytics.rebalance_check` |
| Attribution | `GET .../attribution?start=`: Brinson-Fachler split of the period's active return into allocation (sector bets), selection (names within a sector) and interaction; the three add up to the active return exactly. Start holdings are rebuilt from today's lots by undoing later trades. | `analytics.brinson` |
| Charitable giving | `GET .../charity?amount=`: which long-term lots to give in kind, most gain per dollar first. The charity gets the same value, the investor deducts market value, and the gain is never taxed. | `analytics.charity_plan` |

Proposal options travel with the run (`optimization_run.params.options`), so a run re-queued by the
sweeper is solved with the same constraints.

### Concurrency: two writers, two stores

Spring and the Python worker both write to Postgres, and Postgres and Redis can't share a
transaction. What could go wrong, and what stops it:

| Race | Guard |
| --- | --- |
| Two sells on one portfolio spend the same lots | Every trade locks the portfolio row (`SELECT ... FOR UPDATE`) |
| Double-click approves a proposal twice | Approval locks the run row first; the second request sees `APPROVED` and is refused |
| Two approvals deadlock | Locks are always taken in one order: run, then portfolio. Postgres gives up after 5 s (`lock_timeout`), answered as 409 |
| A proposal is approved after the holdings changed | `portfolio.version` (JPA `@Version`) goes up on every trade. The worker stores the version it read. Approval compares the two under the portfolio lock and answers 409 if they differ |
| Two workers get the same message (at-least-once delivery) | The worker claims the run with one conditional `UPDATE ... WHERE status = 'PENDING'`. Only one can match |
| A slow worker overwrites a newer result | Results are written `WHERE claimed_by = me AND status = 'RUNNING'`; a worker that lost its claim writes nothing |
| Spring overwrites the worker's result with stale fields | `@DynamicUpdate`: Hibernate writes only the columns Spring changed |
| The optimizer reads lots after a trade but cash before it | The quant engine reads in one `REPEATABLE READ` read-only snapshot (MVCC: no locks, never blocks writers) |
| Run committed in Postgres but its Redis message lost (crash between the two) | Transactional outbox: the message is written in the same transaction as the run and relayed to Redis afterwards. A sweeper still re-queues runs stuck in `PENDING` (2 min) or with a dead claim (5 min), and fails runs open for 30 min. `FOR UPDATE SKIP LOCKED` lets several API instances sweep and relay together |
| Ten simultaneous cache misses run ten backtests | `@Cacheable(sync = true)`: one computes, the rest wait (per instance) |

### Scale and resilience

What changes when there are 50,000 accounts instead of three, several API instances, and
dependencies that sometimes fail. More detail in [docs/scale.md](scale.md); releases, backups
and recovery are in [docs/deployment.md](deployment.md), and talking points for interviews in
[docs/interview-prep.md](interview-prep.md).

| Concern | What it does | Where |
| --- | --- | --- |
| Events lost between Postgres and Redis | Transactional outbox: the event row commits with the change; a fast path publishes it right after commit, and a relay (every 2 s, `SKIP LOCKED`) sends anything missed. At least once, never zero | `Outbox`, `OutboxRelay`, `outbox_event` |
| A message that fails every time | Parked on `<stream>.dlq` with the error instead of blocking the stream or vanishing. The worker parks after 5 deliveries. Admins list and replay them | `DeadLetters`, `worker.py`, `/api/v1/ops/dead-letters` |
| The quant engine is down or slow | Resilience4j: one retry with backoff for connection refused and 502/503/504 (never for a read timeout); a circuit breaker opens at 50% failures over 20 calls and answers 503 at once for 30 s | `QuantResilience` |
| Reviewing every account each night | 17:30 New York on weekdays: checks the price data first, walks portfolios by keyset pages, 4 at a time, skips ones with an open proposal, counts failures without stopping. Result in `batch_run` | `RebalanceReviewJob` |
| Several API instances, one nightly job | ShedLock row lock in Postgres (database clock); the losers skip. The manual "run now" endpoint shares the lock | `SchedulingConfig` |
| Long lists | API v2: offset pages with a total for portfolios; keyset cursors for trades (stable and fast at any depth). v1 is unchanged | `PortfolioV2Controller` |
| The price table grows forever | `price_daily` partitioned by year (2000 to 2040 plus a default); same name, columns and key, so no query changed | `V8__partition_prices.sql` |
| Read load | Optional read replica: `@Transactional(readOnly = true)` work goes to it, writes and locks to the primary | `ReadReplicaConfig` |
| Trading on stale prices | NYSE calendar (holidays, weekend rules) on New York time: STALE, INCOMPLETE and suspect moves. The batch skips on bad data; solves warn or block (`PRICE_STALENESS_POLICY`) | `market_calendar.py`, `market_data.py` |
| Seeing all of it | Prometheus metrics (latency histograms, outbox backlog, breaker state, solve time), a Grafana dashboard, and OpenTelemetry traces whose id travels through the stream to the worker's logs | `ops/`, `docker-compose.yml` |

### Tax rules

| Rule | How it works | Where |
| --- | --- | --- |
| Wash sales, basis adjustment | A loss sale matched to a purchase of the same or a substantially identical security (GOOG/GOOGL) within 30 days before or after is not refused: the disallowed loss is added to the replacement shares' basis and the sold shares' holding period is tacked on. Matching is share for share, earliest first; a bigger replacement lot is split so only the replacement shares change. Each match is a `wash_sale_event` row (Form 8949 code W). `BLOCK` per portfolio keeps the old refuse-instead behaviour. | `WashSaleService` |
| Households | The rule applies to the taxpayer, not the account: matching, the restricted list and trade locks cover every portfolio in the household. A replacement bought in an IRA has no basis to carry the loss into, so the loss is lost for good (`permanent`). | `WashSaleService`, `V5__tax_logic.sql` |
| Netting and carryforward | Per household and year: short- and long-term results plus last year's carryforward, a loss on one side offsets a gain on the other, a net loss offsets up to $3,000 of ordinary income (short-term first), and the rest carries forward keeping its character. Recomputed from the first year each time, so a late wash-sale match flows through. IRA activity is excluded. | `CapitalLossNetting`, `TaxSummaryService` |
| Corporate actions | Splits (shares x ratio, basis / ratio), cash dividends (cash in, counted as income), stock mergers (exchange, basis and holding period carry over, nothing realised) and spin-offs (the issuer's basis allocation moves to the new lots). Applied to every holder in one transaction, once per portfolio, bumping versions so stale proposals are refused. | `CorporateActionService` |

The dashboard's Taxes tab shows the year-by-year netting, the wash-sale matches across accounts and the corporate actions.

### Security and banking controls

Sign-in is our own: no external identity provider. `POST /api/v1/auth/login` returns a 15-minute
access token (JWT, HS256) and a 7-day refresh token. The JWT's `roles` claim carries the user's
roles, so no request needs a lookup to know what the caller may do.

| Role | View | Propose and trade | Approve or reject |
| --- | --- | --- | --- |
| CLIENT | yes | yes | no |
| ADVISOR | yes | yes | no |
| APPROVER | yes | no | yes, but not their own proposals |
| VIEWER | yes | no | no |
| ADMIN | yes | yes | yes, plus the audit-chain check |

| Control | How it works | Where |
| --- | --- | --- |
| Scope | A user sees only portfolios they are a member of (`portfolio_member`); anything else is 404, so ids can't be probed. Staff are added to every new portfolio by a trigger. | `PortfolioAccessInterceptor` |
| Permission | One interceptor maps each call to VIEW, TRADE or APPROVE and checks the roles. Missing permission is 403. | `PortfolioAccessInterceptor`, `Role` |
| Maker-checker | Whoever proposed a rebalance can't approve or reject it. The service refuses with 403, and a `CHECK (decided_by <> created_by)` constraint refuses it again if anything gets past the code. | `OptimizationService`, `V4__banking_controls.sql` |
| Audit trail | Every login, proposal, decision and trade writes an `audit_event` row in the same transaction as the action. Rows can't be updated or deleted (trigger), and each stores SHA-256(its content + previous hash), so an edit made with the trigger switched off breaks the chain. `GET /api/v1/admin/audit/verify` finds the first broken row. | `AuditService` |
| Idempotency | Every POST from the dashboard carries an `Idempotency-Key`. A retry with the same key gets the first response back (`Idempotent-Replayed: true`) and nothing runs twice. Same key with a different body is 422; a retry while the first is still running is 409. | `IdempotencyFilter` |
| Token refresh and revocation | Each refresh rotates the refresh token. Presenting an already-used one means it was copied, so the whole login is revoked. Logout revokes the refresh tokens and puts the access token's id on a Redis deny list until it expires. | `TokenService`, `SecurityConfig` |
| Encrypted client data | The custodian account number is stored AES-256-GCM encrypted (random IV, auth tag) and only ever returned masked (`••••6789`). A database dump or backup alone reveals nothing. | `FieldCipher` |
| Signed records | Every booked trade, every approval, each finished year's tax statement and a nightly audit checkpoint is signed with ML-DSA-65 (post-quantum, FIPS 204) and Ed25519 together; both must verify. Before the tax report or a record download, each signature is checked against a key the configuration trusts and the signed facts are compared with the rows; any mismatch is 409 plus a `RECORD_CHECK_FAILED` alert. Record numbers are gapless and the table is append-only. Details in [signed-records.md](signed-records.md). | `signing/`, `V11__signed_records.sql` |
| Quantum-safe HTTPS | nginx is the only published entry point and offers X25519MLKEM768 first; older clients fall back to X25519 or P-256 and the dashboard warns them (`/tls-info`); `PUBLIC_TLS_GROUPS=X25519MLKEM768` refuses them. `ops/tls/check-quantum-safe-tls.sh` proves it in CI. | `web/nginx.conf`, `docker-compose.yml` |
| Post-quantum links inside the stack | nginx to the API (8443), API to quant engine, Postgres and Redis, and the worker and seed job to Postgres and Redis: TLS 1.3 with X25519MLKEM768 only and ML-DSA-65 certificates from the stack's own authority (the `pki` service). Mutual where the server needs to know the caller (quant engine, Redis). Plain, classical and certificate-less connections are refused. Java uses Bouncy Castle's TLS for these links only. | `pqtls/`, `ops/pki/`, `ops/tls/`, `docker-compose.yml` |

Set `JWT_SECRET` and `DATA_KEY` (32 bytes, base64) outside local use; in Azure both come from Key Vault.
Do the same for the signing key (`SIGNING_CURRENT_KEY_ID`, `SIGNING_PRIVATE_KEY`, `SIGNING_KEY_REQUIRED=true`);
`RecordTool keygen` makes one.

## API

Full, interactive docs are at http://localhost:8080/swagger-ui.html (Spring) and
http://localhost:8000/docs (quant engine) once the app is running with `docker-compose.dev.yml`. Every call except sign-in needs
`Authorization: Bearer <token>`. The main endpoints, all under `/api/v1`:

| Area | Endpoints |
| --- | --- |
| Sign-in | `POST /auth/login`, `POST /auth/refresh`, `POST /auth/logout`, `GET /auth/me` |
| Clients | `GET /clients` (households the caller can see, each with its accounts' value and unrealised gain), `GET /clients/{householdId}` |
| Needs attention | `GET /attention` (proposals awaiting sign-off, tracking error, harvestable losses, gains budgets and idle cash across the caller's accounts, worst first, each with a link to the page that fixes it) |
| Portfolios | `GET /portfolios`, `GET /portfolios/{id}`, `.../holdings`, `.../lots`, `.../risk`, `.../history?days=` (today's holdings against the index) |
| Trading | `GET .../trades`, `POST .../trades/buy`, `POST .../trades/sell`, `GET .../sell-preview` (which lots a sale would use) |
| Harvesting | `GET .../harvest-opportunities`, `GET .../restrictions` (wash-sale window) |
| Proposals | `POST /portfolios/{id}/optimizations` (202, solved by the worker), `GET /optimizations/{runId}`, `GET /optimizations/{runId}/checks` (pre-trade checklist), `POST /optimizations/{runId}/approve`, `POST /optimizations/{runId}/reject`, `GET /portfolios/{id}/frontier` |
| Planning | `POST /portfolios/{id}/transition-plan`, `GET /portfolios/{id}/backtest`, `GET .../rebalance-check`, `GET .../attribution`, `GET .../charity` |
| Taxes | `GET .../tax-summary`, `GET .../wash-sales`, `GET .../corporate-actions`, `GET .../tax-ytd` (this year's gains, harvested losses, tax saved and budget used), `PUT .../gain-budget` |
| Exclusions | `GET`, `PUT .../exclusions` |
| Audit and admin | `GET /portfolios/{id}/audit`, `GET /admin/audit/verify`, `POST /admin/corporate-actions` |
| Signed records | `GET /signing-keys` (public, no sign-in), `GET /portfolios/{id}/trades/{tradeId}/record`, `GET /optimizations/{runId}/record`, `POST` and `GET /portfolios/{id}/tax-statements/{year}`, `POST /admin/audit/checkpoints`, `GET /admin/integrity` (admin) |
| Users and roles (admin only) | `GET /admin/users`, `GET /admin/roles` (permission matrix), `PUT /admin/users/{id}/roles`, `PUT /admin/users/{id}/active` |
| Operations | `GET /ops/status`, `POST /ops/batch/rebalance-review`, `GET /ops/batch-runs`, `GET /ops/dead-letters/{stream}`, `GET /market-data/health` |
| Version 2 | `GET /api/v2/portfolios` (offset pages), `GET /api/v2/portfolios/{id}/trades` (cursor pages) |

The quant engine is internal (the browser never calls it). Its schema is committed at
`contracts/quant-openapi.json` and checked from both sides by contract tests.

## Repository layout

| Path | What |
| --- | --- |
| `api/` | Spring Boot 3 service. Flyway migrations in `src/main/resources/db/migration`. |
| `quant/` | FastAPI quant engine, synthetic price generator, seed and price-fetch scripts. |
| `web/` | React + TypeScript + Tailwind dashboard (Vite, Recharts, Vitest). |
| `docker-compose.yml` | Postgres, Redis, API, quant engine, quant worker, dashboard, a one-shot seed job, and Prometheus, Grafana and Jaeger. |
| `ops/` | Prometheus scrape config and the provisioned Grafana dashboard. |
| `loadtest/` | k6 script: dashboard reads plus queued proposals, with latency thresholds. |
| `azure-pipelines.yml` | Azure DevOps CI: JUnit, pytest and Vitest in parallel, then image builds. Mirrored in `.github/workflows/ci.yml`. |

## Running it in more detail

```bash
docker compose up --build                                               # nginx is the only way in
docker compose -f docker-compose.yml -f docker-compose.dev.yml up --build  # also publishes 8080, 8000, 5432, 6379 on 127.0.0.1
```

| URL | What |
| --- | --- |
| https://localhost:3443 | Dashboard (React), quantum-safe TLS, self-signed certificate locally |
| http://localhost:3000 | Redirects to HTTPS |
| https://localhost:3443/api/v1/signing-keys | Public keys for signed records |
| http://localhost:8080/swagger-ui.html | API docs (Spring), dev file only |
| http://localhost:8080/api/v1/securities | The 50-stock universe, dev file only |
| http://localhost:8000/docs | Quant engine docs (FastAPI), dev file only |
| http://localhost:8000/prices/summary | Loaded price history, dev file only |
| http://localhost:3001 | Grafana: the "Rebalancer overview" dashboard |
| http://localhost:9090 | Prometheus |
| http://localhost:16686 | Jaeger: traces from the API (search service `rebalancer-api`) |

Demo logins, all with password `demo1234` (one click each on the sign-in page; in Swagger, log in and press Authorize):
`demo@` (client), `advisor@`, `approver@`, `viewer@` and `admin@rebalancer.local`. To see maker-checker,
propose a rebalance as the client, then sign in as the approver to approve it.

### Fast boot

The API image starts in about 3.5 s instead of 6 s (measured on the same machine, Spring context only):

| Step | What it saves |
| --- | --- |
| Spring AOT (`process-aot` in the build, `-Dspring.aot.enabled=true` at run) | Bean definitions are generated as plain code at build time, so startup skips classpath scanning and condition evaluation. |
| Class data sharing (CDS) | A training run during `docker build` starts the context and dumps every loaded class into `app.jsa`. At run time the JVM maps that file instead of reading and verifying those classes again. This is the biggest win. |
| Extracted jar | The fat jar is unpacked into `app.jar` + `lib/`; plain jars open faster than nested ones, and CDS needs them. |
| Health checks every second while starting | Compose starts the dashboard and seed job as soon as the API answers, instead of up to 10 s later. |

Without Docker, the same flags work on the extracted jar:

```bash
cd api && mvn -q package -DskipTests
java -Djarmode=tools -jar target/rebalancer-api-0.1.0.jar extract --destination target/fast
java -XX:ArchiveClassesAtExit=target/fast/app.jsa -Dspring.context.exit=onRefresh -jar target/fast/rebalancer-api-0.1.0.jar   # once
java -XX:SharedArchiveFile=target/fast/app.jsa -Dspring.aot.enabled=true -jar target/fast/rebalancer-api-0.1.0.jar
```

The next step down would be a GraalVM native image (well under a second), at the cost of much longer
builds and reflection configuration for Hibernate; not worth it for a service that starts once per deploy.

### Without Docker for the apps

```bash
docker compose -f docker-compose.yml -f docker-compose.dev.yml up -d postgres redis
eval "$(./ops/pki/export-dev-certs.sh | grep '^export')"   # Postgres and Redis accept only post-quantum TLS
cd api && mvn spring-boot:run                       # creates the schema via Flyway
cd quant && pip install -r requirements-dev.txt
python -m scripts.seed                               # prices + demo portfolios
uvicorn app.main:app --reload --ssl-certfile ../.pki/quant/tls.crt --ssl-keyfile ../.pki/quant/tls.key \
  --ssl-ca-certs ../.pki/quant/ca.crt --ssl-cert-reqs 2   # the API calls it over mutual TLS
python -m app.worker                                 # solves queued proposals
cd web && npm install && npm run dev               # http://localhost:5173, proxies /api to :8080
```

`export-dev-certs.sh` copies the stack's internal certificates into `.pki/` (git-ignored) and prints
the settings each service needs; it also prints the `psql` and `redis-cli` commands. The unit tests
need none of this: internal TLS is off unless switched on.

### Tests

```bash
cd api && mvn test        # JUnit 5 + Testcontainers (needs Docker)
cd quant && pytest
cd web && npm test        # Vitest + React Testing Library
cd web && npm run e2e     # Playwright + axe against a running, seeded stack
cd api && mvn -Pmutation test-compile pitest:mutationCoverage   # mutation testing on the tax and lot code
k6 run loadtest/propose-and-read.js   # load test against a running stack (see the script header)
```

Beyond example tests there are property-based tests (jqwik, Hypothesis) on lot selection, loss
netting, rounding, the optimizer's hard rules and the trading calendar. A contract test keeps the
Spring DTOs and the engine's committed OpenAPI schema in step. End-to-end tests drive the
maker-checker flow in a real browser with WCAG checks. See [docs/testing.md](testing.md).

### Code quality

CI fails a pull request on any of these, and each runs locally with one command:

| | Lint and style | Bugs and types | Coverage floor (today) |
| --- | --- | --- | --- |
| API | Checkstyle: imports, braces, naming, equals/hashCode (`checkstyle.xml`) | SpotBugs at max effort: null dereferences, leaks, bad format strings (`spotbugs-exclude.xml` explains each exclusion) | JaCoCo: 85% lines, 70% branches (88%, 72%) |
| Quant | ruff lint (pyflakes, bugbear, pyupgrade, import order) and `ruff format` | mypy on `app/` | pytest-cov: 80% (84%) |
| Web | ESLint with typescript-eslint and the React hooks rules | `tsc` strict | Vitest v8: 50% lines, 70% branches (55%, 75%) |

```bash
cd api && mvn verify                                    # tests + Checkstyle + SpotBugs + JaCoCo
cd quant && ruff check . && ruff format --check . && mypy && pytest --cov
cd web && npm run lint && npm run coverage
```

Floors sit just under the current numbers so coverage can only go up. Generated code (Spring AOT
bean definitions, CGLIB proxies) is excluded from both SpotBugs and JaCoCo. `pre-commit install`
runs the ruff and ESLint checks before each commit; `.editorconfig` keeps whitespace the same in
every editor. Turning the tools on found and fixed three possible null unboxings (SpotBugs) and a
dict annotated with the wrong key type in the backtest (mypy).

## Data

* **Universe:** 50 large US stocks across 9 sectors. The benchmark "Large Cap 50" is
  cap-weighted from approximate market caps.
* **Prices:** 3 years of synthetic daily closes from a factor model (market regimes + sector
  factor + stock noise). Same-sector stocks are correlated, so replacements make sense; GOOG and
  GOOGL move together so the wash-sale rule has a "substantially identical" pair. To use real
  prices, run `python -m scripts.fetch_prices` on your machine (Stooq, free) and then
  `python -m scripts.seed --force --csv-dir data/raw`.
* **Demo portfolios:** *Core direct index* ($1M bought in three tranches, 153 lots, many with
  harvestable losses, plus three recent buys to exercise the wash-sale rule) and *Legacy
  concentrated* (five tech stocks with large embedded gains, for the transition feature).

## Build log

| Day | Branch | Scope |
| --- | --- | --- |
| 1 | `feature/day1-foundation` | Layout, Compose, schema, Spring + FastAPI skeletons, seed data |
| 2 | `feature/day2-lot-accounting` | Lot ledger: holdings, lots, FIFO/HIFO selectors, transactional buy/sell with lot closures |
| 3 | `feature/day3-quant-risk-harvest` | Covariance, tracking error, harvest scan with correlated replacements, wash-sale enforcement |
| 4 | `feature/day4-optimizer` | Per-lot tax-aware QP (cvxpy), proposals and approval, frontier, multi-year transition plan |
| 5 | `feature/day5-dashboard` | React dashboard: overview, lot drill-down, harvest, frontier, proposals and approval, transition planner |
| 6 | `feature/day6-backtest-platform` | Backtest and tax alpha, Redis cache, Redis Streams worker, JWT sign-in, Azure DevOps and GitHub Actions CI |
| | `feature/concurrency-locks` | Row locks with a fixed order, portfolio versions, atomic worker claims, stuck-run sweeper |
| | `feature/banking-controls` | Roles in the JWT, maker-checker, hash-chained audit trail, idempotency keys, refresh and revocation, encrypted account number |
| | `feature/tax-logic` | Wash-sale basis adjustment across households, holding-period tacking, ST/LT netting with the $3,000 offset and carryforward, corporate actions |
| | `feature/quant-upgrades` | Trading costs, whole shares, sector limits, exclusions, cash reserve, Ledoit-Wolf and factor risk models, survivorship-free backtest with reconstitution and delistings, threshold trigger, Brinson attribution, charitable giving |
| | `feature/code-quality` | Checkstyle, SpotBugs and JaCoCo floors; ruff, mypy and pytest-cov; ESLint and Vitest coverage; pre-commit and .editorconfig |
| | `feature/scale` | Transactional outbox, dead-letter streams, circuit breaker and retry, nightly review batch with ShedLock, API v2 paging, partitioned prices, read-replica routing, market-data checks, Prometheus, Grafana and tracing |
| | `feature/interview-prep` | Interview prep notes, deployment, backups and recovery (RPO/RTO, blue-green, expand/contract migrations); backtest numbers refreshed |
| | `feature/testing-depth` | Property-based tests (jqwik, Hypothesis), mutation testing (PIT), API-engine contract tests, Playwright end-to-end and axe accessibility tests, React error boundary, Dependabot and Trivy image scan |
| | `feature/ui-redesign` | README rewrite; dark dashboard with client book and switcher, user and role administration; tax savings this year, capital gains budget, needs-attention list, household page and pre-trade checklist |
