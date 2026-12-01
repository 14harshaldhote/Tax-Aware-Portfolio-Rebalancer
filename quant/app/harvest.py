"""Tax-loss harvesting scan: which lots are worth selling for their loss, what that saves, and
what to buy instead so the portfolio keeps its shape.

Pure functions over plain inputs, so the logic is testable without a database.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from datetime import date, timedelta

import pandas as pd

WASH_SALE_DAYS = 30


@dataclass(frozen=True)
class Lot:
    lot_id: int
    security_id: int
    acquired_on: date
    open_qty: float
    cost_basis: float


@dataclass(frozen=True)
class Security:
    security_id: int
    ticker: str
    sector: str
    wash_sale_group: str | None = None

    @property
    def wash_key(self) -> str:
        """Securities with the same key are treated as substantially identical."""
        return self.wash_sale_group or f"SEC:{self.security_id}"


@dataclass(frozen=True)
class TaxSettings:
    rate_short_term: float
    rate_long_term: float
    threshold_pct: float


@dataclass
class HarvestLot:
    lot_id: int
    acquired_on: date
    open_qty: float
    cost_basis: float
    loss: float
    loss_pct: float
    term: str
    tax_saved: float


@dataclass
class Replacement:
    security_id: int
    ticker: str
    correlation: float


@dataclass
class Opportunity:
    security_id: int
    ticker: str
    sector: str
    price: float
    lots: list[HarvestLot]
    total_loss: float
    tax_saved: float
    wash_sale_blocked: bool
    wash_sale_reason: str | None
    replacements: list[Replacement] = field(default_factory=list)


def term(acquired_on: date, as_of: date) -> str:
    """Long-term only when held more than one year (matches TaxTerm in the Spring service)."""
    try:
        anniversary = acquired_on.replace(year=acquired_on.year + 1)
    except ValueError:  # Feb 29 -> Feb 28 next year
        anniversary = acquired_on.replace(year=acquired_on.year + 1, day=28)
    return "LT" if as_of > anniversary else "ST"


def find_replacements(
    security: Security,
    securities: dict[int, Security],
    corr: pd.DataFrame,
    excluded_keys: set[str],
    top: int = 3,
) -> list[Replacement]:
    """Same-sector names, most correlated first, never substantially identical or restricted."""
    if security.security_id not in corr.index:
        return []
    row = corr.loc[security.security_id]
    candidates = [
        Replacement(s.security_id, s.ticker, round(float(row[s.security_id]), 4))
        for s in securities.values()
        if s.sector == security.sector
        and s.wash_key != security.wash_key
        and s.wash_key not in excluded_keys
        and s.security_id in row.index
    ]
    return sorted(candidates, key=lambda r: r.correlation, reverse=True)[:top]


def scan(
    lots: list[Lot],
    prices: dict[int, float],
    securities: dict[int, Security],
    settings: TaxSettings,
    as_of: date,
    corr: pd.DataFrame,
    recent_buys: dict[int, date],
    restricted_ids: set[int],
) -> list[Opportunity]:
    """Return harvest opportunities, largest tax saving first.

    recent_buys: security id -> most recent purchase date. A purchase of the same (or a
    substantially identical) security within 30 days before the sale would make the loss a wash
    sale, so that opportunity is reported as blocked rather than hidden.
    restricted_ids: securities the portfolio may not buy now (after earlier harvests).
    """
    window_start = as_of - timedelta(days=WASH_SALE_DAYS)
    recent_by_key: dict[str, date] = {}
    for sid, bought in recent_buys.items():
        if sid in securities and bought >= window_start:
            key = securities[sid].wash_key
            recent_by_key[key] = max(bought, recent_by_key.get(key, bought))
    restricted_keys = {securities[s].wash_key for s in restricted_ids if s in securities}

    by_security: dict[int, list[HarvestLot]] = {}
    for lot in lots:
        price = prices.get(lot.security_id)
        if price is None or lot.open_qty <= 0 or lot.cost_basis <= 0:
            continue
        loss_pct = (price - lot.cost_basis) / lot.cost_basis
        if loss_pct > -settings.threshold_pct:
            continue
        lot_term = term(lot.acquired_on, as_of)
        loss = (price - lot.cost_basis) * lot.open_qty
        rate = settings.rate_short_term if lot_term == "ST" else settings.rate_long_term
        by_security.setdefault(lot.security_id, []).append(
            HarvestLot(
                lot.lot_id,
                lot.acquired_on,
                lot.open_qty,
                lot.cost_basis,
                round(loss, 2),
                round(loss_pct, 4),
                lot_term,
                round(-loss * rate, 2),
            )
        )

    opportunities = []
    for sid, harvest_lots in by_security.items():
        sec = securities[sid]
        recent = recent_by_key.get(sec.wash_key)
        reason = None
        if recent is not None:
            reason = f"{sec.ticker} or a substantially identical security was bought on {recent.isoformat()}"
        opportunities.append(
            Opportunity(
                security_id=sid,
                ticker=sec.ticker,
                sector=sec.sector,
                price=prices[sid],
                lots=sorted(harvest_lots, key=lambda h: h.loss),
                total_loss=round(sum(h.loss for h in harvest_lots), 2),
                tax_saved=round(sum(h.tax_saved for h in harvest_lots), 2),
                wash_sale_blocked=recent is not None,
                wash_sale_reason=reason,
                replacements=find_replacements(sec, securities, corr, restricted_keys),
            )
        )
    return sorted(opportunities, key=lambda o: o.tax_saved, reverse=True)
