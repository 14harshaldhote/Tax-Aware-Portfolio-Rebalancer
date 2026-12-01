"""Load price history and two demo portfolios into Postgres. Safe to run twice: skips if prices exist.

    python -m scripts.seed                      # synthetic prices (default, works offline)
    python -m scripts.seed --csv-dir data/raw   # real prices downloaded by scripts/fetch_prices.py
    python -m scripts.seed --force              # wipe prices, lots and trades, then reload

Run after the Spring API has started once, because Flyway in the API creates the schema.
"""

from __future__ import annotations

import argparse
from datetime import date, timedelta
from pathlib import Path

import numpy as np
import pandas as pd
from sqlalchemy import Connection, text

from app import events
from app.data.synthetic import SecurityInfo, generate_prices
from app.db import get_engine

YEARS_OF_HISTORY = 3
CORE_PORTFOLIO_VALUE = 1_000_000.0
LEGACY_PORTFOLIO_VALUE = 750_000.0
LEGACY_TICKERS = ["AAPL", "MSFT", "NVDA", "AMZN", "GOOGL"]
TRADING_YEAR = 252
LEGACY_BASIS_FRACTION = 0.45


def last_business_day(today: date) -> date:
    while today.weekday() >= 5:
        today -= timedelta(days=1)
    return today


def load_securities(conn: Connection) -> pd.DataFrame:
    return pd.read_sql(text("SELECT id, ticker, sector, wash_sale_group FROM security ORDER BY id"), conn)


def read_csv_prices(csv_dir: Path, tickers: list[str]) -> pd.DataFrame:
    """Read Stooq-style CSVs (Date,Open,High,Low,Close,Volume). Stooq closes are split-adjusted."""
    frames = []
    for ticker in tickers:
        path = csv_dir / f"{ticker.replace('.', '-').lower()}.csv"
        if not path.exists():
            raise FileNotFoundError(f"Missing price file for {ticker}: {path}")
        df = pd.read_csv(path, parse_dates=["Date"])
        frames.append(
            pd.DataFrame(
                {"ticker": ticker, "price_date": df["Date"].dt.date, "close": df["Close"], "adj_close": df["Close"]}
            )
        )
    return pd.concat(frames, ignore_index=True)


def insert_prices(conn: Connection, prices: pd.DataFrame, securities: pd.DataFrame) -> int:
    ids = dict(zip(securities["ticker"], securities["id"]))
    rows = prices.assign(security_id=prices["ticker"].map(ids))[["security_id", "price_date", "close", "adj_close"]]
    conn.execute(
        text(
            "INSERT INTO price_daily (security_id, price_date, close, adj_close) "
            "VALUES (:security_id, :price_date, :close, :adj_close)"
        ),
        rows.to_dict("records"),
    )
    return len(rows)


def _insert_lot(
    conn: Connection, portfolio_id: int, security_id: int, day: date, qty: float, price: float, reason: str
) -> None:
    conn.execute(
        text(
            "INSERT INTO tax_lot (portfolio_id, security_id, acquired_on, quantity, open_qty, cost_basis_per_share) "
            "VALUES (:p, :s, :d, :q, :q, :c)"
        ),
        {"p": portfolio_id, "s": security_id, "d": day, "q": qty, "c": price},
    )
    conn.execute(
        text(
            "INSERT INTO trade (portfolio_id, security_id, side, quantity, price, trade_date, reason) "
            "VALUES (:p, :s, 'BUY', :q, :c, :d, :r)"
        ),
        {"p": portfolio_id, "s": security_id, "d": day, "q": qty, "c": price, "r": reason},
    )


def create_portfolio(conn: Connection, name: str, cash: float) -> int:
    return conn.execute(
        text(
            "INSERT INTO portfolio (owner_id, name, benchmark_id, cash) "
            "SELECT u.id, :name, b.id, :cash FROM app_user u, benchmark b "
            "WHERE u.email = 'demo@rebalancer.local' AND b.code = 'LC50' RETURNING id"
        ),
        {"name": name, "cash": cash},
    ).scalar_one()


