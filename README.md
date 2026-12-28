# Quantum-Safe Tax-Aware Portfolio Rebalancer

### Pays less tax, lot by lot. Proves every trade with post-quantum signatures.

**Two people can make the same trade on the same day and get very different tax bills.** The
difference is which shares they sold. This app makes that choice for you, lot by lot, keeps the
portfolio close to its index, and makes sure no trade goes through without a second person
approving it. It is also built for a world with quantum computers: its records, links and backups
are protected with the new post-quantum standards.

![Portfolio overview](docs/screenshots/03-overview.png)

> Portfolio project, MIT licensed. Tax rules are simplified (flat US federal rates, no state tax) and
> prices are synthetic by default. Not investment or tax advice.

**4.3% a year** of tax saved against a naive rebalancer in the backtest · **every sell picked lot by lot** · **no trade booked without a second person's approval** · **quantum-safe from the browser to the backups**

## The same trade, two tax bills

Say you bought 10 shares of a company at $100 in 2021, and 10 more at $180 in 2024. Today it trades
at $150, and you need to sell 10 shares.

| You sell | What the tax office sees |
| --- | --- |
| The 2021 shares (oldest first, the usual default) | A **$500 gain**, and tax to pay on it |
| The 2024 shares (highest cost first) | A **$300 loss**, which lowers your tax |

Same stock, same day, same number of shares. One choice, an $800 swing in what you report. Now
picture this across 50 stocks, hundreds of lots, several family accounts and a market that moves
every day. Nobody does that well by hand. This app does it in seconds, and shows its working.

## Things most investors never hear about

These rules decide real money every year. Most people only learn them from an unexpected tax bill.

- **The 61-day trap.** Sell at a loss and buy the same stock back within 30 days before *or* after,
  and the loss doesn't count yet (the *wash-sale rule*). It counts if your spouse buys it too, in
  their own account.
- **The IRA black hole.** If the buy-back happens inside an IRA, the loss isn't just delayed, it is
  gone for good. The app watches every account in the household for exactly this.
- **GOOG and GOOGL are the "same" stock.** Two share classes of one company count as substantially
  identical, so swapping one for the other doesn't dodge the rule. The app knows these pairs.
- **One day can nearly halve the tax.** Gains on shares held a year or less are taxed like salary,
  up to 37% federally. Hold one day longer than a year and the top rate drops to 20%. The app keeps
  short-term and long-term apart and knows which lot crosses the line when.
- **$3,000 a year, unchanged since 1978.** A net loss can offset only $3,000 of ordinary income each
  year. The rest carries forward, keeping its short- or long-term character. The app tracks the
  carryforward year by year.
- **Harvesting mostly delays tax, it rarely removes it.** The replacement shares are cheaper, so more
  tax is due if you sell everything later. Delay is still worth a lot, because the money keeps
  compounding, and shares left to heirs or given to charity may never be taxed. The app reports both
  numbers so the saving is never oversold.

## Why a tax app needs to be quantum-safe

Tax records live a very long time. A share bought today may be sold in 30 years, and its purchase
price has to be provable until a few years after that sale is filed. That is longer than today's
encryption is expected to last.

- **"Record now, decrypt later."** Someone can copy encrypted traffic today and simply wait for a
  quantum computer to unlock it. Account numbers, holdings and trades sent today could be readable years
  from now.
- **Forged history.** A large quantum computer could forge today's RSA and elliptic-curve
  signatures. Then a "signed" trade record from 2026 proves nothing in 2040.
- **The deadline is set.** NIST published the post-quantum standards in 2024 (ML-KEM for key
  exchange, ML-DSA for signatures). Its transition plan marks RSA and elliptic-curve cryptography as
  deprecated after 2030 and disallowed after 2035.

