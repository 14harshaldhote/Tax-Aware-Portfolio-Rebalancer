"""Backtest: a plain rebalancer against the tax-aware optimizer over the same price history.

Both strategies start on the same day with the same cash, buy the benchmark, and rebalance on the
same schedule. They differ only in how they rebalance:

    naive      sells overweight names back to the benchmark weight, oldest lots first (FIFO), and
               buys underweight names. It never looks at tax.
    tax_aware  runs the optimizer (tracking error + lambda x tax + kappa x turnover) with the
               wash-sale rules, so it harvests losses and avoids realising gains.

The headline number is tax alpha: the tax the tax-aware strategy saved against the naive one, per
year, as a share of the starting value. It is after-tax excess return minus pre-tax excess return,
so luck in the pre-tax returns (the two portfolios are not identical) does not count as tax skill.
It is reported twice:
  * before liquidation: taxes paid along the way only. Harvesting defers tax, so this flatters it.
  * after liquidation: as if both portfolios were sold on the last day. Harvested lots were replaced
    at lower prices, so much of the saving comes back as a bigger final bill. This is the honest one.

Survivorship bias. A backtest that only uses today's index members has quietly dropped every
company that fell out of the index or went bust along the way, so it overstates returns (and
understates the losses there were to harvest). Here the index is point in time:
  * constituents is a schedule of (effective date, weights). On each effective date the benchmark
    changes and both strategies trade to it that day, as an index fund would.
  * delisted maps a security to its last trading day. Both books are forced to sell it at that
    day's price (realising whatever gain or loss it has) and it leaves the benchmark.
A name that is not listed yet has no price; its missing returns are filled with that day's average
return across the listed names, so its covariance with the rest looks like the market's.

Rebalance trigger. calendar rebalances every rebalance_every days. threshold checks the tax-aware
book every day and rebalances only when something has changed since the last rebalance: a name has
drifted from the weights the optimizer chose, idle cash has built up, or a new loss is harvestable
(see analytics.rebalance_check), at least min_gap days apart. The naive book stays
on the calendar so the comparison is like for like.

Assumptions, kept simple and stated in the response:
  * Tax is settled once a year from outside the account at the portfolio's ST and LT rates.
    A net loss is a refund, i.e. it offsets gains the investor has elsewhere (the usual TLH case).
  * Trading costs are spread_bps per dollar traded, one way, for both strategies; fractional shares.
  * Between reconstitutions the benchmark keeps fixed weights, so its daily return is sum(b_i * r_i).
"""

from __future__ import annotations

import math
from dataclasses import dataclass, field, replace
from datetime import date, timedelta

import numpy as np
import pandas as pd

from app import analytics, risk
from app.harvest import WASH_SALE_DAYS, Lot, Security, TaxSettings, term
from app.optimizer import Params, Problem, optimize

ASSUMPTION = ("Tax settled yearly from outside the account at the portfolio's rates (net losses offset "
              "gains held elsewhere); trading cost = spread_bps one way; fractional shares; point-in-time "
              "index members with delisted names sold on their last day; fixed weights between reconstitutions.")


@dataclass
class Config:
    initial_value: float = 1_000_000.0
    rebalance_every: int = 21          # trading days, about monthly
    lookback: int = risk.TRADING_DAYS  # days of history for the covariance
    lambda_tax: float = 1.0
    min_trade: float = 50.0
    spread_bps: float = 0.0
    constituents: list[tuple[date, pd.Series]] = field(default_factory=list)  # index reconstitutions
    delisted: dict[int, date] = field(default_factory=dict)                   # security -> last trading day
    trigger: str = "calendar"          # or "threshold" for the tax-aware book
    drift_limit: float = 0.02          # threshold trigger: drift of one name from the last rebalance's weights
    te_limit: float = 0.01             # ... and tracking error against those weights
    loss_floor_pct: float = 0.002      # harvestable loss worth acting on, as a share of the account
    cash_limit: float = 0.02
    min_gap: int = 5                   # days between threshold rebalances


@dataclass
class TaxYear:
    year: int
    realized_short_term: float
    realized_long_term: float
    tax: float                          # signed: negative is a refund


@dataclass(frozen=True)
class TradeRecord:
    on: date
    security_id: int
    side: str                           # BUY or SELL
    shares: float
    realized_gain: float = 0.0


