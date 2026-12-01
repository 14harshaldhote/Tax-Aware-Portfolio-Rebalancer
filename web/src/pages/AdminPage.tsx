import { useState } from 'react'
import { api } from '../api/client'
import { getSession, type Role } from '../api/auth'
import { useAsync } from '../api/useAsync'
import type { AdminUser, AuditVerification } from '../api/types'
import Icon from '../components/Icon'
import { Avatar, Chip, ErrorBox, Loading, PageHeader, Panel, Segmented, StatCard } from '../components/ui'

const ROLES: Role[] = ['CLIENT', 'ADVISOR', 'APPROVER', 'VIEWER', 'ADMIN']
const PERMISSIONS = ['VIEW', 'TRADE', 'APPROVE', 'ADMINISTER'] as const
const LABEL: Record<Role, string> = { CLIENT: 'Client', ADVISOR: 'Advisor', APPROVER: 'Approver', VIEWER: 'Viewer', ADMIN: 'Admin' }
const ON: Record<Role, string> = {
  CLIENT: 'bg-sky-400/15 text-sky-600 ring-sky-400/50 shadow-[0_0_12px_-2px_rgba(46,225,255,.5)]',
  ADVISOR: 'bg-indigo-400/15 text-indigo-700 ring-indigo-400/50 shadow-[0_0_12px_-2px_rgba(127,107,255,.6)]',
  APPROVER: 'bg-amber-400/15 text-amber-600 ring-amber-400/50 shadow-[0_0_12px_-2px_rgba(255,191,46,.5)]',
  VIEWER: 'bg-white/10 text-slate-800 ring-white/30',
  ADMIN: 'bg-rose-400/15 text-rose-600 ring-rose-400/50 shadow-[0_0_12px_-2px_rgba(255,79,123,.55)]',
}

type Filter = 'all' | 'clients' | 'staff' | 'off'

function ago(iso: string | null): string {
  if (!iso) return 'Never'
  const mins = Math.round((Date.now() - new Date(iso).getTime()) / 60000)
  if (mins < 1) return 'Just now'
  if (mins < 60) return `${mins} min ago`
  const h = Math.round(mins / 60)
  if (h < 24) return `${h} h ago`
  return new Date(iso).toLocaleDateString('en-US', { month: 'short', day: 'numeric', year: 'numeric' })
}

