# Walkthrough and Q&A

A ten-minute tour for someone reviewing the project, followed by the questions it was built to
answer and where the answer lives in the code.

## The ten-minute tour

1. **The problem (1 min).** A direct-indexing account holds the index stocks themselves, so it can
   sell individual losers to bank tax losses while staying close to the index. The hard part is
   doing that lot by lot without breaking the wash-sale rule or drifting from the index.
2. **Sign in as `demo@rebalancer.local`** (password `demo1234`). The Overview shows holdings against
   the index, tracking error, the rebalance check ("worth a look" and why) and attribution.
3. **Harvest tab.** Lots down more than 5%, the tax each would save, correlated replacements, and
   which are blocked by a recent purchase.
4. **Optimize tab.** The frontier: each point is one solve, tracking error against tax. Pick λ,
   set constraints (spread, sector limit, whole shares, risk model), and add an ESG exclusion.
   Run it. The proposal arrives a moment later from the worker.
5. **Maker-checker.** The client can't approve their own proposal. Sign in as `approver@` and
   approve it. The trades, lot closures and any wash-sale matches are written in one transaction.
   The Activity tab shows the audit trail.
6. **Taxes tab.** Netting across the household, the $3,000 offset, the carryforward, wash sales
   across accounts (including one lost to an IRA), corporate actions, and the charity planner.
7. **Backtest tab.** Naive against tax-aware. Tax alpha is about 4.5% a year before liquidation but
   about 1.1% after, because harvesting defers tax more than it saves it.

## Questions and where the answers are

| Question | Short answer | Look at |
| --- | --- | --- |
| How do you trade off tracking error against tax? | One convex QP: TE² + λ·tax + costs. λ moves along a frontier | `quant/app/optimizer.py`, [methodology §4](quant-methodology.md#4-the-tax-aware-optimizer-optimizerpy) |
| Why per lot and not per security? | Tax depends on which lot is sold. HIFO is a special case the optimizer finds on its own | `optimizer._Model` |
| How do you avoid wash sales inside one rebalance? | Two-pass solve: decide harvest-or-buy per security, then forbid the other | `optimizer.optimize` |
| And across accounts? | Household-wide share-for-share matching, basis adjustment, holding-period tacking | `WashSaleService`, [ADR 0007](adr/0007-wash-sales-adjust-basis.md) |
| What stops two approvals from double-spending? | Household locks in id order, plus a version check for stale proposals | `TradeService.lockHousehold`, [ADR 0005](adr/0005-pessimistic-locks-and-versions.md) |
| What if the worker crashes mid-solve? | Atomic claim, XAUTOCLAIM, sweeper; owner-checked saves | `worker.py`, `repository.claim_run`, `StuckRunSweeper` |
| Why Redis Streams and not Kafka? | Same semantics, one less system, fits the volume | [ADR 0002](adr/0002-redis-streams-instead-of-kafka.md) |
| Why is the covariance shrunk? | Sample covariance of 50 names from 252 days is noisy, and the optimizer exploits noise | `risk.ledoit_wolf`, [ADR 0008](adr/0008-shrinkage-by-default.md) |
| Is the tax alpha real? | Partly: most of it is deferral. The after-liquidation number is the honest one | `backtest.py`, [methodology §7](quant-methodology.md#7-backtest-and-tax-alpha-backtestpy) |
| Survivorship bias? | Point-in-time index membership and forced sales of delisted names; a test shows the bias | `test_survivors_only_backtest_overstates_returns` |
| How is access controlled? | Roles in the JWT, plus membership per portfolio, checked on every request | `PortfolioAccessInterceptor`, [ADR 0006](adr/0006-own-jwt-roles-not-entra.md) |
| How would an auditor trust the log? | Hash-chained, append-only `audit_event`, plus a verify endpoint | `AuditService` |
| What happens on a client retry? | `Idempotency-Key` replays the first response for 24 h | `IdempotencyFilter` |
| How do you know the code is any good? | 81 Java, 69 Python and 13 web tests; static analysis and coverage floors in CI | README "Code quality" |
| What would you do next? | A fundamental factor model, real-time prices, Entra ID, Kafka at scale, an MIP solver for whole shares | the "Consequences" in each ADR |

## Known simplifications

Flat federal tax rates, synthetic prices by default, end-of-day execution with a fixed spread, and
no state tax, NIIT or AMT. Each one is stated where it matters (API responses carry an
`assumption` field).
