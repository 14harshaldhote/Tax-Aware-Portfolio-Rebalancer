import { Fragment, useState } from 'react'
import { useParams } from 'react-router-dom'
import { api } from '../api/client'
import { useAsync } from '../api/useAsync'
import type { Holding } from '../api/types'
import { Badge, ErrorBox, Loading, PageHeader, StatCard, WeightBar } from '../components/ui'
import { AttributionCard, RebalanceCheckCard } from '../components/Analytics'
import { money, money2, pct, shares, signedMoney, tone } from '../format'

export default function OverviewPage() {
  const pid = Number(useParams().pid)
  const summary = useAsync(() => api.portfolio(pid), [pid])
  const holdings = useAsync(() => api.holdings(pid), [pid])
  const risk = useAsync(() => api.risk(pid), [pid])
  const [open, setOpen] = useState<number | null>(null)

  if (summary.error) return <ErrorBox message={summary.error} onRetry={summary.reload} />
  if (!summary.data) return <Loading />
  const s = summary.data
  const maxWeight = Math.max(0.01, ...(holdings.data ?? []).flatMap((h) => [h.weight, h.benchmarkWeight]))

  return (
    <>
      <PageHeader title={s.name} subtitle={`Marked to close of ${s.asOf} · lot method ${s.lotMethod}`} />
      <div className="grid grid-cols-2 gap-4 lg:grid-cols-4">
        <StatCard label="Total value" value={money(s.totalValue)} hint={`${money(s.cash)} cash`} />
        <StatCard
          label="Unrealised gain"
          value={signedMoney(s.unrealizedGain)}
          valueClass={tone(s.unrealizedGain)}
          hint={`cost basis ${money(s.costBasis)}`}
        />
        <StatCard
          label="Tracking error"
          value={risk.data ? pct(risk.data.trackingError) : '…'}
          hint="annualised, vs benchmark"
        />
        <StatCard label="Open tax lots" value={s.openLots} hint={`ST ${pct(s.taxRateShortTerm, 0)} · LT ${pct(s.taxRateLongTerm, 0)}${s.accountNumber ? ` · account ${s.accountNumber}` : ''}`} />
      </div>

      <div className="mt-6 grid gap-6 lg:grid-cols-3">
        <RebalanceCheckCard pid={pid} />
        <div className="lg:col-span-2"><AttributionCard pid={pid} /></div>
      </div>

      <div className="card mt-6 overflow-x-auto p-0">
        <div className="flex items-center justify-between px-5 py-4">
          <h2 className="font-semibold">Holdings</h2>
          <span className="text-xs text-slate-500">bar = portfolio weight · tick = index weight · click a row for lots</span>
        </div>
        {holdings.error && <ErrorBox message={holdings.error} />}
        {!holdings.data ? (
          <Loading />
        ) : (
          <table className="min-w-full divide-y divide-slate-100">
            <thead className="bg-slate-50">
              <tr>
                <th className="th">Ticker</th>
                <th className="th">Sector</th>
                <th className="th text-right">Value</th>
                <th className="th">Weight vs index</th>
                <th className="th text-right">Active</th>
                <th className="th text-right">Unrealised</th>
                <th className="th text-right">Lots</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100">
              {holdings.data.map((h) => (
                <Fragment key={h.securityId}>
                  <tr className="cursor-pointer hover:bg-slate-50" onClick={() => setOpen(open === h.securityId ? null : h.securityId)}>
                    <td className="td font-medium">{h.ticker}</td>
                    <td className="td text-slate-500">{h.sector}</td>
                    <td className="td text-right">{money(h.marketValue)}</td>
                    <td className="td">
                      <div className="flex items-center gap-2">
                        <WeightBar weight={h.weight} benchmark={h.benchmarkWeight} max={maxWeight} />
                        <span className="text-xs text-slate-500">{pct(h.weight)}</span>
                      </div>
                    </td>
                    <td className={`td text-right ${tone(h.activeWeight)}`}>{pct(h.activeWeight)}</td>
                    <td className={`td text-right ${tone(h.unrealizedGain)}`}>{signedMoney(h.unrealizedGain)}</td>
                    <td className="td text-right">{h.lots}</td>
                  </tr>
                  {open === h.securityId && <LotsRow pid={pid} holding={h} />}
                </Fragment>
              ))}
            </tbody>
          </table>
        )}
      </div>
    </>
  )
}

function LotsRow({ pid, holding }: { pid: number; holding: Holding }) {
  const lots = useAsync(() => api.lots(pid, holding.securityId), [pid, holding.securityId])
  return (
    <tr>
      <td colSpan={7} className="bg-slate-50 px-6 py-3">
        {!lots.data ? (
          <Loading what="Loading lots" />
        ) : (
          <table className="min-w-full">
            <thead>
              <tr>
                <th className="th">Lot</th>
                <th className="th">Acquired</th>
                <th className="th">Term</th>
                <th className="th text-right">Shares</th>
                <th className="th text-right">Basis / share</th>
                <th className="th text-right">Gain</th>
                <th className="th text-right">Gain %</th>
              </tr>
            </thead>
            <tbody>
              {lots.data.map((l) => (
                <tr key={l.lotId}>
                  <td className="td text-slate-500">#{l.lotId}</td>
                  <td className="td">{l.acquiredOn} <span className="text-xs text-slate-400">({l.daysHeld}d)</span></td>
                  <td className="td"><Badge tone={l.term === 'LT' ? 'indigo' : 'amber'}>{l.term}</Badge></td>
                  <td className="td text-right">{shares(l.openQty)}</td>
                  <td className="td text-right">{money2(l.costBasisPerShare)}</td>
                  <td className={`td text-right ${tone(l.unrealizedGain)}`}>{signedMoney(l.unrealizedGain)}</td>
                  <td className={`td text-right ${tone(l.unrealizedGainPct)}`}>{pct(l.unrealizedGainPct, 1)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </td>
    </tr>
  )
}
