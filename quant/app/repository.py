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
    version: int = 0  # bumped by the API on every trade; stored on proposals for the approval check


def latest_price_date(conn: Connection) -> date:
    d = conn.execute(text("SELECT MAX(price_date) FROM price_daily")).scalar_one()
    if d is None:
        raise NotFound("No prices loaded; run the seed job")
    return d


def portfolio(conn: Connection, portfolio_id: int) -> PortfolioInfo:
    row = conn.execute(
        text(
            "SELECT id, name, benchmark_id, cash, tax_rate_st, tax_rate_lt, tlh_threshold_pct, version "
            "FROM portfolio WHERE id = :id"
        ),
        {"id": portfolio_id},
    ).one_or_none()
    if row is None:
        raise NotFound(f"Portfolio {portfolio_id} not found")
    return PortfolioInfo(
        row[0], row[1], row[2], float(row[3]), TaxSettings(float(row[4]), float(row[5]), float(row[6])), int(row[7])
    )


def securities(conn: Connection) -> dict[int, Security]:
    rows = conn.execute(text("SELECT id, ticker, sector, wash_sale_group FROM security"))
    return {r[0]: Security(r[0], r[1], r[2], r[3]) for r in rows}


def open_lots(conn: Connection, portfolio_id: int) -> list[Lot]:
    rows = conn.execute(
        text(
            "SELECT id, security_id, holding_since, open_qty, cost_basis_per_share FROM tax_lot "
            "WHERE portfolio_id = :p AND open_qty > 0"
        ),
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
        text(
            "SELECT DISTINCT ON (security_id) security_id, close FROM price_daily "
            "WHERE price_date <= :d ORDER BY security_id, price_date DESC"
        ),
        {"d": as_of},
    )
    return {r[0]: float(r[1]) for r in rows}


def benchmark_weights(conn: Connection, benchmark_id: int) -> pd.Series:
    rows = conn.execute(
        text(
            "SELECT security_id, weight FROM benchmark_weight WHERE benchmark_id = :b "
            "AND as_of = (SELECT MAX(as_of) FROM benchmark_weight WHERE benchmark_id = :b)"
        ),
        {"b": benchmark_id},
    )
    return pd.Series({r[0]: float(r[1]) for r in rows}, dtype=float)


