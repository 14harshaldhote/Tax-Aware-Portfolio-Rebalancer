# 0001. Spring owns the money, Python owns the maths

**Status:** accepted

## Context
The system needs two quite different kinds of code. Lot accounting, trades, approvals and audit must be
transactional and boring. Covariance, optimisation and backtests need numpy, pandas and a QP solver.

## Decision
Two services with a hard boundary. Only the Spring API writes lots, trades, closures and wash-sale
events, inside database transactions. The Python engine reads prices and lots. The only thing it
writes is the proposal JSON on `optimization_run`, and only while it holds that run's claim.

## Consequences
- An optimizer bug produces a bad proposal, and a second person must approve it. It can't move a share.
- Each side uses the best tools for its job (JPA, Spring Security; cvxpy, pandas).
- The cost is two runtimes and a network hop. Synchronous calls carry timeouts (3 s to connect,
  30 s to read), and the API stays up if the engine is down, with only maths endpoints failing.
- Some rules exist on both sides. The engine avoids wash sales when proposing, and Spring
  enforces them when executing, because data can change between the two.