export default function AdminPage() {
  const users = useAsync(() => api.adminUsers(), [])
  const roles = useAsync(() => api.adminRoles(), [])
  const [filter, setFilter] = useState<Filter>('all')
  const [query, setQuery] = useState('')
  const [rows, setRows] = useState<Record<number, AdminUser>>({})
  const [status, setStatus] = useState<Record<number, { ok: boolean; text: string }>>({})
  const [audit, setAudit] = useState<AuditVerification | null>(null)
  const [auditBusy, setAuditBusy] = useState(false)
  const me = getSession()?.userId

  if (users.error) return <ErrorBox message={users.error} onRetry={users.reload} />
  if (!users.data) return <Loading />
  const all = users.data.map((u) => rows[u.id] ?? u)
  const q = query.trim().toLowerCase()
  const shown = all.filter((u) => {
    if (filter === 'clients' && !u.roles.includes('CLIENT')) return false
    if (filter === 'staff' && u.roles.every((r) => r === 'CLIENT')) return false
    if (filter === 'off' && u.active) return false
    return !q || [u.fullName ?? '', u.email, u.household ?? ''].some((s) => s.toLowerCase().includes(q))
  })

  async function save(u: AdminUser, change: () => Promise<AdminUser>, okText: string) {
    setStatus((s) => ({ ...s, [u.id]: { ok: true, text: 'Saving…' } }))
    try {
      const next = await change()
      setRows((r) => ({ ...r, [u.id]: next }))
      setStatus((s) => ({ ...s, [u.id]: { ok: true, text: okText } }))
      roles.reload()
    } catch (e) {
      setStatus((s) => ({ ...s, [u.id]: { ok: false, text: (e as Error).message } }))
    }
  }

  function toggleRole(u: AdminUser, role: Role) {
    const next = u.roles.includes(role) ? u.roles.filter((r) => r !== role) : [...u.roles, role]
    void save(u, () => api.setUserRoles(u.id, next), 'Roles saved · apply at next sign-in')
  }

  async function verify() {
    setAuditBusy(true)
    try { setAudit(await api.verifyAudit()) } finally { setAuditBusy(false) }
  }

  const active = all.filter((u) => u.active).length
  const admins = all.filter((u) => u.roles.includes('ADMIN')).length

  return (
    <>
      <PageHeader title="Users & roles" subtitle={<><Chip>{all.length} users</Chip><Chip>{active} active</Chip></>} />

      <div className="grid grid-cols-2 gap-4 xl:grid-cols-4">
        <StatCard label="Users" value={all.length} icon={<Icon name="clients" />} hint={`${all.length - active} switched off`} />
        <StatCard label="Clients" value={all.filter((u) => u.roles.includes('CLIENT')).length} icon={<Icon name="wallet" />}
          hint={`${all.filter((u) => u.roles.some((r) => r !== 'CLIENT')).length} staff`} />
        <StatCard label="Administrators" value={admins} icon={<Icon name="shield" />} valueClass="text-rose-600 glow-red" />
        <div className="card">
          <div className="flex items-center justify-between">
            <div className="eyebrow">Audit chain</div>
            <button className="btn-secondary px-2.5 py-1 text-xs" onClick={verify} disabled={auditBusy}>
              {auditBusy ? 'Checking…' : 'Verify'}
            </button>
          </div>
          {audit ? (
            <>
              <div className={`mt-2 text-[26px] font-semibold leading-none ${audit.valid ? 'text-emerald-600 glow-green' : 'text-rose-600 glow-red'}`}>
                {audit.valid ? 'Intact' : 'Tampered'}
              </div>
              <div className="mt-2 text-xs text-slate-500">
                {audit.checked.toLocaleString()} events checked{audit.firstBrokenId ? ` · first bad row #${audit.firstBrokenId}` : ''}
              </div>
            </>
          ) : (
            <div className="mt-2 text-[26px] font-semibold leading-none text-slate-400">Not checked</div>
          )}
        </div>
      </div>

      <Panel title="Permissions by role" flush className="mt-5 overflow-hidden">
        {roles.error && <div className="px-5 pb-4"><ErrorBox message={roles.error} /></div>}
        {roles.data && (
          <div className="overflow-x-auto">
            <table className="min-w-full">
              <thead className="table-head">
                <tr>
                  <th className="th pl-5">Role</th>
                  {PERMISSIONS.map((p) => <th key={p} className="th text-center">{p.charAt(0) + p.slice(1).toLowerCase()}</th>)}
                  <th className="th pr-5 text-right">Users</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-white/[0.04]">
                {roles.data.map((r) => (
                  <tr key={r.role} className="hover:bg-white/[0.02]">
                    <td className="td pl-5">
                      <span className={`inline-flex rounded-md px-2 py-0.5 text-xs font-semibold ring-1 ring-inset ${ON[r.role]}`}>{LABEL[r.role]}</span>
                      <div className="mt-1 max-w-md text-xs text-slate-500">{r.description}</div>
                    </td>
                    {PERMISSIONS.map((p) => (
                      <td key={p} className="td text-center">
                        {r.permissions.includes(p) ? (
                          <span className="inline-flex h-6 w-6 items-center justify-center rounded-full bg-emerald-400/15 text-emerald-600 shadow-[0_0_10px_-2px_rgba(44,240,168,.6)]">
                            <Icon name="check" className="h-3.5 w-3.5" /><span className="sr-only">allowed</span>
                          </span>
                        ) : (
                          <span className="text-slate-400"><span aria-hidden>—</span><span className="sr-only">not allowed</span></span>
                        )}
                      </td>
                    ))}
                    <td className="td pr-5 text-right font-semibold">{r.users}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Panel>

      <Panel title="Users" flush className="mt-5 overflow-hidden"
        actions={
          <div className="flex flex-wrap items-center gap-2">
            <Segmented<Filter> label="Filter users" value={filter} onChange={setFilter}
              options={[{ value: 'all', label: 'All' }, { value: 'clients', label: 'Clients' }, { value: 'staff', label: 'Staff' }, { value: 'off', label: 'Switched off' }]} />
            <label className="flex items-center gap-2 rounded-lg border border-white/10 bg-white/[0.03] px-2.5 py-1.5">
              <Icon name="search" className="h-4 w-4 text-slate-500" />
              <input value={query} onChange={(e) => setQuery(e.target.value)} placeholder="Search" aria-label="Search users"
                className="w-40 bg-transparent text-sm outline-none placeholder:text-slate-500" />
            </label>
          </div>
        }>
        <div className="overflow-x-auto">
          <table className="min-w-full">
            <thead className="table-head">
              <tr>
                <th className="th pl-5">User</th>
                <th className="th">Roles</th>
                <th className="th">Household</th>
                <th className="th">Last sign-in</th>
                <th className="th pr-5 text-right">Sign-in</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-white/[0.04]">
              {shown.map((u) => (
                <tr key={u.id} className={`transition ${u.active ? 'hover:bg-white/[0.02]' : 'opacity-60'}`}>
                  <td className="td pl-5">
                    <div className="flex items-center gap-3">
                      <Avatar name={u.fullName ?? u.email} />
                      <div>
                        <div className="font-semibold text-slate-900">
                          {u.fullName ?? u.email}
                          {u.id === me && <span className="ml-2 text-[11px] font-medium text-sky-600">you</span>}
                        </div>
                        <div className="text-xs text-slate-500">{u.email}</div>
                        {status[u.id] && (
                          <div className={`mt-0.5 text-[11px] ${status[u.id]!.ok ? 'text-emerald-600' : 'text-rose-600'}`} role="status">{status[u.id]!.text}</div>
                        )}
                      </div>
                    </div>
                  </td>
                  <td className="td">
                    <div className="flex flex-wrap gap-1.5" role="group" aria-label={`Roles for ${u.email}`}>
                      {ROLES.map((r) => {
                        const on = u.roles.includes(r)
                        return (
                          <button key={r} type="button" aria-pressed={on} onClick={() => toggleRole(u, r)}
                            className={`rounded-md px-2 py-0.5 text-[11px] font-semibold ring-1 ring-inset transition ${on ? ON[r] : 'text-slate-500 ring-white/10 hover:text-slate-800 hover:ring-white/25'}`}>
                            {LABEL[r]}
                          </button>
                        )
                      })}
                    </div>
                  </td>
                  <td className="td text-slate-600">
                    {u.household ?? '–'}
                    {u.portfolios > 0 && <span className="ml-1.5 text-xs text-slate-500">· {u.portfolios} {u.portfolios === 1 ? 'account' : 'accounts'}</span>}
                  </td>
                  <td className="td text-slate-600">{ago(u.lastLoginAt)}</td>
                  <td className="td pr-5 text-right">
                    <button
                      type="button"
                      role="switch"
                      aria-checked={u.active}
                      aria-label={`Sign-in for ${u.email}`}
                      onClick={() => void save(u, () => api.setUserActive(u.id, !u.active), u.active ? 'Switched off · sessions ended' : 'Switched on')}
                      className={`relative inline-flex h-6 w-11 items-center rounded-full transition ${u.active ? 'bg-emerald-400/80 shadow-[0_0_14px_-2px_rgba(44,240,168,.7)]' : 'bg-white/15'}`}
                    >
                      <span className={`inline-block h-5 w-5 rounded-full bg-white shadow transition ${u.active ? 'translate-x-5' : 'translate-x-0.5'}`} />
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </Panel>
    </>
  )
}
