"""Risk maths: returns, covariance, correlation and tracking error.

All inputs are pandas objects indexed by security id, so the maths cannot silently misalign
two stocks (a classic bug with bare NumPy arrays).
"""

from __future__ import annotations

import numpy as np
import pandas as pd

TRADING_DAYS = 252


def log_returns(prices: pd.DataFrame) -> pd.DataFrame:
    """Daily log returns from a (dates x securities) price matrix. ln(P_t / P_{t-1})."""
    return np.log(prices / prices.shift(1)).dropna(how="all")


def covariance(returns: pd.DataFrame, shrinkage: float = 0.0) -> pd.DataFrame:
    """Annualised covariance matrix.

    shrinkage blends the sample covariance toward its own diagonal (each stock's variance, zero
    correlation). A little shrinkage makes the matrix more stable when history is short; 0 = none.
    """
    sample = returns.cov() * TRADING_DAYS
    if shrinkage <= 0:
        return sample
    target = pd.DataFrame(np.diag(np.diag(sample)), index=sample.index, columns=sample.columns)
    return (1 - shrinkage) * sample + shrinkage * target


def correlation(returns: pd.DataFrame) -> pd.DataFrame:
    return returns.corr()


def tracking_error(weights: pd.Series, benchmark: pd.Series, cov: pd.DataFrame) -> float:
    """Annualised ex-ante tracking error: sqrt((w - b)' Sigma (w - b)).

    weights and benchmark are aligned on the covariance index; a missing name counts as weight 0.
    """
    active = weights.reindex(cov.index, fill_value=0.0) - benchmark.reindex(cov.index, fill_value=0.0)
    a = active.to_numpy()
    variance = float(a @ cov.to_numpy() @ a)
    return float(np.sqrt(max(variance, 0.0)))


def volatility(weights: pd.Series, cov: pd.DataFrame) -> float:
    w = weights.reindex(cov.index, fill_value=0.0).to_numpy()
    return float(np.sqrt(max(float(w @ cov.to_numpy() @ w), 0.0)))