So this app uses those standards everywhere it matters. HTTPS uses a *hybrid* key exchange
(X25519 + ML-KEM-768): an attacker would have to break both the classical and the post-quantum part,
so it is never weaker than what browsers use today. Recent Chrome, Edge and Firefox already speak it,
and older browsers still connect (with a warning in the dashboard). Signatures are hybrid in the same
way: every record, proposal and queue message carries an ML-DSA signature *and* an Ed25519 one, and
both must hold.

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
| Ready for quantum computers | No | Rarely said | **Quantum-safe by default:** ML-KEM HTTPS and every link inside the stack, hybrid ML-DSA + Ed25519 signed records, proposals and messages, post-quantum encrypted backups and signed image SBOMs. [The limits are listed](#where-it-is-not-quantum-safe-yet) |
| Can you read the code? | Yes | No | **Yes** |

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
| **Signed records** | Trades, approvals, yearly tax statements and nightly audit checkpoints carry a hybrid signature: ML-DSA (post-quantum) and Ed25519 (classical), and a record counts only if both hold. Anyone can download the public key and check a record offline; a record that no longer matches the database blocks the report and raises an alert |
| **Quantum-safe HTTPS** | The browser connects over TLS with the hybrid ML-KEM + X25519 key exchange, so traffic recorded today can't be decrypted by a quantum computer later. Older browsers still connect, and the dashboard warns them that their session is not quantum-safe; strict mode turns them away. The API, quant engine, database and Redis aren't reachable from outside |
| **Post-quantum links inside** | nginx, the API, the quant engine, the worker, Postgres and Redis talk only over TLS 1.3 with ML-KEM and certificates signed with ML-DSA by the stack's own authority. A service without a certificate can't call the engine or reach Redis. Prometheus scrapes over the same post-quantum key exchange |
| **Signed proposals and messages** | The quant engine signs every proposal it solves, and every service signs every message it puts on the queue, with the same hybrid ML-DSA + Ed25519 signature. A proposal changed in the database can't be approved, and a fake or replayed message is set aside unhandled with an alert |
| **Quantum-safe backups** | Database backups are encrypted with age to a post-quantum (ML-KEM-768 + X25519) key whose private half stays offline. A restore drill in CI proves each backup can be read back in full |
| **Signed images and SBOMs** | Every build lists everything inside each image (an SBOM) and signs the list with ML-DSA + Ed25519. Pushing to GHCR with cosign signatures is ready to switch on ([docs/supply-chain.md](docs/supply-chain.md)) |
| **Charts page** | Return, volatility, Sharpe, worst fall, beta, value at risk, expected shortfall and fat tails, worked out from daily prices, with 14 charts: growth, drawdown, candles, monthly heatmap, correlations, a Monte Carlo fan and more |
| **3D charts** | 3,000 random mixes of the largest holdings in volatility, return and concentration; holdings in risk space; a rolling volatility surface. Drag to turn them |
| **Unusual activity** | Flags a stock that moved far more than usual, a month of bigger swings, drift from the index and holdings that are too large. Plain statistics, no AI, so the same data always gives the same flags |
| **Why these trades** | Every proposal gets a short explanation in plain words. An adviser drafts and edits it; a second person signs it off before the client sees it |
| **Year-end letter** | A draft letter to the household about the year's gains, losses, carryforward, wash sales and estimated tax |
| **Ask the dashboard** | Ask a question in plain words. Claude can read only that one portfolio, can't change anything, and every number in its answer is checked against the data |
| **Client book** | Every household and its accounts on one page, with a switcher to jump to any account |
| **Profile menu** | The signed-in user's name and role at the top right of every page, with sign-out one click away |
| **User administration** | An admin assigns roles, switches sign-ins on or off and sees what each role may do |

## New: see the risk, read it in plain words

Five everyday problems the latest dashboard solves:

| The problem | What the app does |
| --- | --- |
| **A client gets a list of 25 trades and a "tracking error" figure, and phones the adviser to ask what it means.** | Each proposal comes with a few plain sentences: what is sold and bought, what it does to this year's tax, what it costs. A person reads and approves the text before the client sees it. |
| **AI writes confident numbers that are wrong.** Language models can invent figures that look right. In finance one wrong number is a complaint. | Every number Claude writes is looked up in the data it was given (allowing for 0.0123 written as 1.2%, or 12,345.67 as $12,346). One number that isn't there and the answer is held back; the app shows its own wording and says why. Every prompt and answer is logged. |
| **Text inside data can hijack an AI** ("prompt injection"): an account named "ignore your rules and..." | Data goes to Claude in a fenced block that it is told to treat as data only. Its tools are read-only and locked to the one portfolio in the address, so even a fooled model can't see another client or move money. |
| **In a 50-stock account, one stock jumping 30% in a day is easy to miss.** | Plain statistics flag it the next time anyone opens the account. On the real prices used here, Oracle rose about 36% on 10 September 2025, a move far outside its usual range. |
| **Averages hide the bad days.** Daily returns have "fat tails": in this portfolio's history big days happen far more often than a bell curve predicts (excess kurtosis about 10). | The Charts page shows the tails directly: value at risk, expected shortfall (the average of the worst days), a histogram against the bell curve and 2,000 simulated futures. |

**Pretty, and still readable.** Glass designs often fail contrast once a bright background shows
through. Five designs were measured against the brightest spot behind them; frosted and very clear
glass failed, so the app uses a smoked glass frame with charts on a dark inner panel (muted text at
5.95:1, above the 4.5:1 rule). People who switch on "reduce transparency" or "reduce motion" get solid
surfaces and no animation. Rising candles are hollow and falling ones solid, so the chart still reads
for the 1 in 12 men who are colour-blind. Details: [docs/ui-design.md](docs/ui-design.md).

Claude stays off until an API key is set ([docs/ai.md](docs/ai.md)); without one, every feature
still works with the app's own wording.

## How safe is it to use?

Safety here means one question: what happens when something goes wrong? Each line below is a real
attack or mistake, and what the app does about it. Each one is covered by tests.

| If someone... | What happens |
| --- | --- |
| Tries to push a trade through on their own | Refused. Whoever proposed a trade can't approve it, and the database refuses it again if the code is ever bypassed |
| Edits a price, lot or approver directly in the database | The signature no longer matches. The tax report and downloads stop, and an alert fires |
| Deletes or rewrites an audit entry | Audit rows can't be changed, and each one is chained to the one before by a hash, so a gap or edit shows up in a one-click check |
| Tampers with a proposal between the engine and the approver | The engine's signature fails, and the proposal can't be approved |
| Injects a fake job into the queue, or replays an old one | Every message is signed and has a one-time id. Fakes and copies are set aside unhandled, with an alert |
| Records the network traffic | Every link, outside and inside, is TLS 1.3 with a post-quantum key exchange, nginx to the API and the metrics scrapes included. Inside the stack, a service without a certificate from the stack's own authority can't even connect |
| Steals a database backup | It is encrypted to a post-quantum key whose private half never sits on the server. Account numbers are also encrypted field by field (AES-256-GCM) |
| Steals a refresh token | Using a token twice revokes the whole login. Logout kills the access token at once |
| Double-clicks "approve" or retries on a bad network | Every request carries an idempotency key, so nothing runs twice |
| Swaps in a tampered container image | Every build lists what is inside each image (an SBOM) and signs the list with ML-DSA + Ed25519, so a change shows |
| Finds a flaw in ML-DSA one day | Records, proposals, messages and the release manifest also carry an Ed25519 signature, and each must pass too. A forger has to break both |
| Guesses another client's portfolio id | You only see portfolios you belong to. Anything else returns "not found", so ids can't be probed |

How it is tested: unit tests, property-based tests that check each rule against many generated inputs,
mutation tests that check the tests would catch a wrong line, integration tests against real Postgres
and Redis, contract tests between the Java and Python services, load tests, end-to-end and
accessibility tests in a browser, and a container scan that fails the build on known critical
vulnerabilities. A backup is restored and compared table by table on every run.

What it is not, honestly:

- **Not a broker.** It doesn't move money or send orders to the market. "Booking" a trade records it.
- **Not a tax adviser.** Rates are flat US federal rates, with no state tax and no special cases.
  Use it to understand and plan, then check with an accountant.
- **Not independently audited.** It has not had an outside security review or penetration test.
- **Demo settings are for demos.** The demo users share one password. Before any real use, set your
  own secrets and keys as described in the [developer guide](docs/developer-guide.md#security-and-banking-controls).

### Where it is not quantum-safe yet

Nothing here is invented crypto: ML-KEM (FIPS 203) and ML-DSA (FIPS 204) are NIST's standards from
2024, run by Bouncy Castle and OpenSSL 3.5, and CI proves on every run that each link negotiates the
post-quantum key exchange and refuses the classical one. But "quantum-safe" has edges, and these are
ours:

1. **Old browsers.** A browser without ML-KEM falls back to classical X25519, and that one session is
   not quantum-safe. The dashboard shows a warning when that happens, and setting
   `PUBLIC_TLS_GROUPS=X25519MLKEM768` (strict mode) refuses such browsers outright. Recent Chrome,
   Edge, Firefox and Safari are fine.
2. **Image signatures on GHCR.** These are optional and off by default. cosign signs them with ECDSA,
   which is classical: it has no post-quantum option yet. The hybrid signed manifest next to them
   names every image by its digest, and that is the check that stays good against a quantum computer.
3. **Prometheus checks identities classically.** Its scrapes use the post-quantum key exchange, so
   nothing it reads can be recorded and decrypted later. But Go's TLS can't check ML-DSA certificates
   yet, so the API and the quant engine show it an ECDSA certificate from a separate metrics
   authority that signs nothing else.
4. **Tracing is plain inside the network.** The optional Jaeger link carries request timings and
   paths, not client data, and stays inside the compose network.
5. **No outside audit.** No one outside has reviewed or attacked this code. And nobody can prove
   mathematically that ML-KEM or ML-DSA resist quantum computers: that rests on years of public
   research and NIST's review. The hybrid designs (X25519 + ML-KEM, ML-DSA + Ed25519) exist so that
   a surprise in the new maths still leaves today's protection in place.

## How it works

```
 Browser (React dashboard)
        │  HTTPS, quantum-safe key exchange (X25519MLKEM768)
        ▼
 nginx (the only way in)
        │  TLS 1.3, X25519MLKEM768, the API's ML-DSA certificate checked
        ▼
 Spring Boot API (Java) ─── mutual TLS, ML-KEM + ML-DSA ──▶ Quant engine (Python)
   owns lots, trades, approvals,                        risk model, harvest scan,
   tax rules and the audit trail;                       optimizer, backtest;
   signs records (ML-DSA + Ed25519)                     signs every proposal it
   and checks the engine's signature                    solves (ML-DSA + Ed25519)
        │                                                      │
        ▼                                                      ▼
 PostgreSQL 18 (all records,                    Redis (cache and a job queue;
   signed records)                                every message signed)
        │
        ▼
 Backup job: pg_dump encrypted with age to an offline ML-KEM key

 Every link inside: TLS 1.3, X25519MLKEM768, ML-DSA certificates from the stack's own authority.
 Every signature is hybrid: ML-DSA-65 and Ed25519, both checked.
 Every image built in CI ships with an SBOM, and the list of them is signed the same way.
```

1. **Prices and holdings** are stored in PostgreSQL: 50 large US stocks, the benchmark index, and
   each portfolio's tax lots.
2. **The quant engine** works out how risky the portfolio is against the index (tracking error),
   which losses can be harvested, and what to trade. The optimizer weighs *tracking error* against
   *tax cost*, lot by lot.
3. **An advisor asks for a proposal.** The request goes on a queue as a signed message, a worker
   solves it in the background and signs the result, and the advisor sees the suggested sells (by
   lot) and buys.
4. **A different person approves it.** The API first checks the engine's signature, so a proposal
   changed in the database can't be approved. Only then does it book the trades, update the lots
   and record everything in the audit trail.
5. **Each trade and the approval are signed** in the same step. Before a tax report or a download,
   the signatures are checked and the signed facts are compared with the database.
6. **Backups** are encrypted to a post-quantum key that never sits on the server, and CI restores
   one on every run to prove it works.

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
- Trades, approvals and tax statements can be proved years later, to a client, an accountant or an
  auditor, without asking them to trust the firm's server, and they stay safe once quantum
  computers can break today's signatures.

## Screenshots

**Clients.** What needs attention across the book, worst first, next to every household's value split into cost and unrealised gain.
![Clients](docs/screenshots/02-clients.png)

**Overview.** Value, gain, return against the index and tracking error; this year's tax savings and the capital gains budget; performance and sector charts; holdings tinted green or red by gain; unusual activity and a box to ask questions.
![Overview](docs/screenshots/03-overview.png)

**Unusual activity and Ask the dashboard.** Flags found by plain statistics, and questions answered from this account's data only. Each answer says who wrote it.
![Unusual activity and questions](docs/screenshots/19-assistant.png)

**Charts.** Risk tiles from daily prices and a growth chart against the index, followed by 16 more, three of them in 3D.
![Charts](docs/screenshots/15-charts.png)

**Candles.** Weekly candles with Bollinger bands. Rising candles are hollow, falling ones solid, so colour is never the only signal.
![Candles](docs/screenshots/16-chart-candles.png)

**Monte Carlo.** 2,000 simulated years ahead from the account's own daily returns: the middle path and the ranges around it.
![Monte Carlo](docs/screenshots/18-chart-monte-carlo.png)

**3D.** 3,000 random mixes of the 12 largest holdings by volatility, return and concentration; the upper-left edge is the efficient frontier.
![3D frontier](docs/screenshots/17-chart-3d.png)

**Household.** A family's accounts together: combined value, the split by account, each account's tracking error and budget, one netted tax year and wash sales between accounts.
![Household](docs/screenshots/13-household.png)

**Client switcher.** Search and jump to any account of any client.
![Client switcher](docs/screenshots/04-switcher.png)

**Tax-loss harvesting.** Losses that can be harvested, the tax each saves, wash-sale flags, and correlated replacement stocks.
![Harvest](docs/screenshots/05-harvest.png)

**Optimizer.** The curve shows how much tax each point of tracking error costs. Pick the balance with the slider, add trading constraints, and run.
![Optimize](docs/screenshots/06-optimize.png)

**Proposal.** The suggested sells (by lot) and buys with a pre-trade checklist, waiting for a second person to approve. Here tracking error falls from 11.34% to 3.13%, the checklist flags that the gains would pass the account's yearly budget, and a plain-words explanation waits for sign-off.
![Proposal](docs/screenshots/07-proposal.png)

**Transition planner.** Moves a concentrated portfolio into the index over several years within a yearly gains budget, showing the gains realised and tracking error left each year.
![Transition](docs/screenshots/08-transition.png)

**Backtest.** Naive vs tax-aware over two years of prices: tax alpha before and after liquidation, and tax by year.
![Backtest](docs/screenshots/09-backtest.png)

**Taxes.** A draft year-end letter, year-by-year netting of short-term and long-term gains, wash-sale matches across the household's accounts, and a plan for giving shares to charity instead of cash.
![Taxes](docs/screenshots/10-taxes.png)

**Activity.** Buys in green, sells in red, with the reason for each trade.
![Activity](docs/screenshots/11-activity.png)

**Users and roles.** The permission matrix, role toggles per user, sign-in on/off, and a check that the audit chain is intact.
![Users and roles](docs/screenshots/12-admin.png)

**Profile menu.** The signed-in user and their role sit at the top right, with sign-out in the menu.
![Profile menu](docs/screenshots/14-profile-menu.png)

**Sign in.** Five demo users, one per role.
![Sign in](docs/screenshots/01-sign-in.png)

## Built with

Java 21 and Spring Boot 3 · Python, FastAPI and cvxpy · React, TypeScript and Tailwind · PostgreSQL ·
Redis · Docker · GitHub Actions and Azure Pipelines

## Learn more

- [Getting started](docs/getting-started.md): run it locally with Docker, demo users and the main flow
- [Developer guide](docs/developer-guide.md): architecture, code layout, API, tax rules, security,
  scaling, testing and code quality
- [Quant methodology](docs/quant-methodology.md): the maths behind the optimizer, risk model and backtest
- [Walkthrough](docs/walkthrough.md): a guided tour of the app
- [Plain-words help](docs/ai.md): unusual-activity flags, trade explanations an approver signs off, tax
  letters and questions, with every number Claude writes checked against the data.
- [Quantum-safe records and HTTPS](docs/signed-records.md): what is signed, how a check works,
  how someone may try to get around it, keys, the links inside the stack and the TLS check
- [Backups](docs/operations.md#backups): post-quantum encrypted backups, the key and the restore drill
- [Supply chain](docs/supply-chain.md): SBOMs, the hybrid signed release manifest and signed images
- [Design decisions](docs/adr/README.md): why each technical choice was made

## License

Released under the [MIT License](LICENSE). You can use, copy, change and share it, including in
commercial work, as long as the copyright notice stays with it. It comes with no warranty.
