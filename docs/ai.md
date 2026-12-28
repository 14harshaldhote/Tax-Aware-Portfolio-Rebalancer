# Plain-words help: flags, explanations, letters and questions

Four features turn the dashboard's numbers into sentences a client can read. They are built so that
nothing a model writes can mislead anyone without a person seeing it first.

| Feature | Where | Uses AI? | Who sees it |
|---|---|---|---|
| Unusual activity | Overview | No, plain statistics | Everyone on the portfolio |
| Why these trades | Proposal page | Claude, or built-in wording | Advisers and approvers at once; the client only after approval |
| Year-end letter | Taxes | Claude, or built-in wording | Whoever drafts it; meant to be read before sending |
| Ask the dashboard | Overview | Claude with read-only tools, or built-in answers | Whoever asks |

## Turning Claude on

Without credentials every feature still works: the built-in wording answers, from the same data.
To use Claude:

```bash
ant auth login   # or set ANTHROPIC_API_KEY, ant CLI: https://platform.claude.com/docs/en/cli-sdks-libraries/cli/quickstart
```

`ant auth login` suits running the API from a shell on your own machine. Docker Compose passes
`ANTHROPIC_API_KEY` from your shell into the API container, so for Compose set the key:

```bash
export ANTHROPIC_API_KEY=sk-ant-...
docker compose up -d api
```

Settings (environment variables): `AI_ENABLED` (default `true`; `false` keeps Claude off even with a key),
`AI_MODEL` (default `claude-opus-5-6`), `AI_EFFORT` (default `medium`), `AI_MAX_TOKENS` (4000),
`AI_TIMEOUT` (90s). `GET /api/v1/assistant` says whether Claude is set up.

Claude Opus 5.6 needs 30-day data retention on the Anthropic account. Under zero data retention, set
`AI_MODEL=claude-opus-5-5`. Requests turn on Anthropic's server-side fallbacks: if a request is refused
for safety reasons, Anthropic retries it on a fallback model instead of returning nothing.

## How an answer is checked

1. The data goes to Claude as JSON inside `<data>` tags in the user turn. The instructions say that
   everything inside is data, not instructions, so a portfolio named "ignore your rules" is just a name.
2. Claude may only use numbers in the data. After it answers, **every number in its text is looked up**
   in the data (allowing for how people write numbers: 0.0123 as 1.2%, 12345.67 as $12,346, 2,450,000 as
   $2.45 million). Small counts (0 to 10) and years are not checked.
3. If any number is not found, Claude's answer is **held back**: the built-in wording is shown, with a
   line saying which numbers failed. Claude's text is kept in the log for review.
4. If Claude refuses, times out, or stops for any reason other than finishing, the built-in wording
   is shown.
5. Every call is logged in `ai_log`: the instructions and data exactly as sent, the answer shown,
   Claude's held-back answer if any, and why. `GET /api/v1/portfolios/{id}/ai-log` lists the last 50.

## Ask the dashboard: read-only tools

Claude gets five tools: `portfolio_summary`, `holdings`, `tax_summary`, `unusual_activity` and
`recent_proposals`. None takes a portfolio id: each is fixed to the portfolio in the request address,
which the normal access check has already allowed. None can change anything. The numbers each tool
returned are what the answer is checked against.

## Why these trades: sign-off

An adviser drafts the explanation (Claude or the built-in wording), may edit it, and someone with
approval rights who did not draft it approves it (four-eyes rule). Clients see only approved text.
Drafting, editing and approving are recorded in the audit chain.

## Unusual activity: the rules

| Flag | Rule |
|---|---|
| Bigger swings | Daily moves over the last 21 trading days are at least 1.5 times those of the year before (2 times: "look at this") |
| Big move | A holding's last daily move is at least 4 times its usual daily move over the past year |
| Drift | A holding is 3 or more points above or below its benchmark weight (6 points: "look at this") |
| Concentration | One holding is 10% or more of the portfolio |

## API

| Method and path | Permission |
|---|---|
| `GET /api/v1/portfolios/{id}/flags` | view |
| `POST /api/v1/portfolios/{id}/tax-letter` `{year}` | view (read-only) |
| `POST /api/v1/portfolios/{id}/ask` `{question}` | view (read-only) |
| `GET /api/v1/portfolios/{id}/ai-log` | view |
| `GET /api/v1/optimizations/{runId}/explanation` | view; clients get approved text only |
| `POST /api/v1/optimizations/{runId}/explanation` | adviser |
| `PUT /api/v1/optimizations/{runId}/explanation` `{text}` | adviser, while a draft |
| `POST /api/v1/optimizations/{runId}/explanation/approve` | approval rights, not the drafter |
