import math

import numpy as np
import pandas as pd
import pytest

from app import risk


def test_tracking_error_matches_hand_calculation():
    # Two stocks: vol 20% and 30%, correlation 0.2. Portfolio 60/40, benchmark 50/50.
    cov = pd.DataFrame([[0.04, 0.012], [0.012, 0.09]], index=[1, 2], columns=[1, 2])
    w = pd.Series({1: 0.6, 2: 0.4})
    b = pd.Series({1: 0.5, 2: 0.5})
    # active = (+0.1, -0.1): 0.01*0.04 + 0.01*0.09 - 2*0.01*0.012 = 0.00106
    assert risk.tracking_error(w, b, cov) == pytest.approx(math.sqrt(0.00106))


def test_holding_the_benchmark_has_zero_tracking_error():
    cov = pd.DataFrame([[0.04, 0.012], [0.012, 0.09]], index=[1, 2], columns=[1, 2])
    b = pd.Series({1: 0.5, 2: 0.5})
    assert risk.tracking_error(b, b, cov) == pytest.approx(0.0)


def test_swapping_into_a_correlated_stock_costs_little_tracking_error():
    # Stocks 1 and 2 are 95% correlated; stock 3 is uncorrelated.
    vol = np.array([0.25, 0.25, 0.25])
    corr = np.array([[1, 0.95, 0], [0.95, 1, 0], [0, 0, 1]])
    cov = pd.DataFrame(np.outer(vol, vol) * corr, index=[1, 2, 3], columns=[1, 2, 3])
    b = pd.Series({1: 0.5, 3: 0.5})
    swap_correlated = pd.Series({2: 0.5, 3: 0.5})
    swap_unrelated = pd.Series({3: 1.0})
    assert risk.tracking_error(swap_correlated, b, cov) < 0.3 * risk.tracking_error(swap_unrelated, b, cov)


def test_missing_names_count_as_zero_weight():
    cov = pd.DataFrame([[0.04, 0.0], [0.0, 0.04]], index=[1, 2], columns=[1, 2])
    assert risk.tracking_error(pd.Series({1: 1.0}), pd.Series({1: 0.5, 2: 0.5}), cov) == pytest.approx(
        math.sqrt(0.25 * 0.04 * 2)
    )


def test_covariance_is_annualised_and_shrinkage_keeps_variances():
    rng = np.random.default_rng(0)
    returns = pd.DataFrame(rng.normal(0, 0.01, (500, 3)), columns=[1, 2, 3])
    sample = risk.covariance(returns)
    assert sample.loc[1, 1] == pytest.approx(returns[1].var() * 252)
    shrunk = risk.covariance(returns, shrinkage=0.5)
    assert np.allclose(np.diag(shrunk), np.diag(sample))
    assert abs(shrunk.loc[1, 2]) == pytest.approx(abs(sample.loc[1, 2]) * 0.5)


def test_log_returns():
    prices = pd.DataFrame({1: [100.0, 110.0, 99.0]})
    r = risk.log_returns(prices)
    assert r[1].tolist() == pytest.approx([math.log(1.1), math.log(0.9)])
