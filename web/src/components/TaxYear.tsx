import { useState } from 'react'
import { api } from '../api/client'
import { canTrade } from '../api/auth'
import { useAsync } from '../api/useAsync'
import type { TaxYtd } from '../api/types'
import { Badge, ErrorBox, Loading, Panel } from './ui'
import { budgetTone } from './budget'
import { money, pct, signedMoney, tone } from '../format'

/** This calendar year for one account: harvested losses, what they saved, net gains by term, and the gains budget. */
export function TaxYearPanel({ pid }: { pid: number }) {
  const ytd = useAsync(() => api.taxYtd(pid), [pid])
  if (ytd.error) return <Panel title="Tax savings this year"><ErrorBox message={ytd.error} onRetry={ytd.reload} /></Panel>
  if (!ytd.data) return <Panel title="Tax savings this year"><Loading /></Panel>
  const t = ytd.data
  return (
    <Panel title={`Tax savings, ${t.year}`}
      actions={<span className="text-xs text-slate-500">{t.closures} lot sales this year</span>}>
      <div className="grid gap-6 lg:grid-cols-5">
        <dl className="grid grid-cols-2 gap-x-6 gap-y-5 sm:grid-cols-4 lg:col-span-3">
          <Figure label="Estimated tax saved" value={money(t.estimatedTaxSaved)}
            className={t.estimatedTaxSaved > 0 ? 'text-emerald-600 glow-green' : ''} big />
          <Figure label="Losses harvested" value={money(t.lossesHarvested)} hint={`${pct(t.harvestingYield, 2)} of the account`} />
          <Figure label="Net short-term" value={signedMoney(t.netShortTerm)} className={tone(t.netShortTerm)}
            hint={`${money(t.shortTermGains)} gains · ${money(-t.shortTermLosses)} losses`} />
          <Figure label="Net long-term" value={signedMoney(t.netLongTerm)} className={tone(t.netLongTerm)}
            hint={`${money(t.longTermGains)} gains · ${money(-t.longTermLosses)} losses`} />
        </dl>
        <div className="lg:col-span-2 lg:border-l lg:border-white/[0.06] lg:pl-6">
          <GainBudget pid={pid} ytd={t} onSaved={ytd.reload} />
        </div>
      </div>
    </Panel>
  )
}

function Figure({ label, value, hint, className = '', big = false }: {
  label: string; value: string; hint?: string; className?: string; big?: boolean
}) {
  return (
    <div>
      <dt className="eyebrow">{label}</dt>
      <dd className={`mt-1.5 font-semibold tabular-nums tracking-tight ${big ? 'text-2xl' : 'text-lg'} ${className}`}>{value}</dd>
      {hint && <dd className="mt-1 text-xs text-slate-500">{hint}</dd>}
    </div>
  )
}

function GainBudget({ pid, ytd, onSaved }: { pid: number; ytd: TaxYtd; onSaved: () => void }) {
  const [editing, setEditing] = useState(false)
  const [value, setValue] = useState('')
  const [error, setError] = useState<string | null>(null)
  const used = ytd.budgetUsed ?? 0
  const t = budgetTone(used)
  const realised = Math.max(0, ytd.netGains)

  async function save() {
    setError(null)
    try {
      await api.setGainBudget(pid, value.trim() === '' ? null : Number(value))
      setEditing(false)
      onSaved()
    } catch (e) {
      setError((e as Error).message)
    }
  }

  return (
    <div>
      <div className="flex items-center justify-between">
        <div className="eyebrow">Capital gains budget</div>
        {canTrade() && !editing && (
          <button className="text-xs font-medium text-sky-600 hover:underline"
            onClick={() => { setValue(ytd.gainBudget == null ? '' : String(ytd.gainBudget)); setEditing(true) }}>
            {ytd.gainBudget == null ? 'Set budget' : 'Edit'}
          </button>
        )}
      </div>
      {editing ? (
        <div className="mt-3 flex items-center gap-2">
          <input className="input w-36" type="number" min={0} step={1000} value={value} placeholder="No limit"
            aria-label="Yearly gains budget in dollars" onChange={(e) => setValue(e.target.value)} />
          <button className="btn-primary px-3 py-1.5" onClick={save}>Save</button>
          <button className="btn-secondary px-3 py-1.5" onClick={() => setEditing(false)}>Cancel</button>
        </div>
      ) : ytd.gainBudget == null ? (
        <p className="mt-3 text-sm text-slate-500">No limit set · {money(realised)} net gains realised</p>
      ) : (
        <>
          <div className="mt-2 flex items-baseline justify-between gap-3">
            <span className="text-lg font-semibold tabular-nums">{money(realised)}
              <span className="text-sm font-normal text-slate-500"> of {money(ytd.gainBudget)}</span></span>
            <Badge tone={t.badge}>{pct(used, 0)} · {t.label}</Badge>
          </div>
          <div className="relative mt-3 h-2 rounded-full bg-white/[0.08]" role="meter" aria-label="Gains budget used"
            aria-valuemin={0} aria-valuemax={100} aria-valuenow={Math.round(used * 100)}>
            <div className={`absolute inset-y-0 left-0 rounded-full ${t.bar}`} style={{ width: `${Math.min(100, used * 100)}%` }} />
            <div className="absolute -inset-y-1 left-[80%] w-px bg-slate-500" />
          </div>
          <div className="mt-1.5 flex justify-between text-[11px] text-slate-500">
            <span>{money(Math.max(0, ytd.gainBudget - realised))} left this year</span><span>80%</span>
          </div>
        </>
      )}
      {error && <div className="mt-2"><ErrorBox message={error} /></div>}
    </div>
  )
}