def recent_buys(conn: Connection, portfolio_id: int, since: date) -> dict[int, date]:
    rows = conn.execute(
        text(
            "SELECT security_id, MAX(trade_date) FROM trade WHERE portfolio_id = :p AND side = 'BUY' "
            "AND trade_date >= :since GROUP BY security_id"
        ),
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


def mark_run(conn: Connection, run_id: int, status: str, error: str | None = None, owner: str | None = None) -> None:
    """Set a run's status. With an owner, only while that worker holds the claim and the run is RUNNING."""
    # One bound value used twice must have one SQL type, so cast it: Postgres refuses to guess.
    sql = (
        "UPDATE optimization_run SET status = CAST(:s AS varchar), error = :e, "
        "completed_at = CASE WHEN CAST(:s AS varchar) IN ('COMPLETED', 'FAILED') "
        "THEN now() ELSE completed_at END WHERE id = :id"
    )
    params = {"s": status, "e": error, "id": run_id}
    if owner is not None:
        sql += " AND status = 'RUNNING' AND claimed_by = :owner"
        params["owner"] = owner
    conn.execute(text(sql), params)


def fail_open_run(conn: Connection, run_id: int, error: str) -> bool:
    """Fail a run only if nobody finished or decided it: never overwrite a COMPLETED or APPROVED run."""
    result = conn.execute(
        text(
            "UPDATE optimization_run SET status = 'FAILED', error = :e, completed_at = now() "
            "WHERE id = :id AND status IN ('PENDING', 'RUNNING')"
        ),
        {"e": error, "id": run_id},
    )
    return result.rowcount == 1


def claim_run(conn: Connection, run_id: int, worker: str, stale_after_s: int) -> bool:
    """Atomically take ownership of a run. True if this worker now owns it.

    One conditional UPDATE, so it is safe without any explicit lock: if two workers race, Postgres
    row-locks the row for the first UPDATE, the second waits, then re-checks the WHERE clause against
    the committed row (now RUNNING with a fresh claim) and matches nothing. A RUNNING run whose claim
    is older than stale_after_s belonged to a worker that died, and can be taken over.
    """
    row = conn.execute(
        text(
            "UPDATE optimization_run SET status = 'RUNNING', claimed_by = :w, claimed_at = now() "
            "WHERE id = :id AND (status = 'PENDING' OR (status = 'RUNNING' "
            "AND claimed_at < now() - make_interval(secs => :stale))) RETURNING id"
        ),
        {"w": worker, "id": run_id, "stale": stale_after_s},
    ).first()
    return row is not None


def save_run_result(
    conn: Connection,
    run_id: int,
    result_json: str,
    te_before: float,
    te_after: float,
    tax_cost: float,
    tax_saved: float,
    based_on_version: int | None = None,
    owner: str | None = None,
    signed: tuple | None = None,
) -> bool:
    """Store a solved proposal. With an owner, only if that worker still holds the claim. True if stored.

    signed = (exact signed bytes, ML-DSA signature, key id) from signing.sign_result: the API checks
    it before showing or approving the proposal.
    """
    envelope, signature, key_id = signed if signed else (None, None, None)
    sql = (
        "UPDATE optimization_run SET status = 'COMPLETED', result = CAST(:r AS jsonb), "
        "tracking_error_before = :tb, tracking_error_after = :ta, est_tax_cost = :tc, est_tax_saved = :ts, "
        "based_on_version = :v, result_signed = :rs, result_signature = :sig, result_key_id = :kid, "
        "completed_at = now(), error = NULL WHERE id = :id"
    )
    params = {
        "rs": envelope,
        "sig": signature,
        "kid": key_id,
        "r": result_json,
        "tb": te_before,
        "ta": te_after,
        "tc": tax_cost,
        "ts": tax_saved,
        "v": based_on_version,
        "id": run_id,
    }
    if owner is not None:
        sql += " AND status = 'RUNNING' AND claimed_by = :owner"
        params["owner"] = owner
    return conn.execute(text(sql), params).rowcount == 1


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


def benchmark_schedule(conn: Connection, benchmark_id: int) -> list[tuple[date, pd.Series]]:
    """Every dated weight set of a benchmark, oldest first: its point-in-time membership."""
    df = pd.read_sql(
        text("SELECT as_of, security_id, weight FROM benchmark_weight WHERE benchmark_id = :b"),
        conn,
        params={"b": benchmark_id},
    )
    return [(d, g.set_index("security_id")["weight"].astype(float)) for d, g in df.groupby("as_of", sort=True)]


def delistings(conn: Connection) -> dict[int, date]:
    rows = conn.execute(text("SELECT id, delisted_on FROM security WHERE delisted_on IS NOT NULL"))
    return {r[0]: r[1] for r in rows}


def exclusions(conn: Connection, portfolio_id: int) -> set[int]:
    rows = conn.execute(
        text("SELECT security_id FROM portfolio_exclusion WHERE portfolio_id = :p"), {"p": portfolio_id}
    )
    return {r[0] for r in rows}


def holdings_at(conn: Connection, portfolio_id: int, day: date) -> dict[int, float]:
    """Shares held at the close of `day`: today's open lots with every later trade undone."""
    rows = conn.execute(
        text("""
            SELECT security_id, SUM(qty) FROM (
                SELECT security_id, open_qty AS qty FROM tax_lot WHERE portfolio_id = :p AND open_qty > 0
                UNION ALL
                SELECT security_id, CASE side WHEN 'BUY' THEN -quantity ELSE quantity END
                FROM trade WHERE portfolio_id = :p AND trade_date > :d
            ) t GROUP BY security_id HAVING SUM(qty) > 1e-9
        """),
        {"p": portfolio_id, "d": day},
    )
    return {r[0]: float(r[1]) for r in rows}


def adj_closes_on(conn: Connection, day: date) -> dict[int, float]:
    """Adjusted close for each security on the latest date at or before `day` (for period returns)."""
    rows = conn.execute(
        text(
            "SELECT DISTINCT ON (security_id) security_id, adj_close FROM price_daily "
            "WHERE price_date <= :d ORDER BY security_id, price_date DESC"
        ),
        {"d": day},
    )
    return {r[0]: float(r[1]) for r in rows}
