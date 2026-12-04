# Architecture

## The pieces

```mermaid
flowchart LR
    user([Client, advisor, approver])
    web[React dashboard<br/>Vite, Tailwind, Recharts]
    api[Spring Boot API<br/>Java 21]
    quant[Quant engine<br/>FastAPI, cvxpy]
    worker[Quant worker<br/>Redis Streams consumer]
    pg[(PostgreSQL<br/>source of truth)]
    redis[(Redis<br/>cache, Streams, token deny-list)]

    user --> web
    web -- "REST + JWT" --> api
    api -- "internal REST<br/>risk, harvest, backtest, analytics" --> quant
    api -- "optimization.requested" --> redis
    redis -- "consumer group quant" --> worker
    worker -- "optimization.completed" --> redis
    api <--> pg
    quant -- "read prices and lots" --> pg
    worker -- "write proposal to optimization_run" --> pg
    api <--> redis
```

| Service | Owns | Never does |
| --- | --- | --- |
| **Spring API** | Users, roles and portfolio membership; lots, trades, lot closures, wash-sale matching, corporate actions; approvals (maker-checker); the audit chain | Maths beyond lot arithmetic |
| **Quant engine** | Covariance and risk models, tracking error, the harvest scan, the optimizer, backtests, attribution, the charity planner | Change lots or trades. It reads, and the worker writes only the proposal JSON |
| **Worker** | Solving queued proposals, one claim at a time | Approve anything |
| **Postgres** | Every fact about money: lots, trades, closures, wash-sale events, audit | |
| **Redis** | Backtest cache (12 h), the event streams, revoked access-token ids | Hold anything that can't be rebuilt |

The split is the main design rule. **Spring owns the money and Python owns the maths.** A bug in the
optimizer can at worst produce a bad proposal, which a second person must approve. It can't move a share.

## Proposing and approving a rebalance

```mermaid
sequenceDiagram
    autonumber
    actor C as Client (maker)
    participant API as Spring API
    participant PG as Postgres
    participant R as Redis Streams
    participant W as Quant worker
    actor A as Approver (checker)

    C->>API: POST /portfolios/15/optimizations {lambdaTax, options}
    API->>PG: INSERT optimization_run (PENDING, params, created_by) + audit PROPOSED
    API->>R: XADD optimization.requested {run_id, options}
    API-->>C: 202 + run (PENDING)
    R->>W: XREADGROUP (or XAUTOCLAIM after a crash)
    W->>PG: UPDATE ... SET status='RUNNING', claimed_by WHERE status='PENDING' (atomic claim)
    W->>PG: read lots, prices, restrictions in one REPEATABLE READ snapshot
    W->>W: solve the QP (two passes for wash sales)
    W->>PG: save result + based_on_version, only if still the owner
    W->>R: XADD optimization.completed
    C->>API: GET /optimizations/{id} (polls until COMPLETED)
    A->>API: POST /optimizations/{id}/approve
    API->>PG: lock the household's portfolios in id order, check version and four-eyes
    API->>PG: sells (lot closures, wash-sale matching), then buys, then APPROVED + audit
    API->>R: XADD trades.executed (after commit)
```

Points worth knowing:

- **Async on purpose.** On the seeded data a solve takes about 0.1 s (154 lots, 50 names), but it
  grows with lots and names, and a real book has thousands of lots. Holding an HTTP thread for
  each solve would cap throughput at the thread pool. 202 plus polling keeps the API responsive,
  and more workers can be added with `--scale quant-worker=3`.
- **At-least-once, made safe.** Redis can deliver a message twice. The claim is one conditional
  `UPDATE`, so only one worker solves a run. A worker that lost its claim can't save its result.
- **Stale proposals are refused.** The run records the portfolio `version` it was solved at. Any
  trade, corporate action or sibling-account wash sale bumps the version, so approving an old
  proposal fails as a whole instead of trading half of it.
- **Maker-checker in two places.** The service refuses self-approval, and a database `CHECK`
  (`run_four_eyes`) refuses it even if the service had a bug.

## Synchronous analytics

