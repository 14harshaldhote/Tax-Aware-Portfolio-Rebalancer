# 0008. Ledoit-Wolf shrinkage as the default risk model

**Status:** accepted

## Context
The optimizer trusts the covariance matrix completely. A sample covariance of 50 stocks from one year
of data is noisy. Its smallest eigenvalues are too small, so the optimizer sees fake hedges and
takes concentrated bets that don't track out of sample.

## Decision
Default to Ledoit-Wolf shrinkage toward a scaled identity, with the optimal intensity computed from
the data (checked against scikit-learn's formula). A 5-factor PCA model and the raw sample are
available per proposal (`riskModel`).

## Consequences
- More stable weights from one rebalance to the next, and a well-conditioned QP.
- One line to switch models, which makes it easy to compare them in an interview or a backtest.
- A fundamental factor model (Barra- or Axioma-style, with style factors) would be better still.
  That needs vendor data.
