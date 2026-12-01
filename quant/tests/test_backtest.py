"""Backtest behaviour on small, hand-built price paths."""

from datetime import timedelta

import numpy as np
import pandas as pd
import pytest

from app.backtest import Config, run
from app.data.synthetic import SecurityInfo, generate_prices
from app.harvest import WASH_SALE_DAYS, Security, TaxSettings

SETTINGS = TaxSettings(0.37, 0.20, 0.05)
SECS = {
    1: Security(1, "AAA", "Tech"),
    2: Security(2, "BBB", "Tech"),
    3: Security(3, "CCC", "Energy"),
    4: Security(4, "DDD", "Energy"),
}
BENCH = pd.Series({1: 0.25, 2: 0.25, 3: 0.25, 4: 0.25})
CONFIG = Config(initial_value=100_000, rebalance_every=21, lookback=60)


def _paths(drifts, days=320, seed=7, vol=0.015):
    """Geometric random walks with a per-stock daily drift; a shared factor keeps them correlated."""
    rng = np.random.default_rng(seed)
    common = rng.normal(0, vol, days)
    cols = {}
    for sid, mu in drifts.items():
        r = mu + 0.7 * common + 0.7 * rng.normal(0, vol, days)
        cols[sid] = 100 * np.exp(np.cumsum(r))
    index = pd.bdate_range("2024-01-02", periods=days).date
    return pd.DataFrame(cols, index=index)


def test_tax_aware_saves_tax_when_stocks_diverge():
    # Two winners, two losers: naive trims winners (realising gains); tax-aware harvests the losers
    # and leaves the winners alone.
    prices = _paths({1: 0.0015, 2: 0.0012, 3: -0.0012, 4: -0.0010})
    r = run(prices, BENCH, SECS, SETTINGS, CONFIG)
    assert r.tax_aware.taxes_paid < r.naive.taxes_paid
    assert r.tax_aware.harvested_losses < 0
    assert r.tax_alpha > 0


def test_liquidation_gives_back_part_of_the_deferral():
    prices = _paths({1: 0.0015, 2: 0.0012, 3: -0.0012, 4: -0.0010})
    r = run(prices, BENCH, SECS, SETTINGS, CONFIG)
    # Harvested lots were replaced at lower prices, so more gain is left in the tax-aware book.
    assert r.tax_aware.liquidation_tax > r.naive.liquidation_tax
    assert r.tax_alpha_liquidated < r.tax_alpha


def test_tax_aware_never_rebuys_within_30_days_of_a_loss_sale():
    prices = _paths({1: -0.001, 2: 0.0005, 3: -0.0015, 4: 0.001}, seed=3, vol=0.02)
    r = run(prices, BENCH, SECS, SETTINGS, CONFIG)
    loss_sales = [t for t in r.tax_aware.trade_log if t.side == "SELL" and t.realized_gain < 0]
    assert loss_sales, "scenario should produce harvesting"
    for sale in loss_sales:
        rebuys = [
            t
            for t in r.tax_aware.trade_log
            if t.side == "BUY"
            and t.security_id == sale.security_id
            and sale.on <= t.on <= sale.on + timedelta(days=WASH_SALE_DAYS)
        ]
        assert not rebuys, f"wash sale: bought {sale.security_id} again on {rebuys[0].on} after a loss on {sale.on}"


def test_both_strategies_start_equal_and_stay_fully_invested():
    prices = _paths({1: 0.001, 2: 0.0, 3: -0.0005, 4: 0.0005})
    r = run(prices, BENCH, SECS, SETTINGS, CONFIG)
    assert r.naive.values[0] == pytest.approx(r.tax_aware.values[0])
    assert r.naive.values[0] == pytest.approx(CONFIG.initial_value)
    # Naive is rebalanced to the benchmark every month, so it tracks it closely.
    assert r.naive.tracking_error < 0.02
    assert r.rebalances == (len(prices) - 1 - CONFIG.lookback) // CONFIG.rebalance_every


def test_tax_years_are_split_by_calendar_year():
    prices = _paths({1: 0.0015, 2: 0.0012, 3: -0.0012, 4: -0.0010}, days=400)
    r = run(prices, BENCH, SECS, SETTINGS, CONFIG)
    years = [y.year for y in r.naive.years]
    assert years == sorted(set(years)) and len(years) >= 2
    assert sum(y.tax for y in r.naive.years) == pytest.approx(r.naive.taxes_paid, abs=0.05)


def test_short_history_is_rejected():
    prices = _paths({1: 0.0, 2: 0.0, 3: 0.0, 4: 0.0}, days=70)
    with pytest.raises(ValueError, match="Need more than"):
        run(prices, BENCH, SECS, SETTINGS, CONFIG)


