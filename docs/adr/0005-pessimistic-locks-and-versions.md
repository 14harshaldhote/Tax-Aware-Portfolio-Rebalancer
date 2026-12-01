# 0005. Pessimistic locks in a fixed order, plus versions for stale proposals

**Status:** accepted

## Context
Two approvals, a manual trade and a corporate action can touch the same holdings at once. Wash
sales cross accounts, so the unit of consistency is the household, not the portfolio. Proposals are
solved on a snapshot that may be minutes old by the time they are approved.

## Decision
- Every money-moving transaction locks all portfolios in the household with `SELECT ... FOR UPDATE`,
  always in id order, so two transactions can't deadlock.
- Each portfolio has a `version`, bumped by any change to its holdings, including a wash sale that
  changes a sibling account's basis.
- A proposal stores the version it was solved at. Approval refuses it if the version moved.
- Every connection sets `lock_timeout = 5s`, so a stuck lock fails fast instead of hanging.

## Consequences
- No lost updates and no half-applied proposals.
- Pessimistic rather than optimistic locking: conflicts are expected (an approval and a trade at
  month-end), and a retry loop around a multi-step ledger update is worse than a short wait.
- Throughput per household is serial. Different households don't contend.
