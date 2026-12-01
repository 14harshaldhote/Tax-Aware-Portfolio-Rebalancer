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


def ledoit_wolf(returns: pd.DataFrame) -> tuple[pd.DataFrame, float]:
    """Annualised Ledoit-Wolf covariance and the shrinkage intensity it chose.

    With 50 stocks and a year of daily data the sample covariance has 1,275 numbers estimated from
    252 observations: its extreme eigenvalues are too extreme, and an optimizer pours weight into
    exactly those errors. Ledoit and Wolf (2004) blend it with a structured target F (here the
    average variance times the identity) and pick the blend delta that minimises expected error:

        Sigma = delta * F + (1 - delta) * S,   delta = min(1, max(0, (pi - rho) / gamma) / T)

    pi is how noisy the sample entries are, gamma how far S is from F. No tuning knob.
    """
    x = returns.dropna().to_numpy()
    t, n = x.shape
    x = x - x.mean(axis=0)
    sample = x.T @ x / t
    mu = np.trace(sample) / n
    target = mu * np.eye(n)
    gamma = float(np.sum((sample - target) ** 2))
    pi = float(np.sum((x ** 2).T @ (x ** 2)) / t - np.sum(sample ** 2))
    delta = 0.0 if gamma == 0 else min(1.0, max(0.0, pi / gamma / t))
    shrunk = delta * target + (1 - delta) * sample
    return pd.DataFrame(shrunk * TRADING_DAYS, index=returns.columns, columns=returns.columns), delta


def factor_covariance(returns: pd.DataFrame, factors: int = 5) -> pd.DataFrame:
    """Annualised covariance from a statistical factor model: Sigma = B F B' + D.

    The first k principal components of the returns act as factors (in practice the market, then
    sector-like groups). B holds each stock's loadings, F the factor variances, D each stock's own
    (idiosyncratic) variance. 50 stocks need 5 x 50 loadings + 5 + 50 numbers instead of 1,275, so
    the estimate is far more stable, and it tells you which bets drive tracking error.
    Commercial models (Barra, Axioma) use named fundamental factors instead of PCA.
    """
    x = returns.dropna()
    x = x - x.mean()
    sample = np.cov(x.to_numpy(), rowvar=False)
    values, vectors = np.linalg.eigh(sample)
    order = np.argsort(values)[::-1][:factors]
    loadings = vectors[:, order] * np.sqrt(values[order])        # B with F = I
    common = loadings @ loadings.T
    specific = np.clip(np.diag(sample) - np.diag(common), 1e-10, None)
    return pd.DataFrame((common + np.diag(specific)) * TRADING_DAYS, index=returns.columns, columns=returns.columns)


def estimate(returns: pd.DataFrame, model: str = "ledoit_wolf") -> pd.DataFrame:
    """The risk model the optimizer uses: "sample", "ledoit_wolf" (default) or "factor"."""
    if model == "sample":
        return covariance(returns)
    if model == "ledoit_wolf":
        return ledoit_wolf(returns)[0]
    if model == "factor":
        return factor_covariance(returns)
    raise ValueError(f"Unknown risk model {model!r}")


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
