# 0007. Wash sales adjust basis by default; blocking is a policy

**Status:** accepted

## Context
The first version refused any trade that would cause a wash sale. That is safe but wrong. In real
life the trade happens (often in another account, or by a dividend reinvestment), and the IRS
defers the loss by adding it to the replacement's basis.

## Decision
Default `ADJUST`: match the loss sale to replacements share for share across the household. Add the
disallowed loss to the replacement basis, carry the holding period over, and record a
`wash_sale_event` (Form 8949 code W). A replacement in an IRA makes the loss permanent. `BLOCK`
stays as a per-portfolio policy for clients who want trades refused.

## Consequences
- The ledger matches what the tax return will show.
- Matching is household-wide, so locks and versions must be household-wide too (see 0005).
- The optimizer still avoids creating wash sales. This only handles the ones that happen anyway.
