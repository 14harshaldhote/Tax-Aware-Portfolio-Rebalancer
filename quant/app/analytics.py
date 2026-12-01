"""Portfolio analytics that sit around the optimizer: when to rebalance, where returns came from,
and which lots to give to charity. Pure functions over plain inputs, testable without a database.
"""

from __future__ import annotations

import math
from dataclasses import dataclass
from datetime import date

import numpy as np
import pandas as pd

from app.harvest import Lot, Security, TaxSettings, term

# ---------------------------------------------------------------------------------- rebalance trigger


@dataclass
class TriggerCheck:
    should_rebalance: bool
    reasons: list[str]
    tracking_error: float
    max_drift: float  # largest |weight - benchmark weight|
    max_drift_ticker: str | None
    harvestable_loss: float  # sum of lot losses at or beyond the harvest threshold (negative)
    cash_weight: float


def rebalance_check(
    weights: pd.Series,
    benchmark: pd.Series,
    cov: pd.DataFrame,
    lots: list[Lot],
    prices: dict[int, float],
    cash_weight: float,
    securities: dict[int, Security],
    settings: TaxSettings,
    te_limit: float = 0.015,
    drift_limit: float = 0.01,
    loss_floor: float = 1000.0,
    cash_limit: float = 0.02,
) -> TriggerCheck:
    """Threshold rebalancing: trade when something is worth fixing, not because the calendar says so.

    Calendar rebalancing trades every month whether or not anything moved, which costs spread and
    realises gains for nothing. A threshold policy checks daily and acts when tracking error,
    a single name's drift, idle cash or a harvestable loss crosses a limit.
    """
    idx = cov.index
    active = weights.reindex(idx, fill_value=0.0) - benchmark.reindex(idx, fill_value=0.0)
    te = float(np.sqrt(max(active.to_numpy() @ cov.to_numpy() @ active.to_numpy(), 0.0)))
    drift_id = active.abs().idxmax() if len(active) else None
    drift = float(abs(active[drift_id])) if drift_id is not None else 0.0
    loss = 0.0
    for lot in lots:
        price = prices[lot.security_id]
        if lot.cost_basis > 0 and (price - lot.cost_basis) / lot.cost_basis <= -settings.threshold_pct:
            loss += (price - lot.cost_basis) * lot.open_qty
    reasons = []
    if te > te_limit:
        reasons.append(f"tracking error {te:.2%} is above {te_limit:.2%}")
    if drift > drift_limit and drift_id is not None:
        ticker = securities[drift_id].ticker
        reasons.append(f"{ticker} is {drift:.2%} off its benchmark weight (limit {drift_limit:.2%})")
    if -loss >= loss_floor:
        reasons.append(f"${-loss:,.0f} of losses can be harvested")
    if cash_weight > cash_limit:
        reasons.append(f"{cash_weight:.1%} of the account is idle cash (limit {cash_limit:.1%})")
    return TriggerCheck(
        bool(reasons),
        reasons,
        round(te, 6),
        round(drift, 6),
        securities[drift_id].ticker if drift_id is not None else None,
        round(loss, 2),
        round(cash_weight, 6),
    )


# ---------------------------------------------------------------------------------- Brinson attribution


@dataclass
class SectorAttribution:
    sector: str
    portfolio_weight: float
    benchmark_weight: float
    portfolio_return: float
    benchmark_return: float
    allocation: float  # (wp - wb) * (Rb_sector - Rb_total): over/underweighting the right sectors
    selection: float  # wb * (Rp_sector - Rb_sector): picking better names inside a sector
    interaction: float  # (wp - wb) * (Rp_sector - Rb_sector)


@dataclass
class Attribution:
    start: date
    end: date
    portfolio_return: float
    benchmark_return: float
    active_return: float  # = sum of allocation + selection + interaction
    sectors: list[SectorAttribution]