Reads that need maths and nothing else go straight through: tracking error, the harvest scan, the
frontier, backtests (cached in Redis), the rebalance check, attribution and the charity planner.
Spring checks the user's access to the portfolio, then forwards to FastAPI over the internal
network. The quant engine is not exposed to the browser.

## Data model

```mermaid
erDiagram
    household ||--o{ portfolio : groups
    app_user ||--o{ portfolio : owns
    household ||--o| household_owner : "owned by"
    app_user ||--o{ household_owner : owns
    app_user ||--o{ portfolio_member : "is a member"
    portfolio ||--o{ portfolio_member : has
    portfolio ||--o{ tax_lot : holds
    portfolio ||--o{ trade : records
    portfolio ||--o{ optimization_run : proposes
    portfolio ||--o{ restricted_security : "can't buy"
    portfolio ||--o{ portfolio_exclusion : "won't hold"
    benchmark ||--o{ portfolio : tracks
    benchmark ||--o{ benchmark_weight : "weights by as_of"
    security ||--o{ benchmark_weight : in
    security ||--o{ price_daily : priced
    security ||--o{ tax_lot : of
    trade ||--o{ lot_closure : closes
    tax_lot ||--o{ lot_closure : "closed by"
    lot_closure ||--o{ wash_sale_event : "loss washed by"
    tax_lot ||--o{ wash_sale_event : "replacement lot"
    security ||--o{ corporate_action : "split, dividend, merger, spin-off"
    corporate_action ||--o{ corporate_action_application : "applied once per portfolio"
    optimization_run ||--o{ trade : "executed as"

    portfolio {
        varchar account_type "TAXABLE or IRA"
        numeric gain_budget "yearly limit on net realised gains"
    }
    tax_lot {
        date acquired_on
        date holding_since "tacked after a wash sale"
        numeric open_qty
        numeric cost_basis_per_share "raised by disallowed losses"
    }
    lot_closure {
        numeric realized_gain
        varchar term "ST or LT"
        numeric disallowed_loss
    }
    optimization_run {
        varchar status "PENDING RUNNING COMPLETED FAILED APPROVED REJECTED"
        jsonb params "lambda and trading options"
        jsonb result "the proposal"
        bigint based_on_version
        bigint created_by "maker"
        bigint decided_by "checker"
    }
```

Not drawn: `audit_event` (append-only, hash-chained), `idempotency_key`, `refresh_token`,
`user_role` and `price_daily`'s columns.

Migrations, in order:

| Migration | Adds |
| --- | --- |
| `V1__core_schema` | Securities, benchmarks, prices, portfolios, lots, trades, closures, runs, restrictions |
| `V2__reference_data` | The 50-stock universe and the benchmark |
| `V3__concurrency` | Portfolio `version`, run claims (`claimed_by`, `claimed_at`, `based_on_version`) |
| `V4__banking_controls` | Roles, membership, audit chain, idempotency keys, refresh tokens, encrypted account number, four-eyes check |
| `V5__tax_logic` | Households, account type, wash-sale policy and events, holding-period tacking, corporate actions |
| `V6__quant_upgrades` | `security.delisted_on`, `portfolio_exclusion` |
| `V7__scale` | Transactional outbox, ShedLock, batch-run log |
| `V8__partition_prices` | `price_daily` partitioned by year |
| `V9__clients_and_admin` | User full name, active flag and last sign-in; household segment and owner; three more demo clients |
| `V10__gain_budget` | `portfolio.gain_budget`: a yearly limit on net realised gains |

## Concurrency in one table

| Risk | Guard |
| --- | --- |
| Two approvals or trades on one household at once | `SELECT ... FOR UPDATE` on every portfolio in the household, always in id order (no deadlock) |
| Approving a proposal solved on old holdings | `based_on_version` against `portfolio.version` |
| Two workers solving one run | Conditional `UPDATE` claim; saves check the owner |
| A worker dies mid-solve | Redis `XAUTOCLAIM` after 60 s; the sweeper re-queues runs stuck for 2 min and fails them after 30 min |
| A client retries a POST after a timeout | `Idempotency-Key` header: the first response is stored for 24 h and replayed |
| Waiting forever on a lock | `lock_timeout = 5s` on every connection |
