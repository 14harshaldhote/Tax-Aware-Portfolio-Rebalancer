# Interview prep

Notes for talking about this project in a quantitative engineering interview: the pitch, the
domain in plain words, the questions likely to come up with answers you can defend, the numbers
worth remembering, and the honest weak spots. Every answer points at the code, so you can open
the file if they ask "show me".

For the guided demo, see [walkthrough.md](walkthrough.md). For the maths, see
[quant-methodology.md](quant-methodology.md).

---

## 1. The pitch

**In 30 seconds.** "I built a tax-aware rebalancer for direct-indexed equity accounts. It keeps
each account close to its index while selling losing tax lots to bank losses, without breaking
the wash-sale rule. A Spring Boot service owns the ledger: lots, trades, approvals and the audit
trail. A Python engine does the maths: covariance, harvest scans, and a convex optimiser that
trades tracking error against tax lot by lot. The backtest shows about 4.3% a year of tax alpha
before liquidation, but only about 0.9% after, because harvesting mostly defers tax. I report both
numbers."

**In two minutes**, add three things:

1. **Why it's hard.** Tax depends on *which lot* you sell, not just which stock. A rebalance has to
   choose lots, respect the 30-day wash-sale window across the whole household, and still track
   the index.
2. **How it's built.** Money and maths are separate (ADR 0001). Proposals are asynchronous: the API
   answers 202 straight away, and a worker solves the proposal from a Redis Stream. Approval is
   maker-checker. The trades, lot closures and wash-sale adjustments all commit in one transaction,
   under locks taken in a fixed order.
3. **What I'd say to a sceptic.** The tax alpha is mostly deferral, and I show the
   after-liquidation number. The backtest is survivorship-free. The covariance is shrunk because
   an optimiser exploits noise.

---

## 2. The domain in plain words

| Term | Meaning | In the code |
| --- | --- | --- |
| Direct indexing | Owning the index's stocks yourself instead of a fund. Each stock, and each purchase of it, has its own cost basis, so losers can be sold individually | the whole project |
| Tax lot | One purchase: date, shares, price paid (basis). Selling 100 shares means choosing which lots they come from | `tax_lot`, `TaxLot.java` |
| FIFO / HIFO | First in, first out (oldest lot first) / highest cost first (smallest gain or biggest loss) | `FifoLotSelector`, `HifoLotSelector` |
| Short vs long term | Held a year or less: taxed at 37% here; longer: 20% (flat federal rates, a stated simplification) | `TaxTerm`, `portfolio.tax_rate_*` |
| Tax-loss harvesting | Selling a lot below its basis to realise a loss, which offsets gains elsewhere, then buying something similar so the exposure stays | `harvest.py` |
| Wash sale | If you buy the same or a "substantially identical" security within 30 days before or after a loss sale, the loss is disallowed and added to the new shares' basis | `WashSaleService`, ADR 0007 |
| Netting | Short-term and long-term results offset each other. A net loss offsets up to $3,000 of ordinary income a year; the rest carries forward | `CapitalLossNetting` |
| Tracking error | How far the portfolio's returns are expected to stray from the index: the square root of (w − b)'Σ(w − b), where w is our weights, b the index's and Σ the covariance | `risk.tracking_error` |
| Tax alpha | Extra after-tax return from managing taxes, per year | `backtest.py` |
| Drift | How far a weight has moved from where it should be | `analytics.rebalance_check` |

Coming from banking, the useful comparison is that a lot is like a position with its own booking
history. The ledger rules (no negative lots, every sale traced to lots, an audit trail, four-eyes
approval) are the same disciplines as a trading book's.

---

## 3. Questions to expect

Each answer is short on purpose: give it, then let them pull on the thread. The *follow-up* line is
the next question they'll probably ask.

### Quant

**How does the optimiser decide what to trade?**
One convex quadratic programme per proposal: minimise TE² + λ·(tax on each lot sold) + turnover
and spread costs, subject to cash, optional gain budget, sector limits and exclusions. Decision
variables are dollars sold *per lot* and dollars bought *per security*. A loss lot has negative
tax, so selling it lowers the objective: harvesting falls out of the maths with no special case.
`quant/app/optimizer.py`.
*Follow-up: why squared TE?* It keeps the problem a convex QP (fast, globally optimal, free
solvers). The price is that λ has odd units, so useful values are small (0.01 to 0.1 in the API,
λ = 1 in the backtest). The frontier endpoint shows the trade-off across λ.

**Why per lot and not per stock?**
Two lots of the same stock can have opposite tax consequences. Per lot, the optimiser picks
HIFO-like sales by itself when that's best, and can still sell a gain lot if tracking needs it.

