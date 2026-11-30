"""Database reads for the quant engine. Read-only except for optimisation results (Day 4)."""

from __future__ import annotations

from dataclasses import dataclass
from datetime import date

import pandas as pd
from sqlalchemy import Connection, text

from app.harvest import Lot, Security, TaxSettings


class NotFound(Exception):
    pass


@dataclass(frozen=True)
class PortfolioInfo:
    portfolio_id: int
    name: str
    benchmark_id: int
    cash: float
    settings: TaxSettings


def latest_price_date(conn: Connection) -> date:
    d = conn.execute(text("SELECT MAX(price_date) FROM price_daily")).scalar_one()
    if d is None:
        raise NotFound("No prices loaded; run the seed job")
    return d


def portfolio(conn: Connection, portfolio_id: int) -> PortfolioInfo:
    row = conn.execute(
        text("SELECT id, name, benchmark_id, cash, tax_rate_st, tax_rate_lt, tlh_threshold_pct "
             "FROM portfolio WHERE id = :id"),
        {"id": portfolio_id},
    ).one_or_none()
    if row is None:
        raise NotFound(f"Portfolio {portfolio_id} not found")
    return PortfolioInfo(row[0], row[1], row[2], float(row[3]),
                         TaxSettings(float(row[4]), float(row[5]), float(row[6])))


def securities(conn: Connection) -> dict[int, Security]:
    rows = conn.execute(text("SELECT id, ticker, sector, wash_sale_group FROM security"))
    return {r[0]: Security(r[0], r[1], r[2], r[3]) for r in rows}


def open_lots(conn: Connection, portfolio_id: int) -> list[Lot]:
    rows = conn.execute(
        text("SELECT id, security_id, acquired_on, open_qty, cost_basis_per_share FROM tax_lot "
             "WHERE portfolio_id = :p AND open_qty > 0"),
        {"p": portfolio_id},
    )
    return [Lot(r[0], r[1], r[2], float(r[3]), float(r[4])) for r in rows]


def price_matrix(conn: Connection, as_of: date, lookback_days: int) -> pd.DataFrame:
    """Adjusted closes, dates x security ids, for the last `lookback_days` trading days up to as_of."""
    df = pd.read_sql(
        text("""
            SELECT security_id, price_date, adj_close FROM price_daily
            WHERE price_date <= :as_of
              AND price_date > (SELECT MIN(d) FROM (SELECT DISTINCT price_date AS d FROM price_daily
                                WHERE price_date <= :as_of ORDER BY d DESC LIMIT :n) t)
        """),
        conn,
        params={"as_of": as_of, "n": lookback_days + 1},
    )
    matrix = df.pivot(index="price_date", columns="security_id", values="adj_close").astype(float)
    return matrix.sort_index()


def prices_on(conn: Connection, as_of: date) -> dict[int, float]:
    """Close for each security on the latest date at or before as_of."""
    rows = conn.execute(
        text("SELECT DISTINCT ON (security_id) security_id, close FROM price_daily "
             "WHERE price_date <= :d ORDER BY security_id, price_date DESC"),
        {"d": as_of},
    )
    return {r[0]: float(r[1]) for r in rows}


def benchmark_weights(conn: Connection, benchmark_id: int) -> pd.Series:
    rows = conn.execute(
        text("SELECT security_id, weight FROM benchmark_weight WHERE benchmark_id = :b "
             "AND as_of = (SELECT MAX(as_of) FROM benchmark_weight WHERE benchmark_id = :b)"),
        {"b": benchmark_id},
    )
    return pd.Series({r[0]: float(r[1]) for r in rows}, dtype=float)


def recent_buys(conn: Connection, portfolio_id: int, since: date) -> dict[int, date]:
    rows = conn.execute(
        text("SELECT security_id, MAX(trade_date) FROM trade WHERE portfolio_id = :p AND side = 'BUY' "
             "AND trade_date >= :since GROUP BY security_id"),
        {"p": portfolio_id, "since": since},
    )
    return {r[0]: r[1] for r in rows}


def restricted(conn: Connection, portfolio_id: int, as_of: date) -> set[int]:
    rows = conn.execute(
        text("SELECT security_id FROM restricted_security WHERE portfolio_id = :p AND until_date >= :d"),
        {"p": portfolio_id, "d": as_of},
    )
    return {r[0] for r in rows}


def current_weights(lots: list[Lot], prices: dict[int, float], cash: float) -> pd.Series:
    """Portfolio weights by security, with cash counted in the denominator (cash has zero weight in the index)."""
    values: dict[int, float] = {}
    for lot in lots:
        values[lot.security_id] = values.get(lot.security_id, 0.0) + lot.open_qty * prices[lot.security_id]
    total = sum(values.values()) + cash
    return pd.Series({k: v / total for k, v in values.items()}, dtype=float) if total > 0 else pd.Series(dtype=float)


def mark_run(conn: Connection, run_id: int, status: str, error: str | None = None) -> None:
    # One bound value used twice must have one SQL type, so cast it: Postgres refuses to guess.
    conn.execute(text("UPDATE optimization_run SET status = CAST(:s AS varchar), error = :e, "
                      "completed_at = CASE WHEN CAST(:s AS varchar) IN ('COMPLETED', 'FAILED') "
                      "THEN now() ELSE completed_at END WHERE id = :id"), {"s": status, "e": error, "id": run_id})


def save_run_result(conn: Connection, run_id: int, result_json: str, te_before: float, te_after: float,
                    tax_cost: float, tax_saved: float) -> None:
    conn.execute(
        text("UPDATE optimization_run SET status = 'COMPLETED', result = CAST(:r AS jsonb), "
             "tracking_error_before = :tb, tracking_error_after = :ta, est_tax_cost = :tc, est_tax_saved = :ts, "
             "completed_at = now(), error = NULL WHERE id = :id"),
        {"r": result_json, "tb": te_before, "ta": te_after, "tc": tax_cost, "ts": tax_saved, "id": run_id},
    )


def price_history(conn: Connection, security_ids: list[int]) -> pd.DataFrame:
    """Every adjusted close we have for these securities, dates x security ids (for backtests)."""
    df = pd.read_sql(
        text("SELECT security_id, price_date, adj_close FROM price_daily WHERE security_id = ANY(:ids)"),
        conn,
        params={"ids": list(security_ids)},
    )
    return df.pivot(index="price_date", columns="security_id", values="adj_close").astype(float).sort_index()


def run_status(conn: Connection, run_id: int) -> str | None:
    return conn.execute(text("SELECT status FROM optimization_run WHERE id = :id"), {"id": run_id}).scalar_one_or_none()
