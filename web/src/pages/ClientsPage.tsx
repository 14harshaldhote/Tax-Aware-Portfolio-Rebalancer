import { Fragment, useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { api } from '../api/client'
import { useAsync } from '../api/useAsync'
import { AttentionPanel } from '../components/Attention'
import ClientBookChart from '../components/charts/ClientBookChart'
import Icon from '../components/Icon'
import { Avatar, Badge, Chip, Delta, ErrorBox, Loading, PageHeader, Panel, StatCard } from '../components/ui'
import { money, moneyCompact, pct, rowTone, signedMoney, signedPct, tone } from '../format'

export default function ClientsPage() {
  const navigate = useNavigate()
  const clients = useAsync(() => api.clients(), [])
  const [open, setOpen] = useState<number | null>(null)
  const [query, setQuery] = useState('')

  if (clients.error) return <ErrorBox message={clients.error} onRetry={clients.reload} />
  if (!clients.data) return <Loading />
  const list = clients.data
  const aum = list.reduce((a, c) => a + c.totalValue, 0)
  const gain = list.reduce((a, c) => a + c.unrealizedGain, 0)
  const basis = list.reduce((a, c) => a + c.costBasis, 0)
  const accounts = list.flatMap((c) => c.accounts)
  const ira = accounts.filter((a) => a.accountType === 'IRA').length
  const top = list[0]
  const q = query.trim().toLowerCase()
  const shown = list.filter((c) => !q || [c.name, c.contactName ?? '', c.contactEmail, c.segment ?? '',
    ...c.accounts.map((a) => a.name)].some((s) => s.toLowerCase().includes(q)))

  return (
    <>
      <PageHeader title="Clients" subtitle={<><Chip>{list.length} households</Chip><Chip>{accounts.length} accounts</Chip></>} />

      <div className="grid grid-cols-2 gap-4 xl:grid-cols-4">
        <StatCard label="Assets under management" value={moneyCompact(aum)} valueClass="glow-cyan" icon={<Icon name="wallet" />}
          hint={money(aum)} />
        <StatCard label="Unrealised gain" value={signedMoney(gain)} icon={<Icon name="trend" />}
          valueClass={`${tone(gain)} ${gain >= 0 ? 'glow-green' : 'glow-red'}`}
          hint={basis > 0 && <span className="flex items-center gap-2"><Delta value={gain}>{signedPct(gain / basis, 1)}</Delta> on cost</span>} />
        <StatCard label="Accounts" value={accounts.length} icon={<Icon name="layers" />}
          hint={`${accounts.length - ira} taxable · ${ira} IRA`} />
        <StatCard label="Largest client" value={top ? pct(top.totalValue / aum, 1) : '–'} icon={<Icon name="clients" />}
          hint={top ? `${top.name} · ${moneyCompact(top.totalValue)}` : null} />
      </div>

      <div className="mt-5 grid gap-5 xl:grid-cols-5">
        <AttentionPanel className="xl:col-span-3" />
        <Panel title="Value by client" className="xl:col-span-2">
          <div style={{ height: Math.max(160, list.length * 56 + 40) }}><ClientBookChart clients={list} /></div>
        </Panel>
      </div>

      <Panel title="Client book" flush className="mt-5 overflow-hidden"
        actions={
          <label className="flex items-center gap-2 rounded-lg border border-white/10 bg-white/[0.03] px-2.5 py-1.5">
            <Icon name="search" className="h-4 w-4 text-slate-500" />
            <input value={query} onChange={(e) => setQuery(e.target.value)} placeholder="Search" aria-label="Search clients"
              className="w-44 bg-transparent text-sm outline-none placeholder:text-slate-500" />
          </label>
        }>
        <div className="overflow-x-auto">
          <table className="min-w-full">
            <thead className="table-head">
              <tr>
                <th className="th pl-5">Client</th>
                <th className="th">Segment</th>
                <th className="th">Accounts</th>
                <th className="th text-right">Value</th>
                <th className="th">Share of book</th>
                <th className="th text-right">Unrealised</th>
                <th className="th pr-5 text-right">Return</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-white/[0.04]">
              {shown.map((c) => {
                const r = c.costBasis > 0 ? c.unrealizedGain / c.costBasis : 0
                const share = aum > 0 ? c.totalValue / aum : 0
                return (
                  <Fragment key={c.householdId}>
                    <tr className={`cursor-pointer transition ${rowTone(c.unrealizedGain)}`}
                      onClick={() => setOpen(open === c.householdId ? null : c.householdId)}>
                      <td className="td pl-5">
                        <div className="flex items-center gap-3">
                          <Avatar name={c.name} />
                          <div>
                            <Link to={`/clients/${c.householdId}`} onClick={(e) => e.stopPropagation()}
                              className="font-semibold text-slate-900 hover:text-sky-700 hover:underline">{c.name}</Link>
                            <div className="text-xs text-slate-500">{c.contactName} · {c.contactEmail}</div>
                          </div>
                        </div>
                      </td>
                      <td className="td">{c.segment ? <Badge tone="indigo">{c.segment}</Badge> : '–'}</td>
                      <td className="td text-slate-600">
                        {/* The click reaches the row, which opens the accounts. */}
                        <button type="button" aria-expanded={open === c.householdId} className="inline-flex items-center gap-1 hover:text-slate-900">
                          {c.accounts.length} <Icon name="chevron" className="h-3.5 w-3.5" /><span className="sr-only">accounts of {c.name}</span>
                        </button>
                      </td>
                      <td className="td text-right font-semibold text-slate-900">{money(c.totalValue)}</td>
                      <td className="td">
                        <div className="flex items-center gap-2">
                          <div className="h-1.5 w-28 overflow-hidden rounded-full bg-white/[0.08]">
                            <div className="h-full rounded-full bg-gradient-to-r from-sky-400 to-indigo-400 shadow-[0_0_8px_rgba(46,225,255,.5)]" style={{ width: `${share * 100}%` }} />
                          </div>
                          <span className="text-xs text-slate-500">{pct(share, 1)}</span>
                        </div>
                      </td>
                      <td className={`td text-right font-semibold ${tone(c.unrealizedGain)}`}>{signedMoney(c.unrealizedGain)}</td>
                      <td className="td pr-5 text-right"><Delta value={r}>{signedPct(r, 1)}</Delta></td>
                    </tr>
                    {open === c.householdId && c.accounts.map((a) => {
                      const ar = a.costBasis > 0 ? a.unrealizedGain / a.costBasis : 0
                      return (
                        <tr key={a.id} className="bg-black/20 hover:bg-white/[0.03]">
                          <td className="td pl-[4.25rem]" colSpan={2}>
                            <button className="flex items-center gap-2 font-medium text-sky-600 hover:text-sky-800" onClick={() => navigate(`/p/${a.id}/overview`)}>
                              {a.name} <span aria-hidden>→</span>
                            </button>
                          </td>
                          <td className="td">{a.accountType === 'IRA' ? <Badge tone="sky">IRA</Badge> : <Badge>Taxable</Badge>}</td>
                          <td className="td text-right">{money(a.totalValue)}</td>
                          <td className="td text-xs text-slate-500">{a.openLots} lots</td>
                          <td className={`td text-right ${tone(a.unrealizedGain)}`}>{signedMoney(a.unrealizedGain)}</td>
                          <td className="td pr-5 text-right"><Delta value={ar}>{signedPct(ar, 1)}</Delta></td>
                        </tr>
                      )
                    })}
                  </Fragment>
                )
              })}
            </tbody>
          </table>
          {shown.length === 0 && <div className="px-5 py-8 text-center text-sm text-slate-500">No client matches “{query}”</div>}
        </div>
      </Panel>
    </>
  )
}