@dataclass
class StrategyResult:
    name: str
    final_value: float                  # pre-tax market value plus cash
    taxes_paid: float                   # sum of yearly tax, signed
    after_tax_value: float              # final value - taxes paid
    liquidation_tax: float              # tax if every lot were sold on the last day
    after_tax_liquidated: float
    total_return: float                 # pre-tax
    tracking_error: float               # realised, annualised, from daily returns vs the benchmark
    turnover: float                     # total traded / average value
    trades: int
    harvested_losses: float             # sum of realised losses (negative)
    trading_costs: float
    rebalances: int
    delisting_gain: float               # gain or loss realised by forced sales of delisted names
    years: list[TaxYear]
    values: list[float] = field(repr=False, default_factory=list)
    trade_log: list[TradeRecord] = field(repr=False, default_factory=list)


@dataclass
class Result:
    start: date
    end: date
    years: float
    rebalances: int
    benchmark_return: float
    naive: StrategyResult
    tax_aware: StrategyResult
    pretax_difference: float            # (pre-tax aware - pre-tax naive) / initial / years: not tax skill
    tax_alpha: float                    # (taxes naive - taxes aware) / initial / years
    tax_alpha_liquidated: float         # same, including the tax on selling everything at the end
    dates: list[date]
    reconstitutions: int = 0
    delistings: int = 0


@dataclass
class _Book:
    """One strategy's account while the simulation runs."""
    lots: list[Lot]
    cash: float
    next_lot_id: int = -1
    restricted_until: dict[int, date] = field(default_factory=dict)   # wash key -> last day buys are blocked
    st: float = 0.0
    lt: float = 0.0
    harvested: float = 0.0
    traded: float = 0.0
    trades: int = 0
    costs: float = 0.0
    spread: float = 0.0                 # one-way cost per dollar
    rebalances: int = 0
    delisting_gain: float = 0.0
    anchor: pd.Series = field(default_factory=lambda: pd.Series(dtype=float))   # weights after the last rebalance
    years: list[TaxYear] = field(default_factory=list)
    log: list[TradeRecord] = field(default_factory=list)

    def value(self, prices: dict[int, float]) -> float:
        return self.cash + sum(lot.open_qty * prices[lot.security_id] for lot in self.lots)

    def add_lot(self, sid: int, on: date, shares: float, price: float) -> None:
        self.lots.append(Lot(self.next_lot_id, sid, on, shares, price))
        self.next_lot_id -= 1

    def bought(self, sid: int, on: date, shares: float, price: float) -> None:
        self.add_lot(sid, on, shares, price)
        self.cash -= shares * price
        self._traded(shares * price)
        self.log.append(TradeRecord(on, sid, "BUY", shares))

    def _traded(self, amount: float) -> None:
        self.traded += amount
        self.trades += 1
        self.costs += amount * self.spread
        self.cash -= amount * self.spread

    def sell(self, k: int, shares: float, price: float, on: date) -> float:
        """Sell shares out of lot k for cash; returns the realised gain."""
        lot = self.lots[k]
        gain = self.realise(lot, shares, price, on)
        self.lots[k] = replace(lot, open_qty=lot.open_qty - shares)
        self.cash += shares * price
        return gain

    def realise(self, lot: Lot, shares: float, price: float, on: date) -> float:
        gain = float((price - lot.cost_basis) * shares)
        if term(lot.acquired_on, on) == "ST":
            self.st += gain
        else:
            self.lt += gain
        self.harvested += min(gain, 0.0)
        self._traded(shares * price)
        self.log.append(TradeRecord(on, lot.security_id, "SELL", shares, gain))
        return gain

    def close_year(self, year: int, settings: TaxSettings) -> None:
        tax = self.st * settings.rate_short_term + self.lt * settings.rate_long_term
        self.years.append(TaxYear(year, round(float(self.st), 2), round(float(self.lt), 2), round(float(tax), 2)))
        self.st = self.lt = 0.0


