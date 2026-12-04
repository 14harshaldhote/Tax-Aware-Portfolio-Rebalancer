# Tax-Aware Portfolio Rebalancer

A web app that keeps an investor's stock portfolio close to a market index **while paying as little
tax as possible**. It picks which shares to sell lot by lot, harvests losses to offset gains, follows
the wash-sale rule, and shows in a backtest how much tax it saves compared with ordinary rebalancing.

![Portfolio overview](docs/screenshots/03-overview.png)

> Portfolio project. Tax rules are simplified (flat US federal rates, no state tax) and prices are
> synthetic by default. Not investment or tax advice.

**4.3% a year** of tax saved against a naive rebalancer in the backtest · **every sell picked lot by lot** · **no trade booked without a second person's approval**

## What makes it different

Most portfolio tools stop at "what weights should I hold?". The tax bill is decided one level
down, by **which lot** you sell, **when**, and **in which account**. That level is where this
project works.

| | Open-source optimisers (PyPortfolioOpt, Riskfolio-Lib, cvxportfolio) | Commercial direct-indexing platforms | This project |
| --- | --- | --- | --- |
| Optimises over | Portfolio weights | Tax lots | **Tax lots**, in one convex problem (cvxpy) |
| Wash-sale rule | Not modelled | Yes | **Across every account in the household**, including the loss that is lost for good when an IRA buys it back |
| Tax alpha reported | Not applicable | Usually before liquidation only | **Both**: before and after selling everything at the end, so deferral isn't sold as saving |
| Trade controls | None | Yes, behind closed doors | **Four-eyes approval, tamper-evident audit chain, idempotent APIs**, all in the open |
| Can you read the code? | Yes | No | **Yes** |

What you can see working in the screenshots below:

- **One slider, one trade-off.** λ sets how much tracking error you'll accept to avoid tax, and
  the frontier chart shows what each step costs in dollars.
- **A "needs attention" list for the whole book.** Proposals waiting for sign-off, accounts
  drifting from the index, losses worth harvesting and gains budgets nearly used, worst first.
- **A pre-trade checklist** that the approver sees before booking: second person, restricted
  stocks, cash, gains budget, tracking error and stale prices.
- **A transition planner** that moves a founder's concentrated stock into the index over several
  years without breaking a yearly gains budget.

## The problem it solves

Many wealthy investors don't buy an index fund. They own the index's stocks directly in their own
account. This is called *direct indexing*. It lets them do something a fund can't: sell individual
stocks at a loss to cut their tax bill.

But every rebalance is a tax decision.

- Selling a stock that has gone up realises a gain, and the investor pays tax on it.
- Never selling lets the portfolio drift away from the index. This is called *tracking error*.
- Selling at a loss saves tax, but buying the same stock back within 30 days cancels the saving
  (the *wash-sale rule*).
- The same stock bought at different times and prices is held as separate *tax lots*. Which lot
  you sell changes the tax. Selling the high-cost lot first (HIFO) can turn a taxable gain into a loss.

Doing this by hand across hundreds of lots and dozens of accounts is slow, and mistakes are costly.
This app does it automatically, and a person still approves every trade.

## What it does