def seed_core_portfolio(
    conn: Connection, prices: pd.DataFrame, securities: pd.DataFrame, rng: np.random.Generator
) -> int:
    """A $1M direct-indexed portfolio bought in three tranches, so lots differ in basis and holding period.

    Tranche 1 (50%) on the first day, tranche 2 (30%) at a random date in the first two years,
    tranche 3 (20%) at a random date in the last year. Three small buys in the last 20 days give
    the wash-sale checker something to block.
    """
    pid = create_portfolio(conn, "Core direct index", cash=5_000.0)
    weights = pd.read_sql(
        text(
            "SELECT security_id, weight FROM benchmark_weight bw JOIN benchmark b ON b.id = bw.benchmark_id "
            "WHERE b.code = 'LC50'"
        ),
        conn,
    )
    weight = dict(zip(weights["security_id"], weights["weight"].astype(float)))
    days = sorted(prices["price_date"].unique())
    n = len(days)
    px = prices.pivot(index="price_date", columns="ticker", values="close")

    for sec in securities.itertuples():
        target_value = CORE_PORTFOLIO_VALUE * weight[sec.id]
        tranche_days = [days[0], days[rng.integers(40, n - TRADING_YEAR)], days[rng.integers(n - TRADING_YEAR, n - 30)]]
        for share, day in zip([0.5, 0.3, 0.2], tranche_days):
            price = float(px.at[day, sec.ticker])
            qty = round(target_value * share / price, 4)
            _insert_lot(conn, pid, sec.id, day, qty, price, "INITIAL")

    for sec in securities.sample(3, random_state=int(rng.integers(0, 10_000))).itertuples():
        day = days[rng.integers(n - 15, n - 1)]
        price = float(px.at[day, sec.ticker])
        _insert_lot(conn, pid, sec.id, day, round(2_000 / price, 4), price, "MANUAL")
    return pid


def seed_legacy_portfolio(conn: Connection, prices: pd.DataFrame, securities: pd.DataFrame) -> int:
    """A concentrated portfolio of five tech stocks bought years ago: the transition use case.

    The lots pre-date the price history, so their basis is set to LEGACY_BASIS_FRACTION of the
    first available price: large embedded gains, which is what makes a transition expensive.
    """
    pid = create_portfolio(conn, "Legacy concentrated", cash=0.0)
    first_day = min(prices["price_date"])
    acquired = first_day - timedelta(days=365 * 5)
    ids = dict(zip(securities["ticker"], securities["id"]))
    for ticker in LEGACY_TICKERS:
        price = float(prices[(prices["ticker"] == ticker) & (prices["price_date"] == first_day)]["close"].iloc[0])
        qty = round(LEGACY_PORTFOLIO_VALUE / len(LEGACY_TICKERS) / price, 4)
        _insert_lot(conn, pid, ids[ticker], acquired, qty, round(price * LEGACY_BASIS_FRACTION, 2), "INITIAL")
    return pid


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--csv-dir", type=Path, help="Folder of real price CSVs instead of synthetic data")
    parser.add_argument("--end", type=date.fromisoformat, help="Last price date (default: last business day)")
    parser.add_argument("--force", action="store_true", help="Delete existing prices, lots and trades first")
    args = parser.parse_args()

    engine = get_engine()
    with engine.begin() as conn:
        existing = conn.execute(text("SELECT COUNT(*) FROM price_daily")).scalar_one()
        if existing and not args.force:
            print(f"price_daily already has {existing} rows; nothing to do (use --force to reload).")
            return
        if args.force:
            for table in [
                "lot_closure",
                "trade",
                "restricted_security",
                "optimization_run",
                "tax_lot",
                "portfolio",
                "price_daily",
            ]:
                conn.execute(text(f"DELETE FROM {table}"))

        securities = load_securities(conn)
        if args.csv_dir:
            prices = read_csv_prices(args.csv_dir, list(securities["ticker"]))
            end = max(prices["price_date"])
            prices = prices[prices["price_date"] >= end - timedelta(days=365 * YEARS_OF_HISTORY)]
        else:
            end = args.end or last_business_day(date.today() - timedelta(days=1))
            start = end - timedelta(days=365 * YEARS_OF_HISTORY)
            # pandas reads SQL NULL as NaN, which is truthy: convert to None so only real groups count.
            infos = [
                SecurityInfo(r.ticker, r.sector, r.wash_sale_group if isinstance(r.wash_sale_group, str) else None)
                for r in securities.itertuples()
            ]
            prices = generate_prices(infos, start, end)

        n_prices = insert_prices(conn, prices, securities)
        rng = np.random.default_rng(7)
        core = seed_core_portfolio(conn, prices, securities, rng)
        legacy = seed_legacy_portfolio(conn, prices, securities)
        n_lots = conn.execute(text("SELECT COUNT(*) FROM tax_lot")).scalar_one()

    print(
        f"Loaded {n_prices} prices for {len(securities)} securities, {prices['price_date'].min()} to "
        f"{prices['price_date'].max()}."
    )
    print(f"Created portfolios {core} (Core direct index) and {legacy} (Legacy concentrated) with {n_lots} lots.")
    # Tell the API that prices changed so it drops cached backtests. Best effort: the cache TTL covers a miss.
    events.publish_quietly(
        events.PRICES_LOADED,
        {
            "rows": n_prices,
            "first_date": prices["price_date"].min(),
            "last_date": prices["price_date"].max(),
            "source": "seed",
        },
    )


if __name__ == "__main__":
    main()
