import { useState } from 'react'
import { api } from '../api/client'
import { useAsync } from '../api/useAsync'
import { Badge, ErrorBox, Loading } from './ui'
import { money, pct, shares, signedMoney, tone } from '../format'

/** Should we rebalance today? Threshold rules: only trade when something is worth fixing. */
export function RebalanceCheckCard({ pid }: { pid: number }) {
  const check = useAsync(() => api.rebalanceCheck(pid), [pid])
  const c = check.data
  return (
    <div className="card">
      <div className="flex items-center justify-between">
        <h2 className="font-semibold">Rebalance check</h2>
        {c && <Badge tone={c.shouldRebalance ? 'amber' : 'green'}>{c.shouldRebalance ? 'worth a look' : 'nothing to do'}</Badge>}
      </div>
      {check.error && <ErrorBox message={check.error} onRetry={check.reload} />}
      {!c && !check.error && <Loading />}
      {c && (
        <>
          <ul className="mt-3 space-y-1 text-sm">
            {c.reasons.map((r) => <li key={r}>• {r}</li>)}
            {c.reasons.length === 0 && (
              <li className="text-slate-500">Tracking error, drift, idle cash and harvestable losses are all within limits.</li>
            )}
          </ul>
          <dl className="mt-4 grid grid-cols-2 gap-2 text-xs text-slate-500">
            <div><dt className="inline">Tracking error</dt> <dd className="inline font-medium text-slate-700">{pct(c.trackingError)}</dd></div>
            <div><dt className="inline">Largest drift</dt> <dd className="inline font-medium text-slate-700">{c.maxDriftTicker ?? '–'} {pct(c.maxDrift)}</dd></div>
            <div><dt className="inline">Harvestable</dt> <dd className="inline font-medium text-slate-700">{money(-c.harvestableLoss)}</dd></div>
            <div><dt className="inline">Cash</dt> <dd className="inline font-medium text-slate-700">{pct(c.cashWeight, 1)}</dd></div>
          </dl>
        </>
      )}
    </div>
  )
}

function monthsAgo(n: number): string {
  const d = new Date()
  d.setMonth(d.getMonth() - n)
  return d.toISOString().slice(0, 10)
}

/** Brinson-Fachler: where did this period's active return come from? */
export function AttributionCard({ pid }: { pid: number }) {
  const [months, setMonths] = useState(3)
  const att = useAsync(() => api.attribution(pid, monthsAgo(months)), [pid, months])
  const a = att.data
  return (
    <div className="card overflow-x-auto">
      <div className="flex items-center justify-between">
        <h2 className="font-semibold">Where the active return came from</h2>
        <select value={months} onChange={(e) => setMonths(Number(e.target.value))} aria-label="Attribution period"
          className="rounded-lg border border-slate-300 px-2 py-1 text-sm">
          {[1, 3, 6, 12].map((m) => <option key={m} value={m}>last {m} mo</option>)}
        </select>
      </div>
      {att.error && <ErrorBox message={att.error} onRetry={att.reload} />}
      {!a && !att.error && <Loading />}
      {a && (
        <>
          <p className="mt-1 text-sm text-slate-500">
            Portfolio {pct(a.portfolioReturn, 2)} vs index {pct(a.benchmarkReturn, 2)}:{' '}
            <span className={tone(a.activeReturn)}>{pct(a.activeReturn, 2)}</span> active. Allocation is over- or
            underweighting sectors; selection is picking names inside a sector.
          </p>
          <table className="mt-3 min-w-full divide-y divide-slate-100 text-sm">
            <thead className="bg-slate-50">
              <tr>
                <th className="th">Sector</th>
                <th className="th text-right">Weight vs index</th>
                <th className="th text-right">Allocation</th>
                <th className="th text-right">Selection</th>
                <th className="th text-right">Interaction</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100">
              {a.sectors.map((s) => (
                <tr key={s.sector}>
                  <td className="td">{s.sector}</td>
                  <td className="td text-right">{pct(s.portfolioWeight, 1)} / {pct(s.benchmarkWeight, 1)}</td>
                  <td className={`td text-right ${tone(s.allocation)}`}>{bp(s.allocation)}</td>
                  <td className={`td text-right ${tone(s.selection)}`}>{bp(s.selection)}</td>
                  <td className={`td text-right ${tone(s.interaction)}`}>{bp(s.interaction)}</td>
                </tr>
              ))}
            </tbody>
          </table>
          <p className="mt-2 text-xs text-slate-500">{a.assumption}</p>
        </>
      )}
    </div>
  )
}

const bp = (x: number) => `${x >= 0 ? '+' : ''}${(x * 1e4).toFixed(0)} bp`

/** Give appreciated long-term lots instead of cash: same deduction, and the gain is never taxed. */
export function CharityCard({ pid }: { pid: number }) {
  const [amount, setAmount] = useState(10000)
  const [asked, setAsked] = useState<number | null>(null)
  const plan = useAsync(() => (asked ? api.charity(pid, asked) : Promise.resolve(null)), [pid, asked])
  const p = plan.data
  return (
    <div className="card overflow-x-auto">
      <h2 className="font-semibold">Give shares instead of cash</h2>
      <p className="mt-1 text-sm text-slate-500">
        Donating a long-term lot deducts its full market value and the gain is never taxed. The lots with the most gain
        per dollar go first; buy the same names back with the cash to reset the basis.
      </p>
      <form className="mt-3 flex items-center gap-2" onSubmit={(e) => { e.preventDefault(); setAsked(amount) }}>
        <label className="text-sm" htmlFor="gift">Gift</label>
        <input id="gift" type="number" min={500} step={500} value={amount} onChange={(e) => setAmount(Number(e.target.value))}
          className="w-32 rounded-lg border border-slate-300 px-2 py-1 text-right text-sm" />
        <button className="btn-secondary" type="submit">Plan the gift</button>
      </form>
      {plan.error && <ErrorBox message={plan.error} />}
      {plan.loading && asked && <Loading />}
      {p && (
        <>
          <p className="mt-3 text-sm">
            Giving {money(p.donatedValue)} in shares avoids <span className="font-semibold text-emerald-700">{money(p.taxAvoided)}</span> of
            capital-gains tax. {p.note}
          </p>
          {p.lots.length > 0 && (
            <table className="mt-3 min-w-full divide-y divide-slate-100 text-sm">
              <thead className="bg-slate-50">
                <tr>
                  <th className="th">Ticker</th><th className="th">Lot</th><th className="th">Acquired</th>
                  <th className="th text-right">Shares</th><th className="th text-right">Value</th>
                  <th className="th text-right">Gain</th><th className="th text-right">Tax avoided</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-100">
                {p.lots.map((l) => (
                  <tr key={l.lotId}>
                    <td className="td font-medium">{l.ticker}</td>
                    <td className="td text-slate-500">#{l.lotId}</td>
                    <td className="td">{l.acquiredOn}</td>
                    <td className="td text-right">{shares(l.shares)}</td>
                    <td className="td text-right">{money(l.marketValue)}</td>
                    <td className="td text-right">{signedMoney(l.unrealizedGain)}</td>
                    <td className="td text-right">{money(l.taxAvoided)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </>
      )}
    </div>
  )
}