def test_runs_on_the_synthetic_market():
    secs = {i: Security(i, f"S{i}", ["Tech", "Energy", "Health"][i % 3]) for i in range(1, 13)}
    meta = [SecurityInfo(s.ticker, s.sector) for s in secs.values()]
    long = generate_prices(meta, pd.Timestamp("2023-01-02").date(), pd.Timestamp("2024-12-31").date(), seed=11)
    prices = long.pivot(index="price_date", columns="ticker", values="adj_close")
    prices.columns = [int(t[1:]) for t in prices.columns]
    bench = pd.Series({i: 1 / 12 for i in secs})
    r = run(prices, bench, secs, SETTINGS, Config(initial_value=1_000_000, lookback=126))
    assert r.rebalances > 10
    assert np.isfinite(r.tax_alpha) and np.isfinite(r.tax_aware.tracking_error)


def test_delisted_name_is_sold_on_its_last_day_and_leaves_the_index():
    prices = _paths({1: 0.0005, 2: 0.0005, 3: -0.004, 4: 0.0005})
    last = prices.index[200]
    prices.loc[prices.index > last, 3] = np.nan  # it stops trading
    r = run(
        prices,
        BENCH,
        SECS,
        SETTINGS,
        Config(initial_value=100_000, rebalance_every=21, lookback=60, delisted={3: last}),
    )
    assert r.delistings == 1
    for book in (r.naive, r.tax_aware):
        forced = [t for t in book.trade_log if t.security_id == 3 and t.on == last and t.side == "SELL"]
        assert forced
        assert not [t for t in book.trade_log if t.security_id == 3 and t.on > last]
    # The tax-aware book harvested some of the slide before the end; the naive one took it at delisting.
    assert r.naive.delisting_gain < 0


def test_survivors_only_backtest_overstates_returns():
    prices = _paths({1: 0.0005, 2: 0.0005, 3: -0.004, 4: 0.0005})
    last = prices.index[200]
    prices.loc[prices.index > last, 3] = np.nan
    honest = run(
        prices,
        BENCH,
        SECS,
        SETTINGS,
        Config(initial_value=100_000, rebalance_every=21, lookback=60, delisted={3: last}),
    )
    survivors = BENCH.drop(3) / BENCH.drop(3).sum()
    biased = run(prices.drop(columns=[3]), survivors, SECS, SETTINGS, CONFIG)
    assert biased.benchmark_return > honest.benchmark_return
    assert biased.naive.total_return > honest.naive.total_return


def test_reconstitution_adds_a_new_member():
    prices = _paths({1: 0.0005, 2: 0.0005, 3: 0.0, 4: 0.0005, 5: 0.0008})
    joins = prices.index[150]
    prices.loc[prices.index < prices.index[100], 5] = np.nan  # lists on day 100
    secs = {**SECS, 5: Security(5, "EEE", "Health")}
    new = pd.Series({1: 0.2, 2: 0.2, 3: 0.2, 4: 0.2, 5: 0.2})
    r = run(
        prices,
        BENCH,
        secs,
        SETTINGS,
        Config(initial_value=100_000, rebalance_every=21, lookback=60, constituents=[(joins, new)]),
    )
    assert r.reconstitutions == 1
    for book in (r.naive, r.tax_aware):
        buys = [t for t in book.trade_log if t.security_id == 5 and t.side == "BUY"]
        assert buys and buys[0].on == joins


def test_threshold_trigger_trades_less_often_than_the_calendar():
    # A quiet market: weights barely move, so a threshold policy finds little worth doing.
    prices = _paths({1: 0.0008, 2: 0.0008, 3: 0.0008, 4: 0.0008}, vol=0.004)
    cal = run(prices, BENCH, SECS, SETTINGS, Config(initial_value=100_000, rebalance_every=5, lookback=60))
    thr = run(
        prices,
        BENCH,
        SECS,
        SETTINGS,
        Config(
            initial_value=100_000, rebalance_every=5, lookback=60, trigger="threshold", drift_limit=0.02, te_limit=0.01
        ),
    )
    assert thr.tax_aware.rebalances < cal.tax_aware.rebalances
    assert thr.naive.rebalances == cal.naive.rebalances


def test_spread_costs_are_charged():
    prices = _paths({1: 0.0015, 2: 0.0012, 3: -0.0012, 4: -0.0010})
    r = run(
        prices, BENCH, SECS, SETTINGS, Config(initial_value=100_000, rebalance_every=21, lookback=60, spread_bps=10)
    )
    for book in (r.naive, r.tax_aware):
        assert book.trading_costs > 0
