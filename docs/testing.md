# Testing strategy

Each layer of tests answers a different question. Lower layers are fast and run on every save;
higher ones are slower and catch what the lower ones can't see.

| Layer | Question it answers | Tools | Where |
| --- | --- | --- | --- |
| Unit, by example | Does this case give the answer I worked out by hand? | JUnit 5, pytest, Vitest | `api/src/test`, `quant/tests`, `web/src/test` |
| Property-based | Does a rule hold for *every* input, not just the ones I thought of? | jqwik, Hypothesis | `*PropertiesTest.java`, `quant/tests/test_properties.py` |
| Mutation | Would the tests notice if the code were wrong? | PIT | `mvn -Pmutation …` (below) |
| Integration | Does it work against a real Postgres and Redis? | Testcontainers, a Postgres service in CI | `IntegrationTestBase`, `test_db_concurrency.py` |
| Contract | Do the Spring API and the Python engine agree on every field? | committed OpenAPI snapshot | `contracts/`, `QuantContractTest`, `test_contract.py` |
| End to end | Does the whole stack work in a browser, and can everyone use it? | Playwright, axe-core | `web/e2e` |
| Load | How does it behave under traffic? | k6 | `loadtest/` |

## Property-based tests

An example test checks one input. A property test states a rule and lets the library generate
a thousand inputs, including the awkward ones (zero, one lot, huge numbers, ties). When a rule
breaks, the library shrinks the input to the smallest case that still fails, so the report reads
like a hand-written test.

**Lot selection (jqwik):** for any set of lots and any sale size, FIFO and HIFO both
allocate exactly the shares sold. No lot is overdrawn or used twice, and only the last lot
touched is partly used. HIFO never realises a bigger gain than FIFO, which is the whole point of HIFO.

**Capital-loss netting (jqwik):**
- No dollar is created or lost: taxable gain − ordinary offset + carryforward = everything that went in.
- The ordinary-income offset stays within 0 to $3,000.
- Carryforwards are never gains.
- A year is either taxed or carried, never both.
- A pure long-term loss never becomes a short-term carryforward, and the reverse.

**Rounding (jqwik):** cash always has two places and moves less than half a cent. Rounding twice
is the same as rounding once, and rounding is symmetric around zero. Across 10,000 half-cent ties,
banker's rounding (what `Money` uses) drifts by $0.00, where half-up drifts by $50.

**Optimizer (Hypothesis):** for random lots, cash, restricted lists and recent purchases, every
proposal keeps the hard rules:
- It never sells more than a lot holds, and never overspends cash.
- It never buys a restricted stock or its wash-sale twin.
- It never buys back what it sells at a loss, and never sells at a loss what was bought in the last 30 days.
- It buys whole shares when asked to.
- Its reported totals match its trades.

**Trading calendar (Hypothesis):** for every date from 2000 to 2040:
- Holidays fall on weekdays in their own year.
- The previous trading day really is the closest one before.
- Each year has 249 to 253 trading days.
- Splitting a date range never loses or duplicates a day.

## Mutation testing

Line coverage says a line *ran*. It doesn't say a test would fail if the line were wrong. PIT
changes the compiled code one small way at a time: it flips `<` to `<=`, drops a `negate()`, or
returns zero. Then it checks whether some test fails. A mutant that survives is a line the tests
execute but don't really check.

```bash
cd api && mvn -Pmutation test-compile pitest:mutationCoverage   # report: target/pit-reports/index.html
```

It runs on the tax and lot code, where a silent mistake costs a client money: 36 mutants, 28
killed, 94% line coverage. All 8 survivors are in `CapitalLossNetting`. Each one turns a
`signum() < 0` into `<= 0`. When the value is exactly zero, both branches give the same result, so
no test *could* tell them apart. These are "equivalent mutants", and they're expected. The first
run also found `LotSelectors` had no direct test, so one was added.

It isn't in CI because it takes a minute and the score needs a person to read it. Run it when you
change the tax code.

## Contract tests

The API and the engine are separate codebases in different languages. They talk JSON over HTTP,
in snake_case on the wire and camelCase in Java. If someone renames a field on one side, nothing
fails at compile time. Jackson quietly reads the missing field as 0 or null, and Pydantic quietly
drops a field it doesn't know. The proposal looks fine and is wrong.

1. `contracts/quant-openapi.json` is the engine's OpenAPI schema, committed to git.
2. **Provider side (Python):** `test_contract.py` fails if the live schema differs from the
   committed one. Changing a model means running `python -m app.openapi_snapshot` and committing
   the diff. The diff then shows up in review.
3. **Consumer side (Java):** `QuantContractTest` reads the same file with no network calls and
   checks four things:
   - Every field a response record reads is one the engine sends.
   - Every field a request record sends is one the engine reads.
   - Every required field is sent.
   - Every path `QuantClient` calls exists.

   A new DTO that isn't listed fails the test, so coverage can't quietly lapse.

This is the same idea as consumer-driven contract testing (Pact), without a broker: one repo, one file.

## End-to-end and accessibility tests

`web/e2e` drives a real Chromium against the whole stack: nginx, Spring, the quant engine and
worker, Postgres and Redis, with the seed data loaded. Nothing is mocked.

- **Maker-checker:** an advisor runs the optimizer, the worker solves it from the Redis stream,
  and the advisor is *not* offered the approve button. An approver signs in and approves it.
- **Every main page** loads real data, with no uncaught browser errors and no error boundary showing.
- **Pre-trade checks:** the maker sees the checklist blocked by the four-eyes rule; the approver
  sees it ready.
- **Clients and households:** the needs-attention list loads, a household page shows its accounts
  and netted tax year, and an account shows its capital gains budget meter.
- **Admin:** an admin switches clients and manages roles; other roles aren't offered the admin page.
- **Sign-in** rejects a wrong password; a **viewer** can't make a proposal.
- **Accessibility:** axe checks each page against WCAG 2.1 A and AA. Serious and critical problems
  fail the test, and minor ones are printed. The first run found green gain figures with too
  little contrast (3.8:1, where 4.5:1 is required) and a definition list with invalid markup.
  Both are fixed.

In CI, the `e2e` job builds the images, starts the stack, seeds it and runs Playwright. A failure
uploads the HTML report with a trace of each failing test. Locally:

```bash
docker compose up -d --build --wait api quant quant-worker web && docker compose run --rm seed
cd web && npx playwright install chromium && npm run e2e
```

## Supply chain

- **Dependabot** opens weekly PRs for Maven, pip, npm, the Dockerfiles' base images and the
  GitHub Actions. Minor and patch bumps are grouped into one PR per ecosystem, and every test
  above gates each one.
- **Trivy** scans the three built images in CI and fails on any CRITICAL vulnerability that has a
  fix available. Unfixed ones can't be acted on yet, so they don't block a release. Its first run
  found 8 in the API image. Tomcat and Netty are now pinned to the patched versions ahead of the
  Spring Boot BOM. The two Spring MVC findings are fixed only in Spring 7. They cover XSLT views
  and Server-Sent Events, and this API uses neither. They're listed in `.trivyignore` with that
  reason and an expiry date.

## A crash in one page

A React render error used to blank the whole app. `ErrorBoundary` now catches it per page: the
header and tabs stay, the page shows what went wrong with a "Try again" button, and moving to
another tab clears it.
