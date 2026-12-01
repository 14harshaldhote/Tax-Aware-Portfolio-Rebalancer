import { useEffect, useState } from 'react'
import { Link, useParams } from 'react-router-dom'
import { canApprove, getSession } from '../api/auth'
import { api } from '../api/client'
import { useAsync } from '../api/useAsync'
import type { ApprovalResult } from '../api/types'
import Icon from '../components/Icon'
import { Badge, ErrorBox, Loading, PageHeader, StatCard } from '../components/ui'
import { money, money2, pct, shares, signedMoney, tone, rowTone } from '../format'

export default function ProposalPage() {
  const { pid, runId } = useParams()
  const run = useAsync(() => api.run(Number(runId)), [runId])
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [approved, setApproved] = useState<ApprovalResult | null>(null)
  const solving = run.data?.status === 'PENDING' || run.data?.status === 'RUNNING'

  // Proposals are solved by a background worker: poll until the run leaves PENDING/RUNNING.
  useEffect(() => {
    if (!solving) return
    const t = setTimeout(run.reload, 1000)
    return () => clearTimeout(t)
  }, [solving, run.data, run.reload])

  async function decide(action: 'approve' | 'reject') {
    setBusy(true)
    setError(null)
    try {
      if (action === 'approve') setApproved(await api.approve(Number(runId)))
      else await api.reject(Number(runId))
      run.reload()
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }

  if (run.error) return <ErrorBox message={run.error} onRetry={run.reload} />
  if (!run.data) return <Loading />
  const r = run.data
  const p = r.proposal
  // Four-eyes: only an approver who did not make the proposal may decide it. The API enforces this too.
  const myProposal = r.createdBy != null && r.createdBy === getSession()?.userId
  const mayDecide = canApprove() && !myProposal

  return (
    <>
      <PageHeader
        title={`Proposal #${r.id}`}
        subtitle={<>λ = {r.lambdaTax} · <Badge tone={r.status === 'APPROVED' ? 'green' : r.status === 'COMPLETED' || solving ? 'indigo' : 'red'}>{r.status}</Badge></>}
        actions={
          r.status === 'COMPLETED' && !mayDecide ? (
            <p className="max-w-xs text-right text-sm text-slate-500">
              {myProposal
                ? 'You made this proposal, so a different approver has to sign it off (four-eyes rule).'
                : 'Waiting for an approver to sign this off.'}
            </p>
          ) : r.status === 'COMPLETED' && (
            <div className="flex gap-2">
              <button className="btn-danger" onClick={() => decide('reject')} disabled={busy}>Reject</button>
              <button className="btn-primary" onClick={() => decide('approve')} disabled={busy}>
                {busy ? 'Working…' : 'Approve and trade'}
              </button>
            </div>
          )
        }
      />
      {error && <div className="mb-4"><ErrorBox message={error} /></div>}
      {approved && (
        <div className="mb-4 rounded-lg border border-emerald-200 bg-emerald-50 p-4 text-sm text-emerald-800">
          Executed {approved.sells} sells and {approved.buys} buys. Cash is now {money2(approved.cashAfter)}.{' '}
          <Link className="underline" to={`/p/${pid}/overview`}>View portfolio</Link>
        </div>
      )}
      {solving && (
        <div className="card mb-4 flex items-center gap-3 p-5 text-sm text-slate-600">
          <span className="h-3 w-3 animate-pulse rounded-full bg-indigo-500" />
          The optimizer is working on this proposal. It usually takes a second or two.
        </div>
      )}
      {r.error && <ErrorBox message={r.error} />}
      {p && (
        <>
          <div className="grid grid-cols-2 gap-4 lg:grid-cols-4">
            <StatCard label="Tracking error" value={`${pct(p.trackingErrorBefore)} → ${pct(p.trackingErrorAfter)}`} />
            <StatCard
              label="Estimated tax"
              value={signedMoney(p.estTaxCost)}
              valueClass={tone(p.estTaxCost, true)}
              hint={p.estTaxCost < 0 ? 'these trades lower this year’s tax' : 'tax owed on realised gains'}
            />
            <StatCard label="Losses harvested" value={signedMoney(p.harvestedLosses)} hint={`ST ${signedMoney(p.realizedShortTerm)} · LT ${signedMoney(p.realizedLongTerm)}`} />
            <StatCard
              label="Turnover"
              value={pct(p.turnover, 1)}
              hint={`cash after ${money(p.cashAfter)}${p.estTradingCost ? ` · est. trading cost ${money(p.estTradingCost)}` : ''}`}
            />
          </div>
          {r.status === 'COMPLETED' && <PreTradeChecklist runId={r.id} />}
          <div className="mt-6 grid gap-6 lg:grid-cols-2">
            <div className="card overflow-x-auto p-0">
              <h2 className="px-5 py-4 card-title">Sells ({p.sells.length}) by lot</h2>
              <table className="min-w-full divide-y divide-white/[0.04]">
                <thead className="table-head">
                  <tr>
                    <th className="th">Ticker</th><th className="th">Lot</th><th className="th text-right">Shares</th>
                    <th className="th text-right">Basis</th><th className="th text-right">Gain</th><th className="th">Term</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-white/[0.04]">
                  {p.sells.map((s) => (
                    <tr key={s.lotId} className={rowTone(s.realizedGain)}>
                      <td className="td font-medium">{s.ticker}</td>
                      <td className="td text-slate-500">#{s.lotId}</td>
                      <td className="td text-right">{shares(s.shares)}</td>
                      <td className="td text-right">{money2(s.costBasis)}</td>
                      <td className={`td text-right ${tone(s.realizedGain)}`}>{signedMoney(s.realizedGain)}</td>
                      <td className="td"><Badge tone={s.term === 'LT' ? 'indigo' : 'amber'}>{s.term}</Badge></td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            <div className="card overflow-x-auto p-0">
              <h2 className="px-5 py-4 card-title">Buys ({p.buys.length})</h2>
              <table className="min-w-full divide-y divide-white/[0.04]">
                <thead className="table-head">
                  <tr><th className="th">Ticker</th><th className="th text-right">Shares</th><th className="th text-right">Price</th><th className="th text-right">Amount</th></tr>
                </thead>
                <tbody className="divide-y divide-white/[0.04]">
                  {p.buys.map((b) => (
                    <tr key={b.securityId}>
                      <td className="td font-medium">{b.ticker}</td>
                      <td className="td text-right">{shares(b.shares)}</td>
                      <td className="td text-right">{money2(b.price)}</td>
                      <td className="td text-right">{money(b.amount)}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </div>
        </>
      )}
    </>
  )
}

/** What an approver checks before signing off, each line passed or failed with the number behind it. */
function PreTradeChecklist({ runId }: { runId: number }) {
  const checks = useAsync(() => api.preTradeChecks(runId), [runId])
  if (checks.error) return <div className="mt-6"><ErrorBox message={checks.error} /></div>
  if (!checks.data) return <div className="card mt-6"><Loading what="Running pre-trade checks" /></div>
  const c = checks.data
  const failed = c.checks.filter((x) => !x.passed)
  return (
    <section className={`card mt-6 ${c.ready ? '' : 'border-rose-400/30'}`}>
      <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
        <h2 className="card-title">Pre-trade checks</h2>
        {c.ready
          ? <Badge tone="green">{failed.length ? `Ready · ${failed.length} to note` : 'Ready to approve'}</Badge>
          : <Badge tone="red">Blocked</Badge>}
      </div>
      <ul className="grid gap-x-8 gap-y-3 sm:grid-cols-2 lg:grid-cols-3">
        {c.checks.map((x) => {
          const cls = x.passed ? 'bg-emerald-400/10 text-emerald-600' : x.blocking ? 'bg-rose-400/10 text-rose-600' : 'bg-amber-400/10 text-amber-600'
          return (
            <li key={x.id} className="flex items-start gap-3">
              <span className={`mt-0.5 flex h-5 w-5 shrink-0 items-center justify-center rounded-full text-xs font-bold ${cls}`} aria-hidden>
                {x.passed ? <Icon name="check" className="h-3.5 w-3.5" /> : x.blocking ? '×' : '!'}
              </span>
              <div className="min-w-0">
                <div className="text-sm font-medium text-slate-900">
                  {x.label}<span className="sr-only">: {x.passed ? 'passed' : x.blocking ? 'failed, blocks approval' : 'warning'}</span>
                </div>
                <div className="text-xs text-slate-500">{x.detail}</div>
              </div>
            </li>
          )
        })}
      </ul>
    </section>
  )
}
