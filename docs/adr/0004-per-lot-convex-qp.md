# 0004. A per-lot convex QP, solved with cvxpy

**Status:** accepted

## Context
Tax depends on which lot is sold, not just how many shares. The trade-off between tracking error
and tax has to be explicit and tunable.

## Decision
The decision variables are dollars sold per lot and dollars bought per security. The objective is
TE², plus λ × the tax of each lot sold, plus a turnover and spread cost. That is a convex QP. It is
solved with cvxpy and the Clarabel solver. The wash-sale "harvest or buy" choice is handled by two
passes instead of integer variables.

## Consequences
- One global optimum, solved in milliseconds for a book this size, with free tools.
- λ gives a frontier (TE against tax) that an advisor can choose from.
- An early try with SciPy's SLSQP stalled on this shape, which is why the project uses a dedicated
  QP solver.
- Whole shares are handled by rounding, not mixed-integer programming, and that costs a few basis
  points of TE. A commercial MIP solver (Gurobi, MOSEK) would make it exact.
