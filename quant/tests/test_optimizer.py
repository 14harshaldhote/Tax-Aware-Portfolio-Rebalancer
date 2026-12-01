"""Optimizer behaviour on a small, hand-built universe."""

from datetime import date

import numpy as np

from app.harvest import Lot, Security, TaxSettings
from app.optimizer import Params, Problem, optimize, transition

AS_OF = date(2026, 6, 1)
SECS = {
    1: Security(1, "AAA", "Tech"),
    2: Security(2, "BBB", "Tech"),
    3: Security(3, "CCC", "Energy"),
    4: Security(4, "DDD", "Energy"),
    5: Security(5, "GGA", "Comm", "TWIN"),
    6: Security(6, "GGC", "Comm", "TWIN"),
}
IDS = list(SECS)
VOL = np.array([0.30, 0.30, 0.25, 0.25, 0.28, 0.28])
CORR = np.array(
    [
        [1, 0.85, 0.2, 0.2, 0.3, 0.3],
        [0.85, 1, 0.2, 0.2, 0.3, 0.3],
        [0.2, 0.2, 1, 0.85, 0.2, 0.2],
        [0.2, 0.2, 0.85, 1, 0.2, 0.2],
        [0.3, 0.3, 0.2, 0.2, 1, 0.98],
        [0.3, 0.3, 0.2, 0.2, 0.98, 1],
    ]
)
COV = np.outer(VOL, VOL) * CORR
PRICES = np.array([100.0, 100.0, 100.0, 100.0, 100.0, 100.0])
BENCH = np.array([0.2, 0.2, 0.15, 0.15, 0.15, 0.15])
SETTINGS = TaxSettings(0.37, 0.20, 0.05)


def make(lots, cash=0.0, restricted=None, recent=None):
    return Problem(IDS, PRICES, BENCH, COV, lots, cash, SETTINGS, AS_OF, SECS, restricted or set(), recent or set())


def gain_lot(lot_id, sid, qty, basis=50.0):  # long-term gain lot
    return Lot(lot_id, sid, date(2023, 1, 1), qty, basis)


def loss_lot(lot_id, sid, qty, basis=130.0):  # short-term loss lot (-23%)
    return Lot(lot_id, sid, date(2026, 1, 5), qty, basis)


def test_with_no_tax_weight_it_invests_cash_toward_the_benchmark():
    lots = [gain_lot(1, 1, 400), gain_lot(2, 3, 300)]
    r = optimize(make(lots, cash=30_000), Params(lambda_tax=0.0, kappa=0.0))
    assert r.tracking_error_after < 0.25 * r.tracking_error_before
    assert r.cash_after >= 0


def test_a_large_tax_weight_never_realises_a_net_gain():
    lots = [gain_lot(1, 1, 700), gain_lot(2, 3, 300)]  # overweight AAA with big embedded gains
    r = optimize(make(lots), Params(lambda_tax=10.0))
    assert r.realized_short_term + r.realized_long_term <= 1.0


def test_it_harvests_losses_and_never_rebuys_the_harvested_security():
    lots = [
        loss_lot(1, 1, 200),
        gain_lot(2, 2, 200),
        gain_lot(3, 3, 150),
        gain_lot(4, 4, 150),
        gain_lot(5, 5, 150),
        gain_lot(6, 6, 150),
    ]
    r = optimize(make(lots), Params(lambda_tax=1.0))
    assert r.harvested_losses < 0
    sold_at_loss = {q.security_id for q in r.sells if q.realized_gain < 0}
    assert 1 in sold_at_loss
    assert not sold_at_loss & {b.security_id for b in r.buys}


def test_harvesting_a_share_class_never_buys_its_twin():
    lots = [loss_lot(1, 5, 300), gain_lot(2, 1, 200), gain_lot(3, 2, 200), gain_lot(4, 3, 150), gain_lot(5, 4, 150)]
    r = optimize(make(lots), Params(lambda_tax=1.0))
    assert any(q.security_id == 5 and q.realized_gain < 0 for q in r.sells)
    assert not {5, 6} & {b.security_id for b in r.buys}


def test_loss_lots_of_recently_bought_securities_are_not_sold():
    lots = [
        loss_lot(1, 1, 200),
        gain_lot(2, 2, 200),
        gain_lot(3, 3, 150),
        gain_lot(4, 4, 150),
        gain_lot(5, 5, 150),
        gain_lot(6, 6, 150),
    ]
    r = optimize(make(lots, recent={1}), Params(lambda_tax=1.0))
    assert not any(q.lot_id == 1 for q in r.sells)


def test_restricted_securities_are_not_bought():
    lots = [gain_lot(1, 1, 200), gain_lot(2, 3, 150)]
    r = optimize(make(lots, cash=50_000, restricted={2, 4}), Params(lambda_tax=0.0))
    assert not {2, 4} & {b.security_id for b in r.buys}


def test_gain_budget_caps_net_realised_gains():
    lots = [gain_lot(1, 1, 1000)]  # everything in one stock, huge gains
    r = optimize(make(lots), Params(lambda_tax=0.0, gain_budget=5_000))
    assert r.realized_short_term + r.realized_long_term <= 5_000 + 1
    assert r.tracking_error_after < r.tracking_error_before


def test_cash_never_goes_negative():
    lots = [gain_lot(i, sid, 100) for i, sid in enumerate(IDS, start=1)]
    for lam in (0.0, 0.01, 1.0):
        assert optimize(make(lots, cash=123.45), Params(lambda_tax=lam)).cash_after >= 0


def test_transition_lowers_tracking_error_every_year_within_budget():
    lots = [gain_lot(1, 1, 1000)]
    plan = transition(make(lots), Params(lambda_tax=0.0, gain_budget=10_000), years=3)
    assert len(plan) == 3
    assert all(y.realized_gain <= 10_000 + 1 for y in plan)
    tes = [y.tracking_error_after for y in plan]
    assert tes == sorted(tes, reverse=True)
