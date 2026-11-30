# Tax-Aware Portfolio Rebalancer

Rebalances a direct-indexed equity portfolio while managing taxes: lot-level accounting
(FIFO/HIFO), tax-loss harvesting with correlated replacements, wash-sale enforcement, and an
optimizer that trades tracking error against tax cost. A backtest reports the tax alpha against a
naive rebalancer.

> Portfolio project. Tax rules are simplified (flat rates, no netting rules, no state tax) and
> prices are synthetic by default. Not investment or tax advice.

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

## Repository layout

| Path | What |
| --- | --- |
| `api/` | Spring Boot 3 service. Flyway migrations in `src/main/resources/db/migration`. |
| `quant/` | FastAPI quant engine, synthetic price generator, seed and price-fetch scripts. |
| `web/` | React + TypeScript + Tailwind dashboard (Vite, Recharts, Vitest). |
| `docker-compose.yml` | Postgres, Redis, API, quant engine and a one-shot seed job. |

## Run it

```bash
docker compose up --build
```

| URL | What |
| --- | --- |
| http://localhost:3000 | Dashboard (React) |
| http://localhost:8080/swagger-ui.html | API docs (Spring) |
| http://localhost:8080/api/v1/securities | The 50-stock universe |
| http://localhost:8000/docs | Quant engine docs (FastAPI) |
| http://localhost:8000/prices/summary | Loaded price history |

Demo login (used from Day 6): `demo@rebalancer.local` / `demo1234`.

### Without Docker for the apps

```bash
docker compose up -d postgres redis
cd api && mvn spring-boot:run                       # creates the schema via Flyway
cd quant && pip install -r requirements-dev.txt
python -m scripts.seed                               # prices + demo portfolios
uvicorn app.main:app --reload
cd web && npm install && npm run dev               # http://localhost:5173, proxies /api to :8080
```

### Tests

```bash
cd api && mvn test        # JUnit 5 + Testcontainers (needs Docker)
cd quant && pytest
cd web && npm test        # Vitest + React Testing Library
```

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
