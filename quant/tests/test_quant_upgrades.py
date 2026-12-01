"""Trading costs, whole shares, sector and ESG limits, cash target, and the new risk models."""

from datetime import date

import numpy as np
import pandas as pd
import pytest

from app import risk
from app.optimizer import Params, optimize
from tests.test_optimizer import BENCH, IDS, SECS, gain_lot, make

SECTOR = {sid: SECS[sid].sector for sid in IDS}


def _sector_weights(r, lots, cash):
    held = {sid: 0.0 for sid in IDS}
    for lot in lots:
        held[lot.security_id] += lot.open_qty * 100.0
    for s in r.sells:
        held[s.security_id] -= s.shares * s.price
    for b in r.buys:
        held[b.security_id] += b.shares * b.price
    total = sum(lot.open_qty * 100.0 for lot in lots) + cash
    out = {}
    for sid, v in held.items():
        out[SECTOR[sid]] = out.get(SECTOR[sid], 0.0) + v / total
    return out


def test_trading_cost_means_fewer_trades():
    lots = [gain_lot(1, 1, 300), gain_lot(2, 3, 300)]
    free = optimize(make(lots, cash=40_000), Params(lambda_tax=0.0, kappa=0.0))
    costly = optimize(make(lots, cash=40_000), Params(lambda_tax=0.0, kappa=0.0, spread_bps=300))
    assert costly.turnover <= free.turnover + 1e-9
    assert costly.est_trading_cost == pytest.approx(costly.turnover * 100_000 * 0.03, rel=0.02)
    assert free.est_trading_cost == 0.0


def test_whole_shares_rounds_every_trade():
    lots = [gain_lot(1, 1, 333.3), gain_lot(2, 3, 222.2)]
    r = optimize(make(lots, cash=44_450), Params(lambda_tax=0.0, kappa=0.0, whole_shares=True))
    assert r.buys
    for t in r.buys:
        assert t.shares == int(t.shares)
    assert r.cash_after >= 0


def test_cash_target_is_held_back():
    lots = [gain_lot(1, 1, 300)]
    r = optimize(make(lots, cash=70_000), Params(lambda_tax=0.0, kappa=0.0, cash_target=0.05))
    assert r.cash_after >= 0.05 * 100_000 - 1.0
    assert r.cash_after < 0.2 * 100_000


def test_excluded_names_are_never_bought():
    lots = [gain_lot(1, 1, 300)]
    r = optimize(make(lots, cash=70_000), Params(lambda_tax=0.0, kappa=0.0, excluded_ids=frozenset({3, 4})))
    assert not [b for b in r.buys if b.security_id in (3, 4)]
    assert r.buys


def test_sector_limit_keeps_each_sector_near_the_benchmark():
    lots = [gain_lot(1, 1, 300), gain_lot(2, 2, 300)]     # 60% Tech vs 40% in the benchmark
    cash = 40_000
    r = optimize(make(lots, cash=cash), Params(lambda_tax=5.0, max_sector_active=0.03))
    bench_sector = {}
    for sid, w in zip(IDS, BENCH):
        bench_sector[SECTOR[sid]] = bench_sector.get(SECTOR[sid], 0.0) + w
    after = _sector_weights(r, lots, cash)
    for sector, w in after.items():
        assert abs(w - bench_sector[sector]) <= 0.03 + 1e-3


def _returns(n=500, k=8, seed=1):
    rng = np.random.default_rng(seed)
    market = rng.normal(0, 0.01, n)
    x = np.outer(market, rng.uniform(0.6, 1.4, k)) + rng.normal(0, 0.01, (n, k))
    return pd.DataFrame(x, columns=range(1, k + 1))


def test_ledoit_wolf_matches_sklearn_formula_shape_and_shrinks():
    r = _returns(n=60)
    cov, delta = risk.ledoit_wolf(r)
    assert 0 < delta < 1
    sample = r.cov().to_numpy() * risk.TRADING_DAYS
    assert np.all(np.linalg.eigvalsh(cov.to_numpy()) > 0)
    # Shrinking pulls the extreme eigenvalues in, so the condition number drops.
    assert np.linalg.cond(cov.to_numpy()) < np.linalg.cond(sample)


def test_ledoit_wolf_agrees_with_sklearn_when_installed():
    sk = pytest.importorskip("sklearn.covariance")
    r = _returns(n=120)
    cov, delta = risk.ledoit_wolf(r)
    lw = sk.LedoitWolf().fit(r.to_numpy())
    assert delta == pytest.approx(lw.shrinkage_, rel=1e-6)
    assert cov.to_numpy() / risk.TRADING_DAYS == pytest.approx(lw.covariance_, rel=1e-6)


def test_factor_model_is_positive_definite_and_close_to_sample():
    r = _returns()
    f = risk.factor_covariance(r, factors=2).to_numpy()
    sample = r.cov().to_numpy() * risk.TRADING_DAYS
    assert np.all(np.linalg.eigvalsh(f) > 0)
    assert np.allclose(np.diag(f), np.diag(sample), rtol=1e-6)      # specific risk tops up each variance
    assert np.abs(f - sample).max() < 0.25 * np.abs(sample).max()


def test_estimate_picks_the_model():
    r = _returns()
    assert risk.estimate(r, "sample").equals(risk.covariance(r))
    with pytest.raises(ValueError):
        risk.estimate(r, "nonsense")
