"""Rebalance trigger, Brinson attribution and charitable giving."""

from datetime import date

import numpy as np
import pandas as pd
import pytest

from app.analytics import brinson, charity_plan, rebalance_check
from app.harvest import Lot, Security, TaxSettings

SETTINGS = TaxSettings(0.37, 0.20, 0.05)
SECS = {1: Security(1, "AAA", "Tech"), 2: Security(2, "BBB", "Tech"), 3: Security(3, "CCC", "Energy")}
COV = pd.DataFrame(np.diag([0.04, 0.04, 0.04]), index=[1, 2, 3], columns=[1, 2, 3])
BENCH = pd.Series({1: 0.4, 2: 0.3, 3: 0.3})


def test_no_trigger_when_on_benchmark():
    c = rebalance_check(BENCH, BENCH, COV, [], {}, 0.0, SECS, SETTINGS)
    assert not c.should_rebalance and c.reasons == []


def test_drift_and_cash_trigger_with_reasons():
    w = pd.Series({1: 0.43, 2: 0.27, 3: 0.27})
    c = rebalance_check(w, BENCH, COV, [], {}, 0.03, SECS, SETTINGS)
    assert c.should_rebalance
    assert c.max_drift_ticker in ("AAA", "BBB", "CCC") and c.max_drift == pytest.approx(0.03)
    assert any("idle cash" in r for r in c.reasons)


def test_harvestable_loss_triggers():
    lots = [Lot(1, 1, date(2026, 1, 1), 100, 200.0)]      # 50% down, $10k loss
    c = rebalance_check(BENCH, BENCH, COV, lots, {1: 100.0}, 0.0, SECS, SETTINGS)
    assert c.harvestable_loss == pytest.approx(-10_000)
    assert any("harvested" in r for r in c.reasons)


def test_brinson_effects_sum_to_active_return():
    wp = pd.Series({1: 0.6, 2: 0.1, 3: 0.3})
    r = pd.Series({1: 0.10, 2: -0.05, 3: 0.02})
    a = brinson(wp, BENCH, r, SECS, date(2026, 1, 1), date(2026, 3, 31))
    total = sum(s.allocation + s.selection + s.interaction for s in a.sectors)
    assert total == pytest.approx(a.active_return, abs=1e-5)
    assert a.portfolio_return == pytest.approx(0.6 * 0.10 + 0.1 * -0.05 + 0.3 * 0.02)


def test_brinson_pure_allocation_has_no_selection():
    # Same names in the same proportions inside Tech, just more Tech: all allocation.
    wp = pd.Series({1: 0.48, 2: 0.36, 3: 0.16})
    r = pd.Series({1: 0.10, 2: 0.10, 3: 0.00})
    a = brinson(wp, BENCH, r, SECS, date(2026, 1, 1), date(2026, 3, 31))
    for s in a.sectors:
        assert s.selection == pytest.approx(0.0, abs=1e-9)
        assert s.interaction == pytest.approx(0.0, abs=1e-9)


def test_charity_gives_highest_gain_long_term_lots_first():
    as_of = date(2026, 12, 1)
    lots = [
        Lot(1, 1, date(2020, 1, 1), 100, 20.0),     # LT, 80% gain
        Lot(2, 2, date(2020, 1, 1), 100, 90.0),     # LT, 10% gain
        Lot(3, 3, date(2026, 10, 1), 100, 10.0),    # ST: skipped
        Lot(4, 1, date(2020, 1, 1), 100, 150.0),    # loss: skipped
    ]
    prices = {1: 100.0, 2: 100.0, 3: 100.0}
    plan = charity_plan(lots, prices, SECS, SETTINGS, 12_000, as_of)
    assert [l.lot_id for l in plan.lots] == [1, 2]
    assert plan.lots[0].shares == 100 and plan.lots[1].shares == pytest.approx(20)
    assert plan.donated_value == pytest.approx(12_000)
    assert plan.tax_avoided == pytest.approx((8_000 + 200) * 0.20)


def test_charity_with_nothing_to_give():
    plan = charity_plan([], {}, SECS, SETTINGS, 5_000, date(2026, 12, 1))
    assert plan.lots == [] and "cash" in plan.note
