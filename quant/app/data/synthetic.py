"""Synthetic daily prices from a simple factor model.

Why synthetic: the app must run offline and give the same numbers on every machine. Real prices can
replace these with `python -m scripts.seed --csv-dir <folder>` (see scripts/fetch_prices.py).

Model, per stock i on day t (log returns):

    r[i,t] = alpha_i + beta_i * market[t] + sector[s(i), t] + noise[i,t]

* market[t] follows a regime path (rally, correction, rally, recent dip) so that some tax lots
  show losses: without losses there is nothing to harvest.
* The shared sector factor makes stocks in the same sector move together. That is what lets the
  harvest engine find a correlated replacement (sell XOM, buy CVX).
* Stocks in the same wash-sale group (GOOG and GOOGL) get near-identical returns.
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import date

import numpy as np
import pandas as pd

TRADING_DAYS = 252

# Typical market beta by sector (rough, for realism only).
SECTOR_BETA = {
    "Information Technology": 1.25,
    "Communication Services": 1.10,
    "Consumer Discretionary": 1.20,
    "Consumer Staples": 0.60,
    "Health Care": 0.75,
    "Financials": 1.05,
    "Energy": 0.90,
    "Industrials": 1.00,
    "Utilities": 0.50,
}

# Approximate starting prices so charts look familiar. Unknown tickers start at 100.
START_PRICE = {
    "AAPL": 125,
    "MSFT": 240,
    "NVDA": 15,
    "AVGO": 56,
    "ORCL": 82,
    "CRM": 135,
    "ADBE": 340,
    "AMD": 65,
    "CSCO": 48,
    "GOOGL": 89,
    "GOOG": 90,
    "META": 125,
    "NFLX": 295,
    "DIS": 92,
    "VZ": 39,
    "AMZN": 85,
    "TSLA": 110,
    "HD": 320,
    "MCD": 265,
    "NKE": 118,
    "PG": 152,
    "KO": 63,
    "PEP": 180,
    "WMT": 47,
    "COST": 460,
    "LLY": 365,
    "UNH": 500,
    "JNJ": 178,
    "MRK": 110,
    "ABBV": 162,
    "PFE": 51,
    "TMO": 550,
    "JPM": 135,
    "BAC": 34,
    "WFC": 42,
    "GS": 345,
    "MS": 86,
    "V": 208,
    "MA": 350,
    "BRK.B": 308,
    "XOM": 110,
    "CVX": 178,
    "COP": 118,
    "SLB": 53,
    "CAT": 240,
    "HON": 214,
    "GE": 66,
    "UPS": 175,
    "NEE": 84,
    "DUK": 103,
}

# Market regimes as (fraction of the period, annualised drift).
REGIMES = [(0.35, 0.25), (0.15, -0.25), (0.35, 0.25), (0.15, -0.15)]


@dataclass(frozen=True)
class SecurityInfo:
    ticker: str
    sector: str
    wash_sale_group: str | None = None


def business_days(start: date, end: date) -> pd.DatetimeIndex:
    return pd.bdate_range(start, end)


def _market_drift(n_days: int) -> np.ndarray:
    drift = np.empty(n_days)
    pos = 0
    for i, (fraction, annual) in enumerate(REGIMES):
        length = n_days - pos if i == len(REGIMES) - 1 else round(fraction * n_days)
        drift[pos : pos + length] = annual / TRADING_DAYS
        pos += length
    return drift


def _demeaned(x: np.ndarray) -> np.ndarray:
    return x - x.mean()


def generate_prices(securities: list[SecurityInfo], start: date, end: date, seed: int = 42) -> pd.DataFrame:
    """Return a long DataFrame with columns ticker, price_date, close, adj_close."""
    rng = np.random.default_rng(seed)
    days = business_days(start, end)
    n = len(days)

    # Factor noise is de-meaned so the market follows the regime story exactly; a single random
    # draw over 3 years can otherwise swing the index by +/-25% and hide the regimes.
    market = _market_drift(n) + _demeaned(rng.normal(0.0, 0.010, n))
    sectors = sorted({s.sector for s in securities})
    sector_factor = {s: _demeaned(rng.normal(0.0, 0.007, n)) for s in sectors}

    returns: dict[str, np.ndarray] = {}
    group_leader: dict[str, np.ndarray] = {}
    for sec in securities:
        beta = SECTOR_BETA.get(sec.sector, 1.0) + rng.uniform(-0.15, 0.15)
        alpha = rng.normal(0.0, 0.08) / TRADING_DAYS
        idio_vol = rng.uniform(0.008, 0.018)
        # Ito correction: adding half the daily variance makes the drift the expected growth rate,
        # instead of letting volatility drag every stock down over time.
        variance = (beta * 0.010) ** 2 + 0.007**2 + idio_vol**2
        r = alpha + 0.5 * variance + beta * market + sector_factor[sec.sector] + rng.normal(0.0, idio_vol, n)

        if isinstance(sec.wash_sale_group, str) and sec.wash_sale_group:
            if sec.wash_sale_group in group_leader:
                # Same company, different share class: almost the same return every day.
                r = group_leader[sec.wash_sale_group] + rng.normal(0.0, 0.001, n)
            else:
                group_leader[sec.wash_sale_group] = r
        returns[sec.ticker] = r

    frames = []
    for sec in securities:
        start_price = START_PRICE.get(sec.ticker, 100.0)
        path = start_price * np.exp(np.cumsum(returns[sec.ticker]))
        path[0] = start_price
        closes = np.round(path, 2)
        frames.append(
            pd.DataFrame({"ticker": sec.ticker, "price_date": days.date, "close": closes, "adj_close": closes})
        )
    return pd.concat(frames, ignore_index=True)