**How do you stop a wash sale inside one rebalance?**
"Harvest this name or buy it" is a yes/no choice, which would make it mixed-integer. Instead it
solves twice. A relaxed pass shows which side each name is on. The second pass forbids buying
harvested names (and their twins, like GOOG/GOOGL) and freezes loss lots of names being bought.
Names bought in the last 30 days start frozen. `optimizer.optimize`.
*Follow-up: is that optimal?* Not guaranteed, it's a heuristic. A MIP solver would be exact but
needs a commercial licence at this size. On this data the second pass loses very little.

**Why shrink the covariance?**
50 names over 252 days gives a noisy sample covariance, and an optimiser leans hardest on exactly
the errors (it "finds" hedges that aren't real). Ledoit-Wolf blends the sample with a structured
target by the optimal amount. A 5-factor PCA model is also there. `risk.py`, ADR 0008.

**Is your tax alpha real?**
Partly. About 4.3% a year before liquidation and about 0.9% after. Harvested losses lower the
basis of the replacements, so much of the benefit is deferral: you pay later. Deferral still has
value (time value, step-up at death, donating appreciated lots), but the honest headline is the
after-liquidation number. `backtest.py`.

**What about survivorship bias?**
Index membership is read point in time (`benchmark_weight.as_of`), and a stock with `delisted_on`
is sold on that date at its last price. A test shows that a survivors-only backtest overstates
returns. `test_survivors_only_backtest_overstates_returns`.

**How do you know when to rebalance?**
A threshold trigger measured against the weights chosen at the last rebalance, not the index. The
tax-aware book deliberately sits off-index, so measuring against the index would fire constantly.
It fires on 2 points of drift, idle cash, or a new harvestable loss. `analytics.rebalance_check`.

**How would you extend the risk model?**
Use a fundamental factor model (sector, size, value, momentum) with specific risk, as a vendor
model like Barra or Axioma would provide. Add a turnover-aware transaction cost model instead of
a flat spread. Use multi-period optimisation for the transition plan.

### System design

**Walk me through a proposal end to end.**
POST → the API saves a PENDING run and its stream message in one transaction (outbox) → 202. The
worker reads `optimization.requested`. It claims the run with a conditional UPDATE, reads lots
and prices in one REPEATABLE READ snapshot, solves, and saves the result only if it still owns the
claim. The dashboard polls the run. An approver approves, and in one transaction the API locks the
run, then the household's portfolios in id order, checks the portfolio version, writes trades, lot
closures and wash-sale adjustments, and puts `trades.executed` in the outbox. `docs/architecture.md`.

**What if the worker dies mid-solve?**
The message is unacknowledged, so XAUTOCLAIM hands it to another worker after a minute. The claim
in Postgres goes stale after 5 minutes and can be taken over. The old worker's save is ignored
because it no longer owns the claim. After 5 deliveries the message goes to the dead-letter
stream. `worker.py`, `repository.claim_run`.

**Two people approve the same proposal at once?**
`SELECT ... FOR UPDATE` on the run row. The second waits, then sees APPROVED and gets a 422. And if
anything traded since the proposal was solved, the version check refuses it with a 409 rather
than applying trades to holdings that have changed. ADR 0005.

**Why Redis Streams and not Kafka?**
It has the semantics needed here: persisted messages, consumer groups, at-least-once delivery,
and redelivery of pending messages. Redis is already in the stack for caching, and the volume is
hundreds of events a night. It gives up long retention, replay and partitions. Moving to Kafka
only changes the publisher and consumers. ADR 0002.

**How do you get events out reliably when Postgres and Redis can't share a transaction?**
Transactional outbox: write the event row in the business transaction, publish after commit, and
a relay sends anything missed. That's at least once, so consumers are idempotent. ADR 0009,
`docs/scale.md`.

**How does it scale to 50,000 accounts?**
- The nightly review walks portfolios in keyset pages and checks a few at a time.
- Solves fan out to as many workers as you run.
- ShedLock keeps the job on one instance.
- A circuit breaker stops a sick engine from being hammered.
- Prices are partitioned by year.
- Reads can go to a replica.

The API itself is stateless, so you run more instances behind a load balancer. `docs/scale.md`.

**What happens when the quant engine is down?**
It retries only when the request clearly never ran (connection refused, 502/503/504). After half
of the last 20 calls fail, the circuit opens: callers get a 503 at once for 30 s instead of tying
up threads waiting for timeouts. `QuantResilience`.

### Java and Spring

- **Why `@Transactional(readOnly = true)` on reads?** Hibernate skips dirty checking, and it lets
  the replica routing send those reads to a replica.
- **Optimistic or pessimistic locking?** Both, for different jobs:
  - Pessimistic row locks serialise trades on a household.
  - `@Version` catches a proposal solved against holdings that have since changed.
  - `lock_timeout` of 5 s turns a long wait into a 409 instead of a hung request.
- **How is money represented?** `BigDecimal` in Java, `NUMERIC` in Postgres, rounded HALF_EVEN to
  cents only at the edges (`Money.java`). The optimiser works in floats, and Spring re-derives
  every amount from shares × price when it books the trade.
- **Why does the API boot fast?** Spring AOT plus a CDS archive in the image: about 3.5 s instead
  of 6 s. A GraalVM native image would be faster still, at the cost of much longer builds.
- **How is access controlled?** Roles in our own signed JWT, plus portfolio membership checked by
  one interceptor on every `/portfolios/{id}` path. A non-member gets 404, not 403, so ids can't
  be probed.

### Python

- **Why cvxpy?** You write the maths as maths, it checks convexity, and it can switch solvers. The
  solver is Clarabel (open source, interior point).
- **How do you keep the reads consistent?** One REPEATABLE READ, read-only transaction per solve.
  Postgres MVCC means it takes no locks and never blocks the API's writes.
- **Typing and tests?** mypy on `app/`, ruff, and pytest with an 80% coverage floor. The worker is
  tested against fakeredis.

### Testing

- **How do you know the tax code is right, not just covered?** Two ways beyond example tests.
  - Property tests state rules and try a thousand inputs. For example, loss netting never creates
    or loses a dollar, and HIFO never realises more gain than FIFO.
  - Mutation testing (PIT) breaks the code on purpose and checks a test fails: 28 of 36 mutants
    killed. The 8 survivors are equivalent, `< 0` vs `<= 0` at exactly zero, where both give the
    same answer.
- **Two services in two languages: how do they stay in step?** The engine's OpenAPI schema is
  committed. A Python test fails if it drifts, and a Java test checks every DTO field against it.
  So a renamed field fails CI instead of becoming a silent null.
- **End to end?** Playwright runs the maker-checker flow on the real stack, and axe checks WCAG AA.
  Its first run found two real accessibility bugs. See [testing.md](testing.md).

### Banking controls

- **Maker-checker:** whoever proposed a run can't approve it. Enforced in the service *and* by a
  CHECK constraint.
- **Pre-trade checklist:** before approving, the approver sees each control passed or failed: a
  second person, no restricted or excluded buys, cash stays positive, gains within the yearly
  budget, tracking error falls, prices unchanged since the solve. Blocking checks are also enforced
  where the trade happens; the list makes the reasoning visible.
- **Audit:** an append-only `audit_event` table where each row stores a hash of the previous one.
  The verify endpoint recomputes the chain and reports the first tampered row.
- **Idempotency:** an `Idempotency-Key` header replays the first response for 24 h. A retry over a
  bad network can't trade twice.
- **Secrets:**
  - The account number is AES-256-GCM encrypted and only ever shown masked.
  - Refresh tokens are rotated on every use.
  - A JWT deny-list handles logout.

---

## 4. Numbers worth remembering

| What | Number | Where it comes from |
| --- | --- | --- |
| Tax alpha, before / after liquidation | 4.49% / 1.10% a year | Seeded 2-year backtest, λ = 1, 5 bp spread |
| Tracking error, naive vs tax-aware | 0.25% vs 2.43% | Same backtest |
| Solve time | about 0.1 s for 154 lots | Measured on the seeded "Core direct index" book |
| API start-up | about 3.5 s (from 6 s) | Spring AOT + CDS, measured |
| Tests | 120 Java, 103 Python, 16 web unit, 4 browser end-to-end | `mvn verify`, `pytest`, `vitest`, `playwright` |
| Coverage floors | Java 85% lines; Python 80%; web 50% lines | CI fails below these |
| Universe | 50 large-cap US stocks | `V2__reference_data.sql` |

---

## 5. Weak spots, and what to say

Saying these first is stronger than being caught on them.

| Weak spot | What to say |
| --- | --- |
| Synthetic prices | The generator has market and sector factors, so stocks in a sector move together and the harvest and risk maths get exercised. `scripts/fetch_prices.py` loads real Stooq prices. The method doesn't change |
| Flat federal tax rates; no state tax, NIIT or AMT | Rates are per portfolio, so adding a rate schedule is a data change. The backtest and transition-plan responses carry an `assumption` field saying so |
| Whole shares by rounding | Rounding down and then topping up costs a few basis points of TE. An exact answer needs a MIP solver |
| Two-pass wash-sale heuristic | Not guaranteed optimal. Same fix: MIP |
| End-of-day execution, fixed spread | No market impact model. For a $1m account in large caps that's reasonable; for size it isn't |
| Own JWT instead of Entra ID | A deliberate choice for a self-contained demo. The roles map one-to-one to Entra app roles (ADR 0006) |
| Single region, no live DR | Backups and a restore drill are written down in [deployment.md](deployment.md); multi-region isn't built |

---

## 6. Questions to ask them

- How do you handle wash sales across accounts held at different custodians?
- Do you optimise per account overnight, or do you run some accounts intraday when the market
  moves sharply?
- What risk model do you use, and how often is it refreshed?
- How do you measure and report tax alpha to clients: before or after liquidation?
- Where's the line between the quant research code and the production engineering code?
