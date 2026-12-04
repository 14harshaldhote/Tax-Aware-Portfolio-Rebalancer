import { axisProps, tooltipProps, legendProps } from '../chartTheme'
import { useState } from 'react'
import { useParams } from 'react-router-dom'
import { Bar, BarChart, CartesianGrid, Legend, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { api } from '../api/client'
import type { TransitionPlan } from '../api/types'
import { ErrorBox, PageHeader } from '../components/ui'
import { money, pct } from '../format'

export default function TransitionPage() {
  const pid = Number(useParams().pid)
  const [budget, setBudget] = useState(60000)
  const [years, setYears] = useState(4)
  const [plan, setPlan] = useState<TransitionPlan | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  async function run() {
    setBusy(true)
    setError(null)
    try {
      setPlan(await api.transition(pid, budget, years))
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }

  const chart = plan?.years.map((y) => ({
    year: `Year ${y.year}`,
    'Tracking error %': +(y.trackingErrorAfter * 100).toFixed(2),
    'Tax ($k)': +(y.estTaxCost / 1000).toFixed(1),
  }))

  return (
    <>
      <PageHeader
        title="Transition a legacy portfolio"
      />
      <div className="card flex flex-wrap items-end gap-6">
        <label className="text-sm font-medium">
          Net gains allowed per year
          <input
            type="number"
            min={0}
            step={5000}
            value={budget}
            onChange={(e) => setBudget(Number(e.target.value))}
            className="mt-1 block w-44 rounded-lg border border-slate-300 px-3 py-1.5"
          />
        </label>
        <label className="text-sm font-medium">
          Years
          <input
            type="number"
            min={1}
            max={10}
            value={years}
            onChange={(e) => setYears(Number(e.target.value))}
            className="mt-1 block w-24 rounded-lg border border-slate-300 px-3 py-1.5"
          />
        </label>
        <button className="btn-primary" onClick={run} disabled={busy}>
          {busy ? 'Planning…' : 'Plan transition'}
        </button>
      </div>
      {error && <div className="mt-4"><ErrorBox message={error} /></div>}
      {plan && chart && (
        <div className="mt-6 grid gap-6 lg:grid-cols-2">
          <div className="card h-80">
            <ResponsiveContainer width="100%" height="100%">
              <BarChart data={chart} margin={{ top: 8, right: 8, bottom: 8, left: 0 }}>
                <CartesianGrid strokeDasharray="3 3" stroke="rgba(255,255,255,0.06)" />
                <XAxis {...axisProps} dataKey="year" />
                <YAxis {...axisProps} />
                <Tooltip {...tooltipProps} />
                <Legend {...legendProps} />
                <Bar dataKey="Tracking error %" fill="#00a9c8" isAnimationActive={false} />
                <Bar dataKey="Tax ($k)" fill="#d48806" isAnimationActive={false} />
              </BarChart>
            </ResponsiveContainer>
          </div>
          <div className="card overflow-x-auto p-0">
            <table className="min-w-full divide-y divide-white/[0.04]">
              <thead className="table-head">
                <tr>
                  <th className="th">Year</th><th className="th text-right">TE before</th><th className="th text-right">TE after</th>
                  <th className="th text-right">Gains realised</th><th className="th text-right">Tax</th><th className="th text-right">Trades</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-white/[0.04]">
                {plan.years.map((y) => (
                  <tr key={y.year}>
                    <td className="td">{y.year}</td>
                    <td className="td text-right">{pct(y.trackingErrorBefore)}</td>
                    <td className="td text-right font-medium">{pct(y.trackingErrorAfter)}</td>
                    <td className="td text-right">{money(y.realizedGain)}</td>
                    <td className="td text-right">{money(y.estTaxCost)}</td>
                    <td className="td text-right">{y.trades}</td>
                  </tr>
                ))}
              </tbody>
            </table>
            <p className="px-5 py-3 text-xs text-slate-500">{plan.assumption}</p>
          </div>
        </div>
      )}
    </>
  )
}
