import { useEffect, useMemo, useRef, useState } from 'react'
import { useNavigate } from 'react-router-dom'
import type { Client } from '../api/types'
import { moneyCompact, signedMoney, tone } from '../format'
import Icon from './Icon'
import { Avatar, Badge } from './ui'

/** Pick any account of any client the user can see. Search matches the client, contact or account. */
export default function ClientSwitcher({ clients, pid }: { clients: Client[]; pid: number | null }) {
  const navigate = useNavigate()
  const [open, setOpen] = useState(false)
  const [query, setQuery] = useState('')
  const box = useRef<HTMLDivElement>(null)

  const current = useMemo(() => {
    for (const c of clients) {
      const a = c.accounts.find((x) => x.id === pid)
      if (a) return { client: c, account: a }
    }
    return null
  }, [clients, pid])

  useEffect(() => {
    if (!open) return
    const close = (e: MouseEvent) => { if (box.current && !box.current.contains(e.target as Node)) setOpen(false) }
    const esc = (e: KeyboardEvent) => { if (e.key === 'Escape') setOpen(false) }
    document.addEventListener('mousedown', close)
    document.addEventListener('keydown', esc)
    return () => { document.removeEventListener('mousedown', close); document.removeEventListener('keydown', esc) }
  }, [open])

  const q = query.trim().toLowerCase()
  const shown = clients
    .map((c) => {
      const clientHit = !q || [c.name, c.contactName ?? '', c.contactEmail].some((s) => s.toLowerCase().includes(q))
      return { ...c, accounts: clientHit ? c.accounts : c.accounts.filter((a) => a.name.toLowerCase().includes(q)) }
    })
    .filter((c) => c.accounts.length > 0)

  return (
    <div className="relative" ref={box}>
      <button
        type="button"
        aria-haspopup="listbox"
        aria-expanded={open}
        onClick={() => setOpen(!open)}
        className="flex min-w-[280px] items-center gap-3 rounded-xl border border-white/10 bg-white/[0.03] py-1.5 pl-1.5 pr-3 text-left transition hover:border-sky-400/40 hover:bg-white/[0.05]"
      >
        <span aria-hidden="true"><Avatar name={current?.client.name ?? 'All clients'} size="sm" /></span>
        <span className="sr-only">Switch client or account: </span>
        <span className="min-w-0 flex-1">
          <span className="block truncate text-sm font-semibold leading-tight">{current?.client.name ?? 'All clients'}</span>
          <span className="block truncate text-xs leading-tight text-slate-500">{current?.account.name ?? `${clients.length} clients`}</span>
        </span>
        <Icon name="chevron" className="h-4 w-4 text-slate-400" />
      </button>

      {open && (
        <div className="absolute left-0 z-30 mt-2 w-[420px] overflow-hidden rounded-2xl border border-white/10 bg-raised/95 shadow-2xl shadow-black/60 backdrop-blur-xl">
          <div className="flex items-center gap-2 border-b border-white/[0.06] px-3 py-2.5">
            <Icon name="search" className="h-4 w-4 text-slate-400" />
            <input
              autoFocus
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder="Search clients or accounts"
              aria-label="Search clients or accounts"
              className="w-full bg-transparent text-sm outline-none placeholder:text-slate-400"
            />
          </div>
          <div className="max-h-[420px] overflow-y-auto py-1" role="listbox" aria-label="Accounts">
            {shown.map((c) => (
              <div key={c.householdId} className="px-1.5 py-1">
                <div className="flex items-center justify-between px-2 py-1.5">
                  <span className="flex items-center gap-2">
                    <Avatar name={c.name} size="sm" />
                    <span>
                      <span className="block text-sm font-semibold leading-tight">{c.name}</span>
                      <span className="block text-[11px] leading-tight text-slate-500">{c.segment ?? c.contactName}</span>
                    </span>
                  </span>
                  <span className="text-xs font-medium tabular-nums text-slate-600">{moneyCompact(c.totalValue)}</span>
                </div>
                {c.accounts.map((a) => (
                  <button
                    key={a.id}
                    role="option"
                    aria-selected={a.id === pid}
                    onClick={() => { setOpen(false); setQuery(''); navigate(`/p/${a.id}/overview`) }}
                    className={`flex w-full items-center justify-between rounded-lg py-2 pl-11 pr-2 text-left text-sm transition ${a.id === pid ? 'bg-sky-400/10 text-sky-700 shadow-[inset_2px_0_0_0_#2ee1ff]' : 'hover:bg-white/[0.04]'}`}
                  >
                    <span className="flex items-center gap-2">
                      {a.name}
                      {a.accountType === 'IRA' && <Badge tone="sky">IRA</Badge>}
                    </span>
                    <span className="flex items-center gap-3 tabular-nums">
                      <span className={`text-xs ${tone(a.unrealizedGain)}`}>{signedMoney(a.unrealizedGain)}</span>
                      <span className="w-16 text-right text-xs text-slate-600">{moneyCompact(a.totalValue)}</span>
                    </span>
                  </button>
                ))}
              </div>
            ))}
            {shown.length === 0 && <div className="px-4 py-6 text-center text-sm text-slate-500">No match</div>}
          </div>
        </div>
      )}
    </div>
  )
}
