import { useState } from 'react'
import { useNavigate, useParams } from 'react-router-dom'
import { api } from '../api/client'
import { useAsync } from '../api/useAsync'
import { Badge, ErrorBox, Loading, PageHeader, StatCard } from '../components/ui'
import { money, pct, signedMoney } from '../format'

export default function HarvestPage() {
  const pid = Number(useParams().pid)
  const navigate = useNavigate()
  const scan = useAsync(() => api.harvest(pid), [pid])
  const restrictions = useAsync(() => api.restrictions(pid), [pid])
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  async function propose() {
    setBusy(true)
    setError(null)
    try {
      const run = await api.propose(pid, 0.05)
      navigate(`/p/${pid}/runs/${run.id}`)
    } catch (e) {
      setError((e as Error).message)
      setBusy(false)
    }
  }

  if (scan.error) return <ErrorBox message={scan.error} onRetry={scan.reload} />
  if (!scan.data) return <Loading what="Scanning lots" />
  const d = scan.data
  const blocked = d.opportunities.filter((o) => o.washSaleBlocked).length

  return (
    <>
      <PageHeader
        title="Tax-loss harvesting"
        subtitle={`Lots down at least ${pct(d.thresholdPct, 0)} as of ${d.asOf}. Replacements are same-sector stocks ranked by 1-year correlation.`}
        actions={
          <button className="btn-primary" onClick={propose} disabled={busy}>
            {busy ? 'Optimising…' : 'Propose trades'}
          </button>
        }
      />
      {error && <ErrorBox message={error} />}
      <div className="grid grid-cols-1 gap-4 sm:grid-cols-3">
        <StatCard label="Tax that can be saved" value={money(d.totalTaxSaved)} valueClass="text-emerald-600" hint="excluding wash-sale blocked" />
        <StatCard label="Harvestable losses" value={signedMoney(d.totalHarvestableLoss)} valueClass="text-rose-600" />
        <StatCard label="Opportunities" value={d.opportunities.length} hint={`${blocked} blocked by the wash-sale rule`} />
      </div>

      <div className="card mt-6 overflow-x-auto p-0">
        <table className="min-w-full divide-y divide-slate-100">
          <thead className="bg-slate-50">
            <tr>
              <th className="th">Security</th>
              <th className="th text-right">Lots</th>
              <th className="th text-right">Loss</th>
              <th className="th text-right">Tax saved</th>
              <th className="th">Wash sale</th>
              <th className="th">Replace with (correlation)</th>
            </tr>
          </thead>
          <tbody className="divide-y divide-slate-100">
            {d.opportunities.map((o) => (
              <tr key={o.securityId} className={o.washSaleBlocked ? 'bg-amber-50/50' : ''}>
                <td className="td">
                  <div className="font-medium">{o.ticker}</div>
                  <div className="text-xs text-slate-500">{o.sector}</div>
                </td>
                <td className="td text-right">
                  {o.lots.length}
                  <div className="text-xs text-slate-500">{o.lots.map((l) => l.term).join(' ')}</div>
                </td>
                <td className="td text-right text-rose-600">{signedMoney(o.totalLoss)}</td>
                <td className="td text-right font-medium text-emerald-600">{money(o.taxSaved)}</td>
                <td className="td">
                  {o.washSaleBlocked ? (
                    <span title={o.washSaleReason ?? ''}><Badge tone="amber">Blocked</Badge></span>
                  ) : (
                    <Badge tone="green">Clear</Badge>
                  )}
                </td>
                <td className="td">
                  <div className="flex flex-wrap gap-1">
                    {o.replacements.map((r) => (
                      <Badge key={r.securityId} tone="indigo">
                        {r.ticker} {r.correlation.toFixed(2)}
                      </Badge>
                    ))}
                  </div>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      {restrictions.data && restrictions.data.length > 0 && (
        <div className="card mt-6">
          <h2 className="font-semibold">Restricted (cannot buy yet)</h2>
          <p className="mt-1 text-sm text-slate-500">Sold at a loss recently. Buying back within 30 days would void the loss.</p>
          <div className="mt-3 flex flex-wrap gap-2">
            {restrictions.data.map((r) => (
              <Badge key={r.securityId} tone="red">{r.ticker} until {r.until}</Badge>
            ))}
          </div>
        </div>
      )}
    </>
  )
}
