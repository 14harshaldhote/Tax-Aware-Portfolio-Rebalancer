"""Quant engine: pure maths over prices and lots. Reads the database, writes only proposals."""

from __future__ import annotations

from dataclasses import asdict
from datetime import date, timedelta

import pandas as pd
from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, Field
from sqlalchemy import text

from app import db, harvest, repository, risk

LOOKBACK_DAYS = 252  # one year of trading days for covariance and correlation

app = FastAPI(
    title="Rebalancer Quant Engine",
    version="0.2.0",
    description="Risk, tax-loss harvesting and optimisation. Internal service: called by the Spring API only.",
)


class Health(BaseModel):
    status: str
    database: str


class PriceSummary(BaseModel):
    securities: int
    rows: int
    first_date: str | None
    last_date: str | None


class PortfolioRequest(BaseModel):
    portfolio_id: int
    as_of: date | None = Field(None, description="Defaults to the latest price date")


class TrackingErrorRequest(PortfolioRequest):
    weights: dict[int, float] | None = Field(
        None, description="Security id -> weight. Omit to use the portfolio's current weights."
    )


class TrackingErrorResponse(BaseModel):
    portfolio_id: int
    as_of: date
    tracking_error: float
    portfolio_volatility: float
    benchmark_volatility: float
    names_held: int
    cash_weight: float


class HarvestLotOut(BaseModel):
    lot_id: int
    acquired_on: date
    open_qty: float
    cost_basis: float
    loss: float
    loss_pct: float
    term: str
    tax_saved: float


class ReplacementOut(BaseModel):
    security_id: int
    ticker: str
    correlation: float


class OpportunityOut(BaseModel):
    security_id: int
    ticker: str
    sector: str
    price: float
    lots: list[HarvestLotOut]
    total_loss: float
    tax_saved: float
    wash_sale_blocked: bool
    wash_sale_reason: str | None
    replacements: list[ReplacementOut]


class HarvestScanResponse(BaseModel):
    portfolio_id: int
    as_of: date
    threshold_pct: float
    opportunities: list[OpportunityOut]
    total_harvestable_loss: float
    total_tax_saved: float


class CorrelatedOut(BaseModel):
    security_id: int
    ticker: str
    sector: str
    correlation: float


def _not_found(e: repository.NotFound) -> HTTPException:
    return HTTPException(status_code=404, detail=str(e))


@app.get("/health", response_model=Health)
def health() -> Health:
    up = db.database_is_up()
    return Health(status="ok" if up else "degraded", database="up" if up else "down")


@app.get("/prices/summary", response_model=PriceSummary)
def price_summary() -> PriceSummary:
    """How much price history is loaded. Handy to confirm the seed or nightly ingest ran."""
    with db.get_engine().connect() as conn:
        row = conn.execute(
            text("SELECT COUNT(DISTINCT security_id), COUNT(*), MIN(price_date), MAX(price_date) FROM price_daily")
        ).one()
    return PriceSummary(
        securities=row[0], rows=row[1],
        first_date=row[2].isoformat() if row[2] else None,
        last_date=row[3].isoformat() if row[3] else None,
    )


@app.post("/risk/tracking-error", response_model=TrackingErrorResponse)
def tracking_error(req: TrackingErrorRequest) -> TrackingErrorResponse:
    """Ex-ante tracking error of the current (or given) weights against the portfolio's benchmark."""
    with db.get_engine().connect() as conn:
        try:
            info = repository.portfolio(conn, req.portfolio_id)
            as_of = req.as_of or repository.latest_price_date(conn)
        except repository.NotFound as e:
            raise _not_found(e) from e
        cov = risk.covariance(risk.log_returns(repository.price_matrix(conn, as_of, LOOKBACK_DAYS)))
        bench = repository.benchmark_weights(conn, info.benchmark_id)
        if req.weights is not None:
            weights = pd.Series(req.weights, dtype=float)
        else:
            weights = repository.current_weights(
                repository.open_lots(conn, req.portfolio_id), repository.prices_on(conn, as_of), info.cash)
    return TrackingErrorResponse(
        portfolio_id=req.portfolio_id,
        as_of=as_of,
        tracking_error=round(risk.tracking_error(weights, bench, cov), 6),
        portfolio_volatility=round(risk.volatility(weights, cov), 6),
        benchmark_volatility=round(risk.volatility(bench, cov), 6),
        names_held=int((weights > 0).sum()),
        cash_weight=round(max(0.0, 1.0 - float(weights.sum())), 6),
    )


@app.post("/harvest/scan", response_model=HarvestScanResponse)
def harvest_scan(req: PortfolioRequest) -> HarvestScanResponse:
    """Lots whose loss beats the portfolio's threshold, the tax each would save, wash-sale status and
    the three most correlated same-sector replacements."""
    with db.get_engine().connect() as conn:
        try:
            info = repository.portfolio(conn, req.portfolio_id)
            as_of = req.as_of or repository.latest_price_date(conn)
        except repository.NotFound as e:
            raise _not_found(e) from e
        corr = risk.correlation(risk.log_returns(repository.price_matrix(conn, as_of, LOOKBACK_DAYS)))
        opportunities = harvest.scan(
            lots=repository.open_lots(conn, req.portfolio_id),
            prices=repository.prices_on(conn, as_of),
            securities=repository.securities(conn),
            settings=info.settings,
            as_of=as_of,
            corr=corr,
            recent_buys=repository.recent_buys(conn, req.portfolio_id, as_of - timedelta(days=harvest.WASH_SALE_DAYS)),
            restricted_ids=repository.restricted(conn, req.portfolio_id, as_of),
        )
    return HarvestScanResponse(
        portfolio_id=req.portfolio_id,
        as_of=as_of,
        threshold_pct=info.settings.threshold_pct,
        opportunities=[OpportunityOut(**asdict(o)) for o in opportunities],
        total_harvestable_loss=round(sum(o.total_loss for o in opportunities if not o.wash_sale_blocked), 2),
        total_tax_saved=round(sum(o.tax_saved for o in opportunities if not o.wash_sale_blocked), 2),
    )


@app.get("/risk/correlations/{security_id}", response_model=list[CorrelatedOut])
def correlated(security_id: int, top: int = 5) -> list[CorrelatedOut]:
    """The most correlated other securities over the last year, across all sectors."""
    with db.get_engine().connect() as conn:
        as_of = repository.latest_price_date(conn)
        corr = risk.correlation(risk.log_returns(repository.price_matrix(conn, as_of, LOOKBACK_DAYS)))
        secs = repository.securities(conn)
    if security_id not in corr.index:
        raise HTTPException(status_code=404, detail=f"Security {security_id} not found")
    row = corr.loc[security_id].drop(security_id).sort_values(ascending=False).head(top)
    return [CorrelatedOut(security_id=int(k), ticker=secs[k].ticker, sector=secs[k].sector,
                          correlation=round(float(v), 4)) for k, v in row.items()]
