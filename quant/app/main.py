"""Quant engine: pure maths over prices and lots. Reads the database, writes only proposals."""

from __future__ import annotations

from dataclasses import asdict
from datetime import date, timedelta

import pandas as pd
from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, Field
from sqlalchemy import text

from app import backtest, db, harvest, optimizer, problem, repository, risk

LOOKBACK_DAYS = 252  # one year of trading days for covariance and correlation

app = FastAPI(
    title="Rebalancer Quant Engine",
    version="0.3.0",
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
    with db.snapshot() as conn:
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
    with db.snapshot() as conn:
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
    with db.snapshot() as conn:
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
    with db.snapshot() as conn:
        as_of = repository.latest_price_date(conn)
        corr = risk.correlation(risk.log_returns(repository.price_matrix(conn, as_of, LOOKBACK_DAYS)))
        secs = repository.securities(conn)
    if security_id not in corr.index:
        raise HTTPException(status_code=404, detail=f"Security {security_id} not found")
    row = corr.loc[security_id].drop(security_id).sort_values(ascending=False).head(top)
    return [CorrelatedOut(security_id=int(k), ticker=secs[k].ticker, sector=secs[k].sector,
                          correlation=round(float(v), 4)) for k, v in row.items()]


# ---------------------------------------------------------------- optimisation

DEFAULT_LAMBDAS = [0.0, 0.001, 0.003, 0.01, 0.03, 0.1, 0.3, 1.0]


class OptimizeRequest(PortfolioRequest):
    lambda_tax: float = Field(0.05, ge=0, description="Weight on tax cost versus tracking error squared")
    kappa: float | None = Field(None, ge=0, description="Turnover penalty per unit traded (default 0.0005)")
    gain_budget: float | None = Field(None, description="Cap on net realised gains in dollars")
    run_id: int | None = Field(None, description="If set, the result is saved to optimization_run")


class LotSaleOut(BaseModel):
    lot_id: int
    security_id: int
    ticker: str
    shares: float
    price: float
    cost_basis: float
    realized_gain: float
    term: str


class BuyOut(BaseModel):
    security_id: int
    ticker: str
    shares: float
    price: float
    amount: float


class OptimizeResponse(BaseModel):
    portfolio_id: int
    as_of: date
    lambda_tax: float
    status: str
    message: str
    tracking_error_before: float
    tracking_error_after: float
    est_tax_cost: float
    realized_short_term: float
    realized_long_term: float
    harvested_losses: float
    turnover: float
    cash_after: float
    sells: list[LotSaleOut]
    buys: list[BuyOut]


class FrontierRequest(PortfolioRequest):
    lambdas: list[float] | None = None


class FrontierPoint(BaseModel):
    lambda_tax: float
    tracking_error: float
    est_tax_cost: float
    harvested_losses: float
    turnover: float


class FrontierResponse(BaseModel):
    portfolio_id: int
    as_of: date
    tracking_error_now: float
    points: list[FrontierPoint]


class TransitionRequest(PortfolioRequest):
    annual_gain_budget: float = Field(..., ge=0, description="Net realised gains allowed per year, dollars")
    years: int = Field(3, ge=1, le=10)
    lambda_tax: float = Field(0.01, ge=0)


class TransitionYearOut(BaseModel):
    year: int
    as_of: date
    tracking_error_before: float
    tracking_error_after: float
    realized_gain: float
    est_tax_cost: float
    turnover: float
    trades: int


class TransitionResponse(BaseModel):
    portfolio_id: int
    annual_gain_budget: float
    assumption: str
    years: list[TransitionYearOut]


def _build(conn, req: PortfolioRequest) -> optimizer.Problem:
    try:
        return problem.build(conn, req.portfolio_id, req.as_of)
    except repository.NotFound as e:
        raise _not_found(e) from e


@app.post("/optimize", response_model=OptimizeResponse)
def optimize(req: OptimizeRequest) -> OptimizeResponse:
    """Propose trades that minimise tracking error squared + lambda x tax cost + kappa x turnover.

    The API normally queues runs on the optimization.requested stream for the worker; this
    synchronous endpoint stays for tools, tests and the Swagger page.
    """
    return run_optimization(req)


def run_optimization(req: OptimizeRequest, worker: str | None = None) -> OptimizeResponse:
    """Solve one proposal. With a run_id, the result (or the failure) is written to optimization_run.

    With a worker name, the writes only land while that worker still owns the run (see
    repository.claim_run): a worker that lost its claim must not overwrite the new owner's result.
    """
    engine = db.get_engine()
    try:
        with db.snapshot() as conn:
            prob = _build(conn, req)
        kappa = req.kappa if req.kappa is not None else optimizer.Params.kappa
        result = optimizer.optimize(prob, optimizer.Params(req.lambda_tax, kappa, req.gain_budget))
    except Exception as e:
        if req.run_id is not None:
            message = e.detail if isinstance(e, HTTPException) else str(e)
            with engine.begin() as conn:
                repository.mark_run(conn, req.run_id, "FAILED", str(message)[:2000], owner=worker)
        raise
    response = OptimizeResponse(portfolio_id=req.portfolio_id, as_of=prob.as_of, lambda_tax=req.lambda_tax,
                                **asdict(result))
    if req.run_id is not None:
        with engine.begin() as conn:
            saved = repository.save_run_result(conn, req.run_id, response.model_dump_json(),
                                               result.tracking_error_before, result.tracking_error_after,
                                               result.est_tax_cost, -min(result.est_tax_cost, 0.0),
                                               based_on_version=prob.portfolio_version, owner=worker)
        if not saved:
            raise RunNotOwned(req.run_id)
    return response


class RunNotOwned(Exception):
    """The run was claimed by another worker (or decided) while this one was solving; result discarded."""

    def __init__(self, run_id: int):
        super().__init__(f"run {run_id} is no longer owned by this worker; result discarded")


@app.post("/optimize/frontier", response_model=FrontierResponse)
def frontier(req: FrontierRequest) -> FrontierResponse:
    """The tax-efficient frontier: tracking error against tax cost as lambda varies."""
    with db.snapshot() as conn:
        prob = _build(conn, req)
    points = []
    te_now = None
    for lam in req.lambdas or DEFAULT_LAMBDAS:
        r = optimizer.optimize(prob, optimizer.Params(lambda_tax=lam))
        te_now = r.tracking_error_before
        points.append(FrontierPoint(lambda_tax=lam, tracking_error=r.tracking_error_after,
                                    est_tax_cost=r.est_tax_cost, harvested_losses=r.harvested_losses,
                                    turnover=r.turnover))
    return FrontierResponse(portfolio_id=req.portfolio_id, as_of=prob.as_of, tracking_error_now=te_now or 0.0,
                            points=points)


@app.post("/transition", response_model=TransitionResponse)
def transition(req: TransitionRequest) -> TransitionResponse:
    """Plan a move into the index over several years, realising at most the budget in net gains each year."""
    with db.snapshot() as conn:
        prob = _build(conn, req)
    plan = optimizer.transition(prob, optimizer.Params(lambda_tax=req.lambda_tax, gain_budget=req.annual_gain_budget),
                                req.years)
    return TransitionResponse(
        portfolio_id=req.portfolio_id,
        annual_gain_budget=req.annual_gain_budget,
        assumption="Prices and covariance held flat between years; lots age one year per step.",
        years=[TransitionYearOut(**asdict(y)) for y in plan],
    )


class BacktestRequest(BaseModel):
    portfolio_id: int = Field(description="Uses this portfolio's benchmark and tax rates; holdings are ignored")
    initial_value: float = Field(1_000_000.0, gt=0)
    rebalance_days: int = Field(21, ge=5, le=252, description="Trading days between rebalances")
    lambda_tax: float = Field(1.0, ge=0, le=10)


class TaxYearOut(BaseModel):
    year: int
    realized_short_term: float
    realized_long_term: float
    tax: float


class StrategyOut(BaseModel):
    name: str
    final_value: float
    taxes_paid: float
    after_tax_value: float
    liquidation_tax: float
    after_tax_liquidated: float
    total_return: float
    tracking_error: float
    turnover: float
    trades: int
    harvested_losses: float
    years: list[TaxYearOut]


class BacktestPoint(BaseModel):
    date: date
    naive: float
    tax_aware: float


class BacktestResponse(BaseModel):
    portfolio_id: int
    start: date
    end: date
    years: float
    rebalances: int
    lambda_tax: float
    benchmark_return: float
    naive: StrategyOut
    tax_aware: StrategyOut
    pretax_difference: float
    tax_alpha: float
    tax_alpha_liquidated: float
    assumption: str
    series: list[BacktestPoint] = Field(description="Pre-tax account value, weekly")


@app.post("/backtest", response_model=BacktestResponse)
def run_backtest(req: BacktestRequest) -> BacktestResponse:
    """Naive rebalancer vs the tax-aware optimizer over the stored price history, from cash."""
    with db.snapshot() as conn:
        try:
            info = repository.portfolio(conn, req.portfolio_id)
        except repository.NotFound as e:
            raise _not_found(e) from e
        bench = repository.benchmark_weights(conn, info.benchmark_id)
        prices = repository.price_history(conn, list(bench.index))
        secs = repository.securities(conn)
    config = backtest.Config(initial_value=req.initial_value, rebalance_every=req.rebalance_days,
                             lambda_tax=req.lambda_tax)
    try:
        r = backtest.run(prices, bench, secs, info.settings, config)
    except ValueError as e:
        raise HTTPException(status_code=422, detail=str(e)) from e
    series = [BacktestPoint(date=d, naive=n, tax_aware=t)
              for k, (d, n, t) in enumerate(zip(r.dates, r.naive.values, r.tax_aware.values))
              if k % 5 == 0 or k == len(r.dates) - 1]

    def strategy(s: backtest.StrategyResult) -> StrategyOut:
        return StrategyOut(**{k: v for k, v in asdict(s).items() if k != "values"})

    return BacktestResponse(
        portfolio_id=req.portfolio_id, start=r.start, end=r.end, years=r.years, rebalances=r.rebalances,
        lambda_tax=req.lambda_tax, benchmark_return=r.benchmark_return,
        naive=strategy(r.naive), tax_aware=strategy(r.tax_aware), pretax_difference=r.pretax_difference,
        tax_alpha=r.tax_alpha, tax_alpha_liquidated=r.tax_alpha_liquidated, assumption=backtest.ASSUMPTION,
        series=series,
    )
