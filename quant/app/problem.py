"""Builds an optimizer Problem for a portfolio from the database."""

from __future__ import annotations

from datetime import date, timedelta

import numpy as np
from sqlalchemy import Connection

from app import repository, risk
from app.harvest import WASH_SALE_DAYS
from app.optimizer import Problem

LOOKBACK_DAYS = 252


def build(conn: Connection, portfolio_id: int, as_of: date | None = None, risk_model: str = "ledoit_wolf") -> Problem:
    """Read everything the optimizer needs. Call inside db.snapshot() so all reads agree."""
    info = repository.portfolio(conn, portfolio_id)
    as_of = as_of or repository.latest_price_date(conn)
    bench = repository.benchmark_weights(conn, info.benchmark_id)
    lots = repository.open_lots(conn, portfolio_id)
    cov_df = risk.estimate(risk.log_returns(repository.price_matrix(conn, as_of, LOOKBACK_DAYS)), risk_model)
    # Universe = benchmark names plus anything held; covariance must cover all of them.
    universe = sorted(set(bench.index) | {lot.security_id for lot in lots})
    cov_df = cov_df.reindex(index=universe, columns=universe)
    if cov_df.isna().any().any():
        raise repository.NotFound("Missing price history for part of the universe")
    prices = repository.prices_on(conn, as_of)
    return Problem(
        security_ids=universe,
        prices=np.array([prices[s] for s in universe]),
        benchmark=bench.reindex(universe, fill_value=0.0).to_numpy(),
        cov=cov_df.to_numpy(),
        lots=lots,
        cash=info.cash,
        settings=info.settings,
        as_of=as_of,
        securities=repository.securities(conn),
        restricted_ids=repository.restricted(conn, portfolio_id, as_of),
        recently_bought_ids=set(repository.recent_buys(conn, portfolio_id, as_of - timedelta(days=WASH_SALE_DAYS))),
        portfolio_version=info.version,
    )
