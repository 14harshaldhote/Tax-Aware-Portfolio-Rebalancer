import { Fragment, useState } from 'react'
import { useParams } from 'react-router-dom'
import { api } from '../api/client'
import { useAsync } from '../api/useAsync'
import type { Holding } from '../api/types'
import { Badge, Chip, Delta, ErrorBox, Loading, PageHeader, Panel, Segmented, StatCard, WeightBar } from '../components/ui'
import { AttributionCard, RebalanceCheckCard } from '../components/Analytics'
import { TaxYearPanel } from '../components/TaxYear'
import GainLossChart from '../components/charts/GainLossChart'
import PerformanceChart from '../components/charts/PerformanceChart'
import SectorChart from '../components/charts/SectorChart'
import { money, money2, moneyCompact, pct, rowTone, shares, signedMoney, signedPct, tone } from '../format'

const RANGES = [
  { value: 30, label: '1M' },
  { value: 91, label: '3M' },
  { value: 182, label: '6M' },
  { value: 365, label: '1Y' },
  { value: 1095, label: '3Y' },
]

function monthAgo(): string {
  const d = new Date()
  d.setMonth(d.getMonth() - 1)
  return d.toISOString().slice(0, 10)
}

export default function OverviewPage() {
  const pid = Number(useParams().pid)
  const [days, setDays] = useState(365)
  const summary = useAsync(() => api.portfolio(pid), [pid])
  const holdings = useAsync(() => api.holdings(pid), [pid])
  const risk = useAsync(() => api.risk(pid), [pid])
  const history = useAsync(() => api.history(pid, days), [pid, days])
  const sectors = useAsync(() => api.attribution(pid, monthAgo()), [pid])
  const [open, setOpen] = useState<number | null>(null)

  if (summary.error) return <ErrorBox message={summary.error} onRetry={summary.reload} />
  if (!summary.data) return <Loading />
  const s = summary.data
  const maxWeight = Math.max(0.01, ...(holdings.data ?? []).flatMap((h) => [h.weight, h.benchmarkWeight]))
  const gainPct = s.costBasis > 0 ? s.unrealizedGain / s.costBasis : 0

  const h = history.data ?? []
  const first = h[0]
  const last = h[h.length - 1]
  const ret = first && last ? last.holdings / first.holdings - 1 : 0
  const idxRet = first && last ? last.index / first.index - 1 : 0
  const rangeLabel = RANGES.find((r) => r.value === days)?.label ?? ''

  const movers = [...(holdings.data ?? [])]
    .sort((a, b) => Math.abs(b.unrealizedGain) - Math.abs(a.unrealizedGain))
    .slice(0, 8)
    .sort((a, b) => b.unrealizedGain - a.unrealizedGain)
    .map((x) => ({ label: x.ticker, value: x.unrealizedGain }))

  return (
    <>
      <PageHeader
        title={s.name}
        subtitle={<>
          <Chip>As of {s.asOf}</Chip>
          <Chip>{s.lotMethod}</Chip>
          <Chip>ST {pct(s.taxRateShortTerm, 0)} · LT {pct(s.taxRateLongTerm, 0)}</Chip>
          {s.accountNumber && <Chip>Account {s.accountNumber}</Chip>}
        </>}
      />

      <div className="grid grid-cols-2 gap-4 xl:grid-cols-4">
        <StatCard label="Total value" value={money(s.totalValue)} valueClass="glow-cyan"
          hint={<>{money(s.cash)} cash · {s.openLots} open lots</>} />
        <StatCard
          label="Unrealised gain"
          value={signedMoney(s.unrealizedGain)}
          valueClass={`${tone(s.unrealizedGain)} ${s.unrealizedGain >= 0 ? 'glow-green' : 'glow-red'}`}
          hint={<span className="flex items-center gap-2"><Delta value={gainPct}>{signedPct(gainPct, 1)}</Delta> on {money(s.costBasis)} basis</span>}
        />
        <StatCard
          label={`Return, ${rangeLabel}`}
          value={history.data ? signedPct(ret, 2) : '…'}
          valueClass={tone(ret)}
          hint={history.data ? <span className="flex items-center gap-2"><Delta value={ret - idxRet}>{signedPct(ret - idxRet, 2)}</Delta> vs index {signedPct(idxRet, 2)}</span> : null}
        />
        <StatCard
          label="Tracking error"
          value={risk.data ? pct(risk.data.trackingError) : '…'}
          valueClass={risk.data && risk.data.trackingError > 0.015 ? 'text-amber-600' : ''}
          hint={risk.data && (risk.data.trackingError > 0.015 ? <Badge tone="amber">above 1.50% target</Badge> : <Badge tone="green">within 1.50% target</Badge>)}
        />
      </div>

      <div className="mt-5"><TaxYearPanel pid={pid} /></div>

      <div className="mt-5 grid gap-5 xl:grid-cols-3">
        <Panel title="Performance vs index" className="xl:col-span-2"
          actions={<Segmented label="Chart range" value={days} options={RANGES} onChange={setDays} />}>
          <div className="h-72">
            {history.error ? <ErrorBox message={history.error} /> : h.length ? <PerformanceChart data={h} /> : <Loading />}
          </div>
        </Panel>
        <Panel title="Sector weights">
          <div className="h-72">
            {sectors.error ? <ErrorBox message={sectors.error} /> : sectors.data ? <SectorChart sectors={sectors.data.sectors} /> : <Loading />}
          </div>
        </Panel>
      </div>

      <div className="mt-5 grid gap-5 xl:grid-cols-3">
        <RebalanceCheckCard pid={pid} />
        <Panel title="Largest unrealised gains and losses" className="xl:col-span-2">
          <div className="h-64">{holdings.data ? <GainLossChart rows={movers} /> : <Loading />}</div>
        </Panel>
      </div>

      <div className="mt-5"><AttributionCard pid={pid} /></div>

      <Panel title="Holdings" flush className="mt-5 overflow-hidden"
        actions={holdings.data && <span className="text-xs text-slate-500">{holdings.data.length} positions · {moneyCompact(s.marketValue)}</span>}>
        {holdings.error && <ErrorBox message={holdings.error} />}
        {!holdings.data ? (
          <div className="px-5"><Loading /></div>
        ) : (
          <div className="overflow-x-auto">
            <table className="min-w-full">
              <thead className="table-head">
                <tr>
                  <th className="th pl-5">Ticker</th>
                  <th className="th">Sector</th>
                  <th className="th text-right">Value</th>
                  <th className="th">Weight vs index</th>
                  <th className="th text-right">Active</th>
                  <th className="th text-right">Unrealised</th>
                  <th className="th text-right">Return</th>
                  <th className="th pr-5 text-right">Lots</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-white/[0.04]">
                {holdings.data.map((x) => {
                  const r = x.costBasis > 0 ? x.unrealizedGain / x.costBasis : 0
                  return (
                    <Fragment key={x.securityId}>
                      <tr className={`cursor-pointer transition ${rowTone(x.unrealizedGain)}`} onClick={() => setOpen(open === x.securityId ? null : x.securityId)}>
                        <td className="td pl-5">
                          <div className="font-semibold text-slate-900">{x.ticker}</div>
                          <div className="text-xs text-slate-500">{x.name}</div>
                        </td>
                        <td className="td text-slate-500">{x.sector}</td>
                        <td className="td text-right font-medium">{money(x.marketValue)}</td>
                        <td className="td">
                          <div className="flex items-center gap-2">
                            <WeightBar weight={x.weight} benchmark={x.benchmarkWeight} max={maxWeight} />
                            <span className="text-xs text-slate-500">{pct(x.weight)}</span>
                          </div>
                        </td>
                        <td className={`td text-right ${tone(x.activeWeight)}`}>{signedPct(x.activeWeight)}</td>
                        <td className={`td text-right font-semibold ${tone(x.unrealizedGain)}`}>{signedMoney(x.unrealizedGain)}</td>
                        <td className="td text-right"><Delta value={r}>{signedPct(r, 1)}</Delta></td>
                        <td className="td pr-5 text-right text-slate-500">{x.lots}</td>
                      </tr>
                      {open === x.securityId && <LotsRow pid={pid} holding={x} />}
                    </Fragment>
                  )
                })}
              </tbody>
            </table>
          </div>
        )}
      </Panel>
    </>
  )
}

function LotsRow({ pid, holding }: { pid: number; holding: Holding }) {
  const lots = useAsync(() => api.lots(pid, holding.securityId), [pid, holding.securityId])
  return (
    <tr>
      <td colSpan={8} className="bg-black/20 px-6 py-3">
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
                <tr key={l.lotId} className={rowTone(l.unrealizedGain)}>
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
