import { useState } from 'react'
import { Link } from 'react-router-dom'
import { api } from '../api/client'
import { useAsync } from '../api/useAsync'
import type { AttentionItem, AttentionKind, AttentionSeverity } from '../api/types'
import { ErrorBox, Loading, Panel } from './ui'
import { money, pct } from '../format'

const SEVERITY: Record<AttentionSeverity, { mark: string; cls: string; label: string }> = {
  CRITICAL: { mark: '●', cls: 'text-rose-500 drop-shadow-[0_0_6px_rgba(255,79,123,.8)]', label: 'Critical' },
  WARNING: { mark: '▲', cls: 'text-amber-500 drop-shadow-[0_0_6px_rgba(255,184,0,.7)]', label: 'Warning' },
  INFO: { mark: '○', cls: 'text-sky-500', label: 'Info' },
}

const ACTION: Record<AttentionKind, string> = {
  APPROVAL: 'Review',
  TRACKING_ERROR: 'Rebalance',
  HARVEST: 'Harvest',
  GAIN_BUDGET: 'Check budget',
  IDLE_CASH: 'Invest',
}

function figure(i: AttentionItem): string {
  switch (i.kind) {
    case 'APPROVAL': return i.amount == null ? '' : `est. tax ${money(i.amount)}`
    case 'TRACKING_ERROR': return `${pct(i.ratio ?? 0)} tracking error`
    case 'HARVEST': return `${money(i.amount ?? 0)} of losses`
    case 'GAIN_BUDGET': return `${pct(i.ratio ?? 0, 0)} of budget used`
    case 'IDLE_CASH': return `${money(i.amount ?? 0)} · ${pct(i.ratio ?? 0, 1)}`
  }
}

/** Everything across the book that needs a person, worst first, each one click from the page that fixes it. */
export function AttentionPanel({ householdId, className = '', limit = 7, compact = false }: {
  householdId?: number; className?: string; limit?: number; compact?: boolean
}) {
  const data = useAsync(() => api.attention(), [])
  const [all, setAll] = useState(false)
  const items = (data.data?.items ?? []).filter((i) => householdId == null || i.householdId === householdId)
  const counts = (['CRITICAL', 'WARNING', 'INFO'] as const).map((s) => [s, items.filter((i) => i.severity === s).length] as const)
  const shown = all ? items : items.slice(0, limit)

  return (
    <Panel title="Needs attention" flush className={`overflow-hidden ${className}`}
      actions={data.data && (
        <div className="flex items-center gap-3 text-xs text-slate-500">
          {counts.filter(([, n]) => n > 0).map(([s, n]) => (
            <span key={s} className="flex items-center gap-1"><span aria-hidden className={SEVERITY[s].cls}>{SEVERITY[s].mark}</span>{n} {SEVERITY[s].label.toLowerCase()}</span>
          ))}
        </div>
      )}>
      {data.error && <div className="px-5 pb-4"><ErrorBox message={data.error} onRetry={data.reload} /></div>}
      {!data.data && !data.error && <div className="px-5 pb-4"><Loading /></div>}
      {data.data && items.length === 0 && (
        <div className="px-5 pb-6 text-sm text-emerald-600">All clear: nothing needs a decision.</div>
      )}
      {data.data && items.length > 0 && (
        <ul className="divide-y divide-white/[0.04]">
          {shown.map((i, n) => (
            <li key={`${i.kind}-${i.portfolioId}-${n}`} className="flex items-center gap-3 px-5 py-2.5 hover:bg-white/[0.02]">
              <span aria-hidden className={`w-4 text-center text-sm ${SEVERITY[i.severity].cls}`}>{SEVERITY[i.severity].mark}</span>
              <span className="sr-only">{SEVERITY[i.severity].label}:</span>
              <div className="min-w-0 flex-1">
                <div className="truncate text-sm font-medium text-slate-900">{i.title}</div>
                <div className="truncate text-xs text-slate-500">
                  {householdId == null ? `${i.household} · ` : ''}{i.account}{compact && figure(i) ? ` · ${figure(i)}` : ''}
                </div>
              </div>
              {!compact && <span className="hidden text-right text-xs tabular-nums text-slate-600 sm:block">{figure(i)}</span>}
              <Link to={i.link} className="btn-secondary shrink-0 px-2.5 py-1 text-xs">
                {ACTION[i.kind]}<span className="sr-only"> {i.account}</span> <span aria-hidden>→</span>
              </Link>
            </li>
          ))}
        </ul>
      )}
      {items.length > limit && (
        <button className="w-full border-t border-white/[0.04] py-2 text-xs font-medium text-sky-600 hover:bg-white/[0.02]"
          onClick={() => setAll(!all)}>{all ? 'Show fewer' : `Show all ${items.length}`}</button>
      )}
      {data.data && data.data.accountsUnavailable > 0 && (
        <div className="border-t border-white/[0.04] px-5 py-2 text-xs text-amber-600">
          Market checks unavailable for {data.data.accountsUnavailable} accounts
        </div>
      )}
    </Panel>
  )
}
