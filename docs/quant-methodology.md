# Quant methodology

Plain-language notes on the maths in `quant/app`, in the order the engine uses it. Every formula
here maps to a function you can read and a test that checks it.

## 1. Returns and covariance (`risk.py`)

- Daily **log returns** from adjusted closes: `r_t = ln(P_t / P_{t-1})`. Adjusted closes already
  account for splits and dividends, so a 10-for-1 split is not a −90% day.
- One year (252 trading days) of returns gives a covariance matrix `Σ`, annualised by × 252.

The plain sample covariance of 50 stocks estimates 1,275 numbers from 252 days, so it is noisy, and
the optimizer exploits the noise (it "finds" hedges that aren't there). Two fixes are available:

| Model | Idea | Function |
| --- | --- | --- |
| **Ledoit-Wolf** (default) | `Σ̂ = δ·F + (1−δ)·S`: shrink the sample `S` toward a scaled identity `F = μI`, where `μ` is the average variance. `δ` is chosen analytically to minimise expected error. The test checks it matches scikit-learn's formula. | `risk.ledoit_wolf` |
| **Factor model** | PCA on the returns: the top 5 components are the common factors (market, sectors), and the rest is specific risk on the diagonal. `Σ = B·Λ·B' + D`. Fewer parameters, always positive definite. | `risk.factor_covariance` |
| Sample | As is. Kept for comparison. | `risk.covariance` |

## 2. Tracking error

With portfolio weights `w` and benchmark weights `b`, the active weights are `a = w − b` and

```
TE = sqrt(a' Σ a)          annualised, e.g. 0.012 = 1.2%
```

It answers "how far, typically, will my return be from the index's in a year". Cash counts as a
zero-return holding, so idle cash adds tracking error. Function: `risk.tracking_error`.

## 3. Tax lots and the harvest scan (`harvest.py`)

- Each purchase is a **lot** with its own date and basis. Held more than 365 days is long-term
  (taxed at `tax_rate_lt`, 20% by default), otherwise short-term (37%).
- A lot is a **harvest candidate** when `(P − basis) / basis ≤ −threshold` (5% by default).
- **Tax saved** = loss × the rate for its term.
- **Replacements** are the three most correlated names in the same sector, never the same wash-sale
  group (GOOG and GOOGL count as one security).
- A candidate is **blocked** if that security or its twin was bought in the last 30 days: selling
  it now would be a wash sale.

## 4. The tax-aware optimizer (`optimizer.py`)

Decision variables, as fractions of account value `V`:

- `s_j` = dollars sold from lot `j`, between 0 and the lot's value
- `x_i` = dollars bought of security `i`, ≥ 0

New weights are `w = h − A·s + x`, where `h` is today's weights and `A` maps each lot to its security.

```
minimise   (w − b)' Σ (w − b)                 tracking error squared
         + λ · Σ_j τ_j · g_j · s_j            tax: g_j = (P − basis)/P, τ_j = 37% or 20%
         + (κ + c) · (Σ s + Σ x)              turnover penalty κ plus trading cost c (spread_bps)

subject to cash after trading ≥ cash_target · V
           Σ g_j s_j · V ≤ gain_budget                     (optional, for transitions)
           |sector weight − benchmark sector weight| ≤ m  (optional)
           x_i = 0 for restricted or excluded names
```

- `g_j` is negative for a loss, so selling a loss lot **lowers** the objective. Harvesting falls out
  of the maths with no special case.
- **λ is the dial.** λ = 0 tracks the index whatever the tax. A large λ avoids gains and harvests
  losses. Because TE enters squared, useful λ values are small (0.01 to 0.1). The frontier
  endpoint solves a range of λ and plots TE against tax.
- It is **convex** (one quadratic, everything else linear), so the solver finds the global optimum.
  It uses cvxpy with the Clarabel solver, both free.

**Wash sales inside one rebalance.** Selling XOM at a loss and buying XOM in the same proposal would
disallow the loss. "Either harvest it or buy it" is a yes/no choice per security, which makes the
problem mixed-integer. Instead it solves twice:
1. A relaxed pass shows, per security, whether it is mainly being harvested or bought.
2. Harvested names (and their twins) can't be bought, and bought names have their loss lots frozen. Then it solves again.

Names bought in the last 30 days start with their loss lots frozen.

**Whole shares** round trades down, then spend the leftover cash one share at a time on the most
underweight names. That costs a few basis points of TE. A mixed-integer solve would be exact but
needs a commercial solver at this size.

**Exclusions** drop names from the benchmark (renormalised) and forbid buys. Existing positions are
wound down only as fast as taxes allow.

## 5. Wash sales after the fact (Spring, `WashSaleService`)

The optimizer avoids wash sales. The ledger still has to handle the ones that happen, for example
a buy in a sibling account. A loss sale and a purchase of the same or a substantially identical
security within 30 days either side, anywhere in the household, are matched share for share:

- The disallowed loss is added to the replacement shares' basis, so it is deferred, not lost.
- The sold shares' holding period carries over (`holding_since`).
- If the replacement is in an IRA the loss is gone for good.

Under `wash_sale_policy = BLOCK` the trade is refused instead.

## 6. Netting (`CapitalLossNetting`)

This is Schedule D in code. For each household and year:
1. Net short-term and long-term separately, including last year's carryforward.
2. A net loss on one side offsets a gain on the other.
3. A remaining net loss offsets up to $3,000 of ordinary income, short-term first.
4. The rest carries forward and keeps its character.

## 7. Backtest and tax alpha (`backtest.py`)

Two books start from the same cash in the benchmark and see the same prices:

- **naive** trims overweights oldest-first and buys underweights. It never looks at tax.
- **tax-aware** runs the optimizer with the wash-sale rules.

```
tax alpha = (tax paid by naive − tax paid by tax-aware) / starting value / years
```

It is reported twice. **Before liquidation** counts only tax paid along the way. **After
liquidation** pretends both books are sold on the last day. Harvesting mostly *defers* tax, because
replacements are bought lower and their bigger gain shows up at the end. The second number is the
honest one: on the seeded data it is about 1.1% a year against 4.5% before liquidation.

Honesty rules built in:

- **No survivorship bias.** Index membership is point in time (`benchmark_weight.as_of`), and a
  delisted name is sold at its last price on `delisted_on`. A survivors-only run overstates returns,
  and a test proves it.
- **Costs.** Both books pay `spread_bps` on every dollar traded.
- **Pre-tax difference is reported separately.** The two books don't hold the same stocks, so part
  of the gap is luck, not tax skill.
- **Trigger.** `calendar` trades monthly. `threshold` checks daily and trades when a name has drifted
  from the weights chosen last time, cash has built up, or a new loss is harvestable.

## 8. Attribution (`analytics.brinson`)

Brinson-Fachler splits one period's active return by sector `k`. `w` is a weight, `R` is a return,
`P` means portfolio and `B` means benchmark:

```
allocation_k   = (wP_k − wB_k) · (RB_k − RB_total)   betting on the right sectors
selection_k    = wB_k · (RP_k − RB_k)                 picking better names within a sector
interaction_k  = (wP_k − wB_k) · (RP_k − RB_k)        both at once
```

The three add up exactly to the active return, which the test checks. Holdings at the start date are
rebuilt from today's lots by undoing later trades.

## 9. Giving shares to charity (`analytics.charity_plan`)

Donating a long-term lot gives the same deduction as cash at market value, and its gain is never
taxed. So the best lots to give are long-term ones with the highest gain per dollar,
`(P − basis) / P`. Short-term lots deduct only their cost, so they are skipped. The investor can
buy the same names back with the cash they would have donated, which resets the basis higher. The
wash-sale rule applies only to losses, so this is allowed.

## What is simplified

- Flat federal rates. No state tax, no NIIT, no AMT.
- Prices are synthetic by default (a Stooq script loads real ones locally).
- Executions happen at the close with no market impact beyond the spread.
- The backtest settles tax yearly from outside the account.
