import { useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { CartesianGrid, LabelList, Line, LineChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { api } from '../api/client'
import { useAsync } from '../api/useAsync'
import { Badge, ErrorBox, Loading, PageHeader } from '../components/ui'
import { money, pct, signedMoney, tone } from '../format'

const LAMBDAS = [0, 0.001, 0.003, 0.01, 0.03, 0.05, 0.1, 0.3, 1]

export default function OptimizePage() {
  const pid = Number(useParams().pid)
  const navigate = useNavigate()
  const frontier = useAsync(() => api.frontier(pid), [pid])
  const runs = useAsync(() => api.runs(pid), [pid])
  const [lambda, setLambda] = useState(0.05)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  async function propose() {
    setBusy(true)
    setError(null)
    try {
      const run = await api.propose(pid, lambda)
      navigate(`/p/${pid}/runs/${run.id}`)
    } catch (e) {
      setError((e as Error).message)
      setBusy(false)
    }
  }

  const points = frontier.data?.points.map((p) => ({
    te: +(p.trackingError * 100).toFixed(3),
    tax: Math.round(p.estTaxCost),
    label: `λ ${p.lambdaTax}`,
  }))

  return (
    <>
      <PageHeader
        title="Tax-aware rebalancing"
        subtitle="Minimise tracking error² + λ × tax cost. λ = 0 tracks the index whatever the tax; a larger λ avoids gains and harvests losses."
      />
      <div className="grid gap-6 lg:grid-cols-3">
        <div className="card lg:col-span-2">
          <h2 className="font-semibold">Tax-efficient frontier</h2>
          <p className="mt-1 text-sm text-slate-500">
            Each point is one optimisation. Down and to the left is better; the curve shows what each basis point of
            tracking error buys in tax.
          </p>
          {frontier.error && <ErrorBox message={frontier.error} onRetry={frontier.reload} />}
          {!points ? (
            <Loading what="Solving the frontier" />
          ) : (
            <div className="mt-4 h-80">
              <ResponsiveContainer width="100%" height="100%">
                <LineChart data={points} margin={{ top: 16, right: 24, bottom: 24, left: 16 }}>
                  <CartesianGrid strokeDasharray="3 3" stroke="#e2e8f0" />
                  <XAxis dataKey="te" type="number" domain={['auto', 'auto']} unit="%" label={{ value: 'Tracking error after', position: 'insideBottom', offset: -12 }} />
                  <YAxis dataKey="tax" tickFormatter={(v) => `$${(v / 1000).toFixed(0)}k`} label={{ value: 'Estimated tax', angle: -90, position: 'insideLeft' }} />
                  <Tooltip formatter={(v: number, n: string) => (n === 'tax' ? money(v) : `${v}%`)} />
                  <Line type="monotone" dataKey="tax" stroke="#4f46e5" strokeWidth={2} dot={{ r: 4 }}>
                    <LabelList dataKey="label" position="top" fontSize={10} />
                  </Line>
                </LineChart>
              </ResponsiveContainer>
            </div>
          )}
          {frontier.data && (
            <p className="text-xs text-slate-500">Tracking error today: {pct(frontier.data.trackingErrorNow)}</p>
          )}
        </div>

        <div className="card">
          <h2 className="font-semibold">Propose trades</h2>
          <label className="mt-4 block text-sm font-medium" htmlFor="lambda">Tax weight λ = {lambda}</label>
          <input
            id="lambda"
            type="range"
            min={0}
            max={LAMBDAS.length - 1}
            value={LAMBDAS.indexOf(lambda)}
            onChange={(e) => setLambda(LAMBDAS[Number(e.target.value)])}
            className="mt-2 w-full"
          />
          <div className="flex justify-between text-xs text-slate-500">
            <span>track index</span>
            <span>avoid tax</span>
          </div>
          <button className="btn-primary mt-6 w-full justify-center" onClick={propose} disabled={busy}>
            {busy ? 'Optimising…' : 'Run optimizer'}
          </button>
          {error && <div className="mt-3"><ErrorBox message={error} /></div>}

          <h3 className="mt-8 text-sm font-semibold">Recent proposals</h3>
          <ul className="mt-2 divide-y divide-slate-100 text-sm">
            {runs.data?.slice(0, 8).map((r) => (
              <li key={r.id} className="flex items-center justify-between py-2">
                <Link className="text-indigo-700 hover:underline" to={`/p/${pid}/runs/${r.id}`}>
                  #{r.id} · λ {r.lambdaTax}
                </Link>
                <span className="flex items-center gap-2">
                  {r.proposal && <span className={tone(r.proposal.estTaxCost, true)}>{signedMoney(r.proposal.estTaxCost)}</span>}
                  <Badge tone={r.status === 'APPROVED' ? 'green' : r.status === 'FAILED' || r.status === 'REJECTED' ? 'red' : 'slate'}>{r.status}</Badge>
                </span>
              </li>
            ))}
            {runs.data?.length === 0 && <li className="py-2 text-slate-500">None yet.</li>}
          </ul>
        </div>
      </div>
    </>
  )
}