| Feature | What it means for the investor |
| --- | --- |
| **Lot-level accounting** | Every purchase is tracked as its own lot with its cost and date. Sales use FIFO or HIFO, and short-term and long-term gains are kept apart (they're taxed at different rates) |
| **Tax-loss harvesting** | Finds positions down 5% or more, shows the tax each would save, and suggests a similar stock to buy instead, so the portfolio still tracks the index |
| **Wash-sale protection** | Blocks or adjusts a loss sale when the same stock (or a near-identical one like GOOG/GOOGL) was bought within 30 days, across every account in the household |
| **Tax-aware optimizer** | Suggests the trades that bring the portfolio back to the index for the least tax. One slider (λ) sets the balance between "track the index" and "avoid tax" |
| **Proposals with approval** | The optimizer only *proposes* trades. A second person must approve before anything is booked (four-eyes rule) |
| **Transition planner** | Moves a concentrated portfolio, such as a founder's stock, into the index over several years without realising more than a set amount of gains each year |
| **Backtest** | Runs a tax-aware strategy and a naive one side by side over price history, and reports the tax saved (*tax alpha*) |
| **Tax savings this year** | Each account shows the losses harvested so far this year, the tax they save at the account's rates, and net short- and long-term gains |
| **Capital gains budget** | A yearly limit on realised gains per account, with a meter that turns amber at 80% and red past the limit |
| **Needs attention** | One list across the whole book, worst first: proposals waiting for sign-off, accounts drifting from the index, losses worth harvesting, budgets nearly used and idle cash, each one click from the fix |
| **Household view** | All of a family's accounts together: combined value, the split by account, one tax year netted across them, and wash sales between accounts |
| **Pre-trade checklist** | Before approving, the approver sees each check passed or failed: a second person, no restricted buys, cash stays positive, gains within budget, tracking error falls |
| **Tax summary** | Nets short-term and long-term gains and losses for the year, applies the $3,000 offset against income, and carries the rest forward |
| **Audit trail** | Every sign-in, proposal, approval and trade is recorded in a tamper-evident log |
| **Client book** | Every household and its accounts on one page, with a switcher to jump to any account |
| **User administration** | An admin assigns roles, switches sign-ins on or off and sees what each role may do |

## How it works

```
 Browser (React dashboard)
        │  sign in, view, propose, approve
        ▼
 Spring Boot API (Java) ───── asks for the maths ────▶ Quant engine (Python)
   owns lots, trades, approvals,                        risk model, harvest scan,
   tax rules and the audit trail                        optimizer, backtest
        │                                                      │
        ▼                                                      ▼
 PostgreSQL (all records)                      Redis (cache and a job queue)
```

1. **Prices and holdings** are stored in PostgreSQL: 50 large US stocks, the benchmark index, and
   each portfolio's tax lots.
2. **The quant engine** works out how risky the portfolio is against the index (tracking error),
   which losses can be harvested, and what to trade. The optimizer weighs *tracking error* against
   *tax cost*, lot by lot.
3. **An advisor asks for a proposal.** The request goes on a queue, a worker solves it in the
   background, and the advisor sees the suggested sells (by lot) and buys.
4. **A different person approves it.** Only then does the API book the trades, update the lots and
   record everything in the audit trail.

## The benefit

On the demo data, over two years, the tax-aware strategy against a naive rebalancer (prices are synthetic, so the exact numbers shift a little with each seed):

| | Naive rebalancing | Tax-aware |
| --- | --- | --- |
| Tax paid along the way | $28,655 | **−$58,556** (harvested losses offset gains elsewhere) |
| Tax saved per year, as a share of the account | | **4.29% a year** |
| Tax saved if both portfolios were sold at the end | | **0.88% a year** |
| How closely it tracked the index (tracking error) | 0.25% | 2.49% |

Tax-loss harvesting mostly **defers** tax rather than removing it: the replacement shares are bought
cheaper, so more tax is due if everything is sold later. That's why the "sold at the end" number is
smaller. Deferring is still worth a lot, because the money stays invested and compounds, and lots
passed on to heirs or given to charity may never be taxed at all. The app shows both numbers so the
benefit isn't overstated.

For an advisory firm, the benefits are:
- Hours of manual lot-picking become a few seconds of computing.
- Wash-sale mistakes are caught before a trade, not after.
- Every decision has a second approver and an audit record.

## Screenshots

**Clients.** What needs attention across the book, worst first, next to every household's value split into cost and unrealised gain.
![Clients](docs/screenshots/02-clients.png)

**Overview.** Value, gain, return against the index and tracking error; this year's tax savings and the capital gains budget; performance and sector charts; holdings tinted green or red by gain.
![Overview](docs/screenshots/03-overview.png)

**Household.** A family's accounts together: combined value, the split by account, each account's tracking error and budget, one netted tax year and wash sales between accounts.
![Household](docs/screenshots/13-household.png)

**Client switcher.** Search and jump to any account of any client.
![Client switcher](docs/screenshots/04-switcher.png)

**Tax-loss harvesting.** Losses that can be harvested, the tax each saves, wash-sale flags, and correlated replacement stocks.
![Harvest](docs/screenshots/05-harvest.png)

**Optimizer.** The curve shows how much tax each point of tracking error costs. Pick the balance with the slider, add trading constraints, and run.
![Optimize](docs/screenshots/06-optimize.png)

**Proposal.** The suggested sells (by lot) and buys with a pre-trade checklist, waiting for a second person to approve. Here tracking error falls from 6.82% to 3.61%, and the checklist flags that the gains would pass the account's yearly budget.
![Proposal](docs/screenshots/07-proposal.png)

**Transition planner.** Moves a concentrated portfolio into the index over several years within a yearly gains budget, showing the gains realised and tracking error left each year.
![Transition](docs/screenshots/08-transition.png)

**Backtest.** Naive vs tax-aware over two years of prices: tax alpha before and after liquidation, and tax by year.
![Backtest](docs/screenshots/09-backtest.png)

**Taxes.** Year-by-year netting of short-term and long-term gains, wash-sale matches across the household's accounts, and a plan for giving shares to charity instead of cash.
![Taxes](docs/screenshots/10-taxes.png)

**Activity.** Buys in green, sells in red, with the reason for each trade, and the audit trail.
![Activity](docs/screenshots/11-activity.png)

**Users and roles.** The permission matrix, role toggles per user, sign-in on/off, and a check that the audit chain is intact.
![Users and roles](docs/screenshots/12-admin.png)

**Sign in.** Five demo users, one per role.
![Sign in](docs/screenshots/01-sign-in.png)

## Installation

### What you need

- [Docker Desktop](https://www.docker.com/products/docker-desktop/) (or Docker Engine with Compose)
- [Git](https://git-scm.com/)
- About 4 GB of free memory for the containers

### Run it

```bash
git clone https://github.com/14harshaldhote/Tax-Aware-Portfolio-Rebalancer.git
cd Tax-Aware-Portfolio-Rebalancer
docker compose up --build
```

The first build takes a few minutes. When it's done, a one-off job loads three years of prices and
two demo portfolios. Then open **http://localhost:3000**.

### Demo users

All demo users have the password `demo1234`. The sign-in page fills each one in with one click.

| User | Role | Can do |
| --- | --- | --- |
| `demo@rebalancer.local` | Client | View, propose and trade their own portfolios |
| `advisor@rebalancer.local` | Advisor | View, propose and trade for clients |
| `approver@rebalancer.local` | Approver | Approve or reject proposals made by someone else |
| `viewer@rebalancer.local` | Viewer | Read only |
| `admin@rebalancer.local` | Admin | Everything, plus user and role administration and the audit-trail check |

Three more clients (`chen@`, `okafor@` and `romero@rebalancer.local`, same password) own the other households in the client book.

**Try the main flow:**
1. Sign in as the advisor.
2. Pick *Legacy concentrated*, open **Optimize** and press **Run optimizer**.
3. Sign out, sign in as the approver, open the proposal and approve it.

### Other addresses

| Address | What |
| --- | --- |
| http://localhost:3000 | The dashboard |
| http://localhost:8080/swagger-ui.html | API documentation (try the calls in the browser) |
| http://localhost:8000/docs | Quant engine documentation |
| http://localhost:3001 | Grafana monitoring dashboard |

### Stop it

```bash
docker compose down        # stop
docker compose down -v     # stop and delete the data, to start fresh next time
```

### Without Docker

Running each service by hand (Java 21, Python 3.11+ and Node 20), and running the tests, are covered in the
[developer guide](docs/developer-guide.md#running-it-in-more-detail).

## Built with

Java 21 and Spring Boot 3 · Python, FastAPI and cvxpy · React, TypeScript and Tailwind · PostgreSQL ·
Redis · Docker · GitHub Actions and Azure Pipelines

## Learn more

- [Developer guide](docs/developer-guide.md): architecture, code layout, API, tax rules, security,
  scaling, testing and code quality
- [Quant methodology](docs/quant-methodology.md): the maths behind the optimizer, risk model and backtest
- [Walkthrough](docs/walkthrough.md): a guided tour of the app
- [Design decisions](docs/adr/README.md): why each technical choice was made