def run(prices: pd.DataFrame, benchmark: pd.Series, securities: dict[int, Security], settings: TaxSettings,
        config: Config | None = None) -> Result:
    """Simulate both strategies over `prices` (dates x security ids, adjusted closes).

    benchmark holds the weights on the first day; config.constituents can change them later.
    A security may have no price before it lists or after it delists (NaN).
    """
    config = config or Config()
    schedule = sorted(((d, _normalised(w)) for d, w in config.constituents), key=lambda dw: dw[0])
    universe = sorted(set(benchmark.index).union(*(set(w.index) for _, w in schedule)))
    prices = prices.reindex(columns=universe).sort_index()
    first_members = list(benchmark.index)
    prices = prices[prices[first_members].notna().all(axis=1).cummax()]   # from the day all first members trade
    if len(prices) <= config.lookback + config.rebalance_every:
        raise ValueError(f"Need more than {config.lookback + config.rebalance_every} days of prices, "
                         f"have {len(prices)}")
    dates = [d if isinstance(d, date) else d.date() for d in prices.index]
    listed = prices.notna().to_numpy()
    filled = prices.ffill()                       # a delisted name keeps its last price (the cash-out)
    matrix = filled.to_numpy()
    simple = (filled / filled.shift(1) - 1).where(prices.notna() & prices.shift(1).notna())
    returns = _fill_unlisted(np.log1p(simple))
    simple = simple.fillna(0.0).to_numpy()
    col = {sid: k for k, sid in enumerate(universe)}

    def bench_on(day: date) -> np.ndarray:
        weights = _normalised(benchmark)
        for eff, w in schedule:
            if eff <= day:
                weights = w
        vec = np.zeros(len(universe))
        for sid, w in weights.items():
            if not (sid in config.delisted and config.delisted[sid] <= day):
                vec[col[sid]] = w
        return vec / vec.sum()

    start_i = config.lookback
    start = dates[start_i]
    bench = bench_on(start)
    p0 = dict(zip(universe, matrix[start_i]))
    spread = config.spread_bps / 1e4
    books = {name: _Book([], config.initial_value, spread=spread) for name in ("naive", "tax_aware")}
    for book in books.values():
        _buy_benchmark(book, universe, bench, p0, start)
        book.anchor = _weights(book, universe, p0)

    values = {name: [] for name in books}
    bench_daily = []
    cov_cache: tuple[int, pd.DataFrame] | None = None
    last_aware = start_i
    reconstitutions = delistings = 0
    gone: set[int] = set()

    def cov_for(i: int, ids: list[int]) -> pd.DataFrame:
        nonlocal cov_cache
        if cov_cache is None or cov_cache[0] != i or list(cov_cache[1].index) != ids:
            window = returns.iloc[i - config.lookback:i][ids]
            cov_cache = (i, risk.covariance(window).fillna(0.0))
        return cov_cache[1]

    for i in range(start_i, len(dates)):
        today = dates[i]
        px = dict(zip(universe, matrix[i]))
        if i > start_i:
            bench_daily.append(float(simple[i] @ bench))
            if today.year != dates[i - 1].year:
                for book in books.values():
                    book.close_year(dates[i - 1].year, settings)
        for sid in [s for s, last in config.delisted.items() if s in col and last <= today and s not in gone]:
            gone.add(sid)                          # first day on or after its last trading day
            delistings += 1
            for book in books.values():
                _liquidate(book, sid, px[sid], today)
        new_bench = bench_on(today)
        changed = i > start_i and not np.allclose(new_bench, bench)
        if changed:
            reconstitutions += 1
        bench = new_bench
        due = i > start_i and (i - start_i) % config.rebalance_every == 0
        active = [sid for sid in universe if bench[col[sid]] > 0
                  or any(lot.security_id == sid for lot in books["tax_aware"].lots)]
        if due or changed:
            books["naive"].rebalances += 1
            _rebalance_naive(books["naive"], universe, bench, px, today, config)
        aware_now = due or changed
        if config.trigger == "threshold" and i > start_i:
            aware_now = changed or (i - last_aware >= config.min_gap
                                    and _threshold_hit(books["tax_aware"], active, px, today, cov_for(i, active),
                                                       securities, settings, config))
        if aware_now:
            last_aware = i
            books["tax_aware"].rebalances += 1
            b = np.array([bench[col[s]] for s in active])
            _rebalance_tax_aware(books["tax_aware"], active, b / b.sum(), px, cov_for(i, active).to_numpy(),
                                 today, securities, settings, config)
            books["tax_aware"].anchor = _weights(books["tax_aware"], active, px)
        for name, book in books.items():
            values[name].append(book.value(px))
    for book in books.values():
        book.close_year(dates[-1].year, settings)

    span = dates[start_i:]
    years = max((span[-1] - span[0]).days / 365.25, 1e-9)
    bench_daily = np.array(bench_daily)
    last_px = dict(zip(universe, matrix[-1]))
    results = {name: _summarise(name, book, values[name], bench_daily, last_px, span[-1], settings,
                                config.initial_value)
               for name, book in books.items()}
    naive, aware = results["naive"], results["tax_aware"]
    saved = naive.taxes_paid - aware.taxes_paid
    saved_liq = saved + naive.liquidation_tax - aware.liquidation_tax
    per_year = config.initial_value * years
    return Result(
        start=span[0], end=span[-1], years=round(years, 3), rebalances=naive.rebalances,
        benchmark_return=round(float(np.prod(1 + bench_daily) - 1), 6),
        naive=naive, tax_aware=aware,
        pretax_difference=round((aware.final_value - naive.final_value) / per_year, 6),
        tax_alpha=round(saved / per_year, 6),
        tax_alpha_liquidated=round(saved_liq / per_year, 6),
        dates=span, reconstitutions=reconstitutions, delistings=delistings,
    )


