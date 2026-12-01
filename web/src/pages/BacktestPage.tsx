import { useState } from 'react'
import { useParams } from 'react-router-dom'
import { CartesianGrid, Legend, Line, LineChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { api } from '../api/client'
import { useAsync } from '../api/useAsync'
import type { BacktestStrategy, BacktestTrigger } from '../api/types'
import { ErrorBox, Loading, PageHeader, StatCard } from '../components/ui'
import { money, pct, signedMoney, tone } from '../format'

const LAMBDAS = [0.25, 0.5, 1, 2]

export default function BacktestPage() {
  const pid = Number(useParams().pid)
  const [lambda, setLambda] = useState(1)
  const [trigger, setTrigger] = useState<BacktestTrigger>('calendar')
  const bt = useAsync(() => api.backtest(pid, lambda, trigger), [pid, lambda, trigger])

  const b = bt.data
  const chart = b?.series.map((p) => ({
    date: p.date,
    Naive: Math.round(p.naive),
    'Tax-aware': Math.round(p.taxAware),
  }))

  return (
    <>
      <PageHeader
        title="Backtest: naive vs tax-aware"
        subtitle="Both start from the same cash in the benchmark and rebalance monthly over the stored prices, paying a 5 bp spread. Naive trims overweight names oldest lots first; tax-aware runs the optimizer. The index is point in time: names that left it or delisted are sold, not quietly dropped."
        actions={
          <div className="flex items-center gap-4">
          <label className="flex items-center gap-2 text-sm font-medium">
            Tax-aware trades
            <select
              value={trigger}
              onChange={(e) => setTrigger(e.target.value as BacktestTrigger)}
              className="rounded-lg border border-slate-300 px-2 py-1.5"
            >
              <option value="calendar">monthly</option>
              <option value="threshold">when worth it</option>
            </select>
          </label>
          <label className="flex items-center gap-2 text-sm font-medium">
            λ (tax weight)
            <select
              value={lambda}
              onChange={(e) => setLambda(Number(e.target.value))}
              className="rounded-lg border border-slate-300 px-2 py-1.5"
            >
              {LAMBDAS.map((l) => <option key={l} value={l}>{l}</option>)}
            </select>
          </label>
          </div>
        }
      />
      {bt.error && <ErrorBox message={bt.error} onRetry={bt.reload} />}
      {bt.loading && <Loading what="Running backtest" />}
      {b && chart && !bt.loading && (
        <>
          <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
            <StatCard
              label="Tax alpha, before liquidation"
              value={`${pct(b.taxAlpha)} / yr`}
              valueClass={tone(b.taxAlpha)}
              hint="tax saved along the way, per year, as a share of the start value"
            />
            <StatCard
              label="Tax alpha, after liquidation"
              value={`${pct(b.taxAlphaLiquidated)} / yr`}
              valueClass={tone(b.taxAlphaLiquidated)}
              hint="if both were sold on the last day: harvesting mostly defers tax"
            />
            <StatCard
              label="Pre-tax difference"
              value={`${pct(b.pretaxDifference)} / yr`}
              hint="return gap from drifting off the index; not tax skill"
            />
            <StatCard
              label="Period"
              value={`${b.years.toFixed(1)} years`}
              hint={`${b.start} to ${b.end} · rebalances ${b.naive.rebalances} naive / ${b.taxAware.rebalances} tax-aware · index ${pct(b.benchmarkReturn, 1)}${b.reconstitutions || b.delistings ? ` · ${b.reconstitutions} index changes, ${b.delistings} delistings` : ''}`}
            />
          </div>

          <div className="card mt-6 h-80">
            <ResponsiveContainer width="100%" height="100%">
              <LineChart data={chart} margin={{ top: 8, right: 16, bottom: 8, left: 16 }}>
                <CartesianGrid strokeDasharray="3 3" stroke="#e2e8f0" />
                <XAxis dataKey="date" minTickGap={60} />
                <YAxis tickFormatter={(v: number) => `$${(v / 1000).toFixed(0)}k`} domain={['auto', 'auto']} />
                <Tooltip formatter={(v: number) => money(v)} />
                <Legend />
                <Line type="monotone" dataKey="Naive" stroke="#94a3b8" dot={false} strokeWidth={2} isAnimationActive={false} />
                <Line type="monotone" dataKey="Tax-aware" stroke="#4f46e5" dot={false} strokeWidth={2} isAnimationActive={false} />
              </LineChart>
            </ResponsiveContainer>
          </div>

          <div className="card mt-6 overflow-x-auto p-0">
            <table className="min-w-full divide-y divide-slate-100">
              <thead className="bg-slate-50">
                <tr>
                  <th className="th">Strategy</th>
                  <th className="th text-right">Pre-tax value</th>
                  <th className="th text-right">Tax paid</th>
                  <th className="th text-right">After tax</th>
                  <th className="th text-right">Tax if sold</th>
                  <th className="th text-right">After liquidation</th>
                  <th className="th text-right">Losses harvested</th>
                  <th className="th text-right">Tracking error</th>
                  <th className="th text-right">Turnover</th>
                  <th className="th text-right">Trading costs</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-100">
                <StrategyRow label="Naive" s={b.naive} />
                <StrategyRow label="Tax-aware" s={b.taxAware} />
              </tbody>
            </table>
          </div>

          <div className="mt-6 grid gap-6 lg:grid-cols-2">
            <YearTable title="Naive: tax by year" s={b.naive} />
            <YearTable title="Tax-aware: tax by year" s={b.taxAware} />
          </div>
          <p className="mt-4 text-xs text-slate-500">{b.assumption}</p>
        </>
      )}
    </>
  )
}

function StrategyRow({ label, s }: { label: string; s: BacktestStrategy }) {
  return (
    <tr>
      <td className="td font-medium">{label}</td>
      <td className="td text-right">{money(s.finalValue)}</td>
      <td className={`td text-right ${tone(s.taxesPaid, true)}`}>{signedMoney(s.taxesPaid)}</td>
      <td className="td text-right">{money(s.afterTaxValue)}</td>
      <td className="td text-right">{money(s.liquidationTax)}</td>
      <td className="td text-right font-medium">{money(s.afterTaxLiquidated)}</td>
      <td className="td text-right">{money(s.harvestedLosses)}</td>
      <td className="td text-right">{pct(s.trackingError)}</td>
      <td className="td text-right">{s.turnover.toFixed(2)}×</td>
      <td className="td text-right">{money(s.tradingCosts ?? 0)}</td>
    </tr>
  )
}

function YearTable({ title, s }: { title: string; s: BacktestStrategy }) {
  return (
    <div className="card overflow-x-auto p-0">
      <h3 className="px-5 pt-4 text-sm font-semibold">{title}</h3>
      <table className="mt-2 min-w-full divide-y divide-slate-100">
        <thead className="bg-slate-50">
          <tr>
            <th className="th">Year</th>
            <th className="th text-right">Short-term</th>
            <th className="th text-right">Long-term</th>
            <th className="th text-right">Tax</th>
          </tr>
        </thead>
        <tbody className="divide-y divide-slate-100">
          {s.years.map((y) => (
            <tr key={y.year}>
              <td className="td">{y.year}</td>
              <td className="td text-right">{signedMoney(y.realizedShortTerm)}</td>
              <td className="td text-right">{signedMoney(y.realizedLongTerm)}</td>
              <td className={`td text-right font-medium ${tone(y.tax, true)}`}>{signedMoney(y.tax)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}