def brinson(
    weights: pd.Series,
    benchmark: pd.Series,
    returns: pd.Series,
    securities: dict[int, Security],
    start: date,
    end: date,
) -> Attribution:
    """Brinson-Fachler attribution of one period's active return to sector bets.

    weights and benchmark are start-of-period weights by security id (summing to 1 over stocks);
    returns are each security's total return over the period. The three effects add up exactly
    to the active return, which is the check that the decomposition is right.
    """
    ids = sorted(set(weights.index) | set(benchmark.index))
    wp = weights.reindex(ids, fill_value=0.0)
    wb = benchmark.reindex(ids, fill_value=0.0)
    r = returns.reindex(ids, fill_value=0.0)
    rb_total = float((wb * r).sum())
    rp_total = float((wp * r).sum())
    out = []
    sectors = sorted({securities[i].sector for i in ids})
    for sector in sectors:
        members = [i for i in ids if securities[i].sector == sector]
        wps, wbs = float(wp[members].sum()), float(wb[members].sum())
        rps = float((wp[members] * r[members]).sum() / wps) if wps > 0 else 0.0
        rbs = float((wb[members] * r[members]).sum() / wbs) if wbs > 0 else 0.0
        if wps == 0:
            rps = rbs  # no holding: no selection effect to speak of
        out.append(
            SectorAttribution(
                sector,
                round(wps, 6),
                round(wbs, 6),
                round(rps, 6),
                round(rbs, 6),
                round((wps - wbs) * (rbs - rb_total), 6),
                round(wbs * (rps - rbs), 6),
                round((wps - wbs) * (rps - rbs), 6),
            )
        )
    return Attribution(
        start,
        end,
        round(rp_total, 6),
        round(rb_total, 6),
        round(rp_total - rb_total, 6),
        sorted(out, key=lambda a: -abs(a.allocation + a.selection + a.interaction)),
    )


# ---------------------------------------------------------------------------------- charitable giving


@dataclass
class DonationLot:
    lot_id: int
    security_id: int
    ticker: str
    acquired_on: date
    shares: float
    market_value: float
    unrealized_gain: float
    tax_avoided: float  # the capital-gains tax a sale would have cost


@dataclass
class DonationPlan:
    target: float
    donated_value: float
    tax_avoided: float
    lots: list[DonationLot]
    note: str


def charity_plan(
    lots: list[Lot],
    prices: dict[int, float],
    securities: dict[int, Security],
    settings: TaxSettings,
    amount: float,
    as_of: date,
) -> DonationPlan:
    """Give appreciated shares instead of cash.

    Donating a long-term lot to a charity (or donor-advised fund) gives the same deduction as cash at
    market value, and the embedded gain is never taxed. So the best lots to give are long-term ones
    with the most gain per dollar; giving the cash instead and keeping those lots would leave that
    tax to be paid later. Short-term lots only deduct their cost, so they are skipped. The cash that
    would have gone to the charity can buy the same names back at today's price, which resets their
    basis upward (a gain doesn't trigger the wash-sale rule).
    """
    candidates = []
    for lot in lots:
        price = prices[lot.security_id]
        if term(lot.acquired_on, as_of) != "LT" or price <= lot.cost_basis:
            continue
        candidates.append(((price - lot.cost_basis) / price, lot, price))
    candidates.sort(key=lambda c: (-c[0], c[1].lot_id))
    left = amount
    chosen = []
    for _gain_frac, lot, price in candidates:
        if left <= 0.005:
            break
        shares = min(lot.open_qty, math.ceil(left / price - 1e-9))  # whole shares: a gift may overshoot by < 1 share
        value = shares * price
        gain = (price - lot.cost_basis) * shares
        chosen.append(
            DonationLot(
                lot.lot_id,
                lot.security_id,
                securities[lot.security_id].ticker,
                lot.acquired_on,
                round(shares, 4),
                round(value, 2),
                round(gain, 2),
                round(gain * settings.rate_long_term, 2),
            )
        )
        left -= value
    donated = sum(c.market_value for c in chosen)
    note = (
        "Give these lots in kind instead of cash; buy the same names back with the cash to reset the basis."
        if chosen
        else "No long-term lots with a gain to give; donating cash is just as good here."
    )
    return DonationPlan(round(amount, 2), round(donated, 2), round(sum(c.tax_avoided for c in chosen), 2), chosen, note)