def _normalised(weights: pd.Series) -> pd.Series:
    weights = weights[weights > 0]
    return weights / weights.sum()


def _fill_unlisted(log_returns: pd.DataFrame) -> pd.DataFrame:
    """Missing returns (not listed yet, or gone) become that day's cross-sectional average return."""
    market = log_returns.mean(axis=1).fillna(0.0)
    return log_returns.apply(lambda c: c.fillna(market))


def _liquidate(book: _Book, sid: int, price: float, on: date) -> None:
    """A delisting: every lot of the security is sold at its last price."""
    for k, lot in enumerate(book.lots):
        if lot.security_id == sid and lot.open_qty > 0:
            book.delisting_gain += book.sell(k, lot.open_qty, price, on)
    book.lots = [lot for lot in book.lots if lot.open_qty > 1e-9]


def _weights(book: _Book, ids: list[int], px: dict[int, float]) -> pd.Series:
    held = pd.Series(0.0, index=ids)
    for lot in book.lots:
        held[lot.security_id] += lot.open_qty * px[lot.security_id]
    return held / book.value(px)


def _threshold_hit(book: _Book, active: list[int], px: dict[int, float], on: date, cov: pd.DataFrame,
                   securities: dict[int, Security], settings: TaxSettings, config: Config) -> bool:
    """Has anything changed enough since the last rebalance to be worth another look?

    Drift and tracking error are measured against the weights the optimizer chose last time, not the
    benchmark: the tax-aware book sits off the index on purpose (it won't sell big embedded gains), and
    measuring against the index would fire every day for a gap the optimizer has already decided to keep.
    """
    total = book.value(px)
    weights = _weights(book, active, px)
    target = book.anchor.reindex(active, fill_value=0.0)
    # Loss lots whose name (or twin) was bought in the last 30 days can't be harvested yet: don't count them.
    window_start = on - timedelta(days=WASH_SALE_DAYS)
    frozen = {securities[lot.security_id].wash_key for lot in book.lots if lot.acquired_on >= window_start}
    harvestable = [lot for lot in book.lots if securities[lot.security_id].wash_key not in frozen]
    check = analytics.rebalance_check(weights, target, cov, harvestable, px, book.cash / total, securities, settings,
                                      te_limit=config.te_limit, drift_limit=config.drift_limit,
                                      loss_floor=config.loss_floor_pct * total, cash_limit=config.cash_limit)
    return check.should_rebalance


def _buy_benchmark(book: _Book, universe: list[int], bench: np.ndarray, px: dict[int, float], on: date) -> None:
    budget = book.cash
    for sid, w in zip(universe, bench):
        if w <= 0:
            continue
        shares = budget * w / px[sid]
        book.add_lot(sid, on, shares, px[sid])
        book.cash -= shares * px[sid]


