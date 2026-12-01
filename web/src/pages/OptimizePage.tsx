import { useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { CartesianGrid, LabelList, Line, LineChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { api } from '../api/client'
import type { RiskModel, TradeOptions } from '../api/types'
import { useAsync } from '../api/useAsync'
import { canTrade } from '../api/auth'
import { Badge, ErrorBox, Loading, PageHeader } from '../components/ui'
import { money, pct, signedMoney, tone } from '../format'

const LAMBDAS = [0, 0.001, 0.003, 0.01, 0.03, 0.05, 0.1, 0.3, 1]

export default function OptimizePage() {
  const pid = Number(useParams().pid)
  const navigate = useNavigate()
  const frontier = useAsync(() => api.frontier(pid), [pid])
  const runs = useAsync(() => api.runs(pid), [pid])
  const [lambda, setLambda] = useState(0.05)
  const [options, setOptions] = useState<Required<TradeOptions>>({
    spreadBps: 5, wholeShares: false, maxSectorActive: null, cashTarget: 0, riskModel: 'ledoit_wolf',
  })
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  async function propose() {
    setBusy(true)
    setError(null)
    try {
      const run = await api.propose(pid, lambda, options)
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
                  <Line type="monotone" dataKey="tax" stroke="#4f46e5" strokeWidth={2} dot={{ r: 4 }} isAnimationActive={false}>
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
          <TradeOptionsForm options={options} onChange={setOptions} />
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
      <Exclusions pid={pid} />
    </>
  )
}

const SECTOR_LIMITS = [null, 0.05, 0.02, 0.01]

function TradeOptionsForm({ options, onChange }: {
  options: Required<TradeOptions>
  onChange: (o: Required<TradeOptions>) => void
}) {
  const set = <K extends keyof TradeOptions>(k: K, v: Required<TradeOptions>[K]) => onChange({ ...options, [k]: v })
  return (
    <fieldset className="mt-6 space-y-3 text-sm">
      <legend className="font-medium">Trading constraints</legend>
      <label className="flex items-center justify-between gap-2">
        <span>Trading cost (bp, one way)</span>
        <input type="number" min={0} max={100} step={1} value={options.spreadBps} aria-label="Trading cost in basis points"
          onChange={(e) => set('spreadBps', Number(e.target.value))}
          className="w-20 rounded-lg border border-slate-300 px-2 py-1 text-right" />
      </label>
      <label className="flex items-center justify-between gap-2">
        <span>Sector limit vs index</span>
        <select value={String(options.maxSectorActive)} aria-label="Sector limit"
          onChange={(e) => set('maxSectorActive', e.target.value === 'null' ? null : Number(e.target.value))}
          className="rounded-lg border border-slate-300 px-2 py-1">
          {SECTOR_LIMITS.map((l) => <option key={String(l)} value={String(l)}>{l == null ? 'none' : `± ${pct(l, 0)}`}</option>)}
        </select>
      </label>
      <label className="flex items-center justify-between gap-2">
        <span>Cash reserve</span>
        <select value={options.cashTarget} aria-label="Cash reserve" onChange={(e) => set('cashTarget', Number(e.target.value))}
          className="rounded-lg border border-slate-300 px-2 py-1">
          {[0, 0.01, 0.02, 0.05].map((c) => <option key={c} value={c}>{pct(c, 0)}</option>)}
        </select>
      </label>
      <label className="flex items-center justify-between gap-2">
        <span>Risk model</span>
        <select value={options.riskModel} aria-label="Risk model" onChange={(e) => set('riskModel', e.target.value as RiskModel)}
          className="rounded-lg border border-slate-300 px-2 py-1">
          <option value="ledoit_wolf">Ledoit-Wolf shrinkage</option>
          <option value="factor">5-factor (PCA)</option>
          <option value="sample">Sample covariance</option>
        </select>
      </label>
      <label className="flex items-center gap-2">
        <input type="checkbox" checked={options.wholeShares} onChange={(e) => set('wholeShares', e.target.checked)} />
        <span>Whole shares only</span>
      </label>
    </fieldset>
  )
}

/** The client's exclusion list (ESG screen): never bought, and the index is tracked without them. */
function Exclusions({ pid }: { pid: number }) {
  const list = useAsync(() => api.exclusions(pid), [pid])
  const universe = useAsync(() => api.securities(), [])
  const [adding, setAdding] = useState('')
  const [error, setError] = useState<string | null>(null)
  const ids = list.data?.map((e) => e.securityId) ?? []

  async function save(next: number[]) {
    setError(null)
    try {
      await api.setExclusions(pid, next, 'ESG screen')
      list.reload()
    } catch (e) {
      setError((e as Error).message)
    }
  }

  return (
    <div className="card mt-6">
      <h2 className="font-semibold">Exclusions</h2>
      <p className="mt-1 text-sm text-slate-500">
        Names this client won’t hold. The optimizer never buys them and tracks the index without them; existing
        positions are wound down as taxes allow, not dumped.
      </p>
      {list.error && <ErrorBox message={list.error} />}
      <div className="mt-3 flex flex-wrap gap-2">
        {list.data?.map((e) => (
          <span key={e.securityId} className="inline-flex items-center gap-1 rounded-full bg-slate-100 px-3 py-1 text-sm">
            {e.ticker}
            {canTrade() && (
              <button aria-label={`Remove ${e.ticker}`} className="text-slate-500 hover:text-red-600"
                onClick={() => save(ids.filter((id) => id !== e.securityId))}>×</button>
            )}
          </span>
        ))}
        {list.data?.length === 0 && <span className="text-sm text-slate-500">None.</span>}
      </div>
      {canTrade() && universe.data && (
        <div className="mt-3 flex gap-2">
          <select value={adding} onChange={(e) => setAdding(e.target.value)} aria-label="Security to exclude"
            className="rounded-lg border border-slate-300 px-2 py-1 text-sm">
            <option value="">Add a security…</option>
            {universe.data.filter((s) => !ids.includes(s.id)).map((s) => (
              <option key={s.id} value={s.id}>{s.ticker} · {s.sector}</option>
            ))}
          </select>
          <button className="btn-secondary" disabled={!adding} onClick={() => { save([...ids, Number(adding)]); setAdding('') }}>
            Exclude
          </button>
        </div>
      )}
      {error && <div className="mt-3"><ErrorBox message={error} /></div>}
    </div>
  )
}
