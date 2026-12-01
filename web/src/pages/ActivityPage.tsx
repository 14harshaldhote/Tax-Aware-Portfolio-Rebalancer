import { useParams } from 'react-router-dom'
import { api } from '../api/client'
import { useAsync } from '../api/useAsync'
import { Badge, ErrorBox, Loading, PageHeader } from '../components/ui'
import { money2, shares } from '../format'

const reasonTone = { HARVEST: 'green', REBALANCE: 'indigo', TRANSITION: 'amber' } as const

export default function ActivityPage() {
  const pid = Number(useParams().pid)
  const trades = useAsync(() => api.trades(pid), [pid])
  const audit = useAsync(() => api.audit(pid), [pid])
  if (trades.error) return <ErrorBox message={trades.error} onRetry={trades.reload} />
  if (!trades.data) return <Loading />
  return (
    <>
      <PageHeader title="Trade history" subtitle="Every trade with the reason it happened, newest first." />
      <div className="card overflow-x-auto p-0">
        <table className="min-w-full divide-y divide-slate-100">
          <thead className="bg-slate-50">
            <tr>
              <th className="th">Date</th><th className="th">Side</th><th className="th">Ticker</th>
              <th className="th text-right">Shares</th><th className="th text-right">Price</th><th className="th">Reason</th>
            </tr>
          </thead>
          <tbody className="divide-y divide-slate-100">
            {trades.data.slice(0, 300).map((t) => (
              <tr key={t.id}>
                <td className="td">{t.tradeDate}</td>
                <td className="td"><Badge tone={t.side === 'BUY' ? 'indigo' : 'slate'}>{t.side}</Badge></td>
                <td className="td font-medium">{t.ticker}</td>
                <td className="td text-right">{shares(t.quantity)}</td>
                <td className="td text-right">{money2(t.price)}</td>
                <td className="td"><Badge tone={reasonTone[t.reason as keyof typeof reasonTone] ?? 'slate'}>{t.reason}</Badge></td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      <h2 className="mb-2 mt-8 font-semibold">Audit trail</h2>
      <p className="mb-3 text-sm text-slate-500">
        Who did what, newest first. Rows can only be added, and each one carries a hash of the one before, so an edit
        to history shows up when the chain is checked.
      </p>
      {audit.error && <ErrorBox message={audit.error} onRetry={audit.reload} />}
      {audit.data && (
        <div className="card overflow-x-auto p-0">
          <table className="min-w-full divide-y divide-slate-100">
            <thead className="bg-slate-50">
              <tr><th className="th">When</th><th className="th">Who</th><th className="th">Action</th><th className="th">Details</th></tr>
            </thead>
            <tbody className="divide-y divide-slate-100">
              {audit.data.length === 0 && (
                <tr><td className="td text-slate-500" colSpan={4}>Nothing recorded yet.</td></tr>
              )}
              {audit.data.map((e) => (
                <tr key={e.id}>
                  <td className="td whitespace-nowrap">{new Date(e.occurredAt).toLocaleString()}</td>
                  <td className="td">{e.actorEmail ?? 'system'}</td>
                  <td className="td"><Badge tone="slate">{e.action}</Badge></td>
                  <td className="td font-mono text-xs text-slate-500">{e.details}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </>
  )
}