def _rebalance_naive(book: _Book, universe: list[int], bench: np.ndarray, px: dict[int, float], on: date,
                     config: Config) -> None:
    """Back to benchmark weights: sell the excess oldest-first, then buy the shortfall with the cash."""
    total = book.value(px)
    held: dict[int, float] = {}
    for lot in book.lots:
        held[lot.security_id] = held.get(lot.security_id, 0.0) + lot.open_qty * px[lot.security_id]
    for sid, w in zip(universe, bench):
        excess = held.get(sid, 0.0) - w * total
        if excess <= config.min_trade:
            continue
        to_sell = excess / px[sid]
        for idx, lot in sorted(((k, l) for k, l in enumerate(book.lots) if l.security_id == sid),
                               key=lambda kl: (kl[1].acquired_on, -kl[1].lot_id)):
            if to_sell <= 1e-12:
                break
            shares = min(lot.open_qty, to_sell)
            book.sell(idx, shares, px[sid], on)
            to_sell -= shares
    book.lots = [lot for lot in book.lots if lot.open_qty > 1e-9]
    held = {}
    for lot in book.lots:
        held[lot.security_id] = held.get(lot.security_id, 0.0) + lot.open_qty * px[lot.security_id]
    wants = {sid: w * total - held.get(sid, 0.0) for sid, w in zip(universe, bench)}
    wants = {sid: v for sid, v in wants.items() if v > config.min_trade}
    scale = min(1.0, book.cash / sum(wants.values())) if wants else 1.0
    for sid, amount in wants.items():
        book.bought(sid, on, amount * scale / px[sid], px[sid])


def _rebalance_tax_aware(book: _Book, universe: list[int], bench: np.ndarray, px: dict[int, float],
                         cov: np.ndarray, on: date, securities: dict[int, Security], settings: TaxSettings,
                         config: Config) -> None:
    window_start = on - timedelta(days=WASH_SALE_DAYS)
    blocked_keys = {k for k, until in book.restricted_until.items() if until >= on}
    problem = Problem(
        security_ids=universe,
        prices=np.array([px[s] for s in universe]),
        benchmark=bench,
        cov=cov,
        lots=list(book.lots),
        cash=book.cash,
        settings=settings,
        as_of=on,
        securities=securities,
        restricted_ids={s for s in universe if securities[s].wash_key in blocked_keys},
        recently_bought_ids={lot.security_id for lot in book.lots if lot.acquired_on >= window_start},
    )
    result = optimize(problem, Params(lambda_tax=config.lambda_tax, min_trade=config.min_trade,
                                      spread_bps=config.spread_bps))
    by_id = {lot.lot_id: k for k, lot in enumerate(book.lots)}
    for sale in result.sells:
        gain = book.sell(by_id[sale.lot_id], sale.shares, sale.price, on)
        if gain < 0:
            key = securities[sale.security_id].wash_key
            book.restricted_until[key] = max(book.restricted_until.get(key, on), on + timedelta(days=WASH_SALE_DAYS))
    book.lots = [lot for lot in book.lots if lot.open_qty > 1e-9]
    for buy in result.buys:
        book.bought(buy.security_id, on, buy.shares, buy.price)


def _summarise(name: str, book: _Book, values: list[float], bench_daily: np.ndarray, px: dict[int, float],
               last_day: date, settings: TaxSettings, initial: float) -> StrategyResult:
    v = np.array(values)
    port_daily = v[1:] / v[:-1] - 1
    active = port_daily - bench_daily[: len(port_daily)]
    te = float(np.std(active, ddof=1) * math.sqrt(risk.TRADING_DAYS)) if len(active) > 1 else 0.0
    taxes = sum(y.tax for y in book.years)
    liq = 0.0
    for lot in book.lots:
        rate = settings.rate_short_term if term(lot.acquired_on, last_day) == "ST" else settings.rate_long_term
        liq += float((px[lot.security_id] - lot.cost_basis) * lot.open_qty * rate)
    final = float(v[-1])
    return StrategyResult(
        name=name,
        final_value=round(final, 2),
        taxes_paid=round(taxes, 2),
        after_tax_value=round(final - taxes, 2),
        liquidation_tax=round(liq, 2),
        after_tax_liquidated=round(final - taxes - liq, 2),
        total_return=round(final / initial - 1, 6),
        tracking_error=round(te, 6),
        turnover=round(book.traded / float(v.mean()), 4),
        trades=book.trades,
        harvested_losses=round(book.harvested, 2),
        trading_costs=round(book.costs, 2),
        rebalances=book.rebalances,
        delisting_gain=round(book.delisting_gain, 2),
        years=book.years,
        values=[round(float(x), 2) for x in v],
        trade_log=book.log,
    )
