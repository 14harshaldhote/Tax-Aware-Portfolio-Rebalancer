import { NavLink, Outlet, useLocation, useNavigate, useParams } from 'react-router-dom'
import { useEffect } from 'react'
import { api } from '../api/client'
import { getSession, hasRole, lastPortfolio, rememberPortfolio, setSession } from '../api/auth'
import { useAsync } from '../api/useAsync'
import ClientSwitcher from './ClientSwitcher'
import ErrorBoundary from './ErrorBoundary'
import Icon, { Logo, type IconName } from './Icon'
import { Avatar } from './ui'

const tabs: { to: string; label: string; icon: IconName }[] = [
  { to: 'overview', label: 'Overview', icon: 'overview' },
  { to: 'harvest', label: 'Harvest', icon: 'harvest' },
  { to: 'optimize', label: 'Optimize', icon: 'optimize' },
  { to: 'transition', label: 'Transition', icon: 'transition' },
  { to: 'backtest', label: 'Backtest', icon: 'backtest' },
  { to: 'taxes', label: 'Taxes', icon: 'taxes' },
  { to: 'activity', label: 'Activity', icon: 'activity' },
]

const ROLE_LABEL: Record<string, string> = {
  CLIENT: 'Client', ADVISOR: 'Advisor', APPROVER: 'Approver', VIEWER: 'Viewer', ADMIN: 'Administrator',
}

const navClass = ({ isActive }: { isActive: boolean }) =>
  `group flex items-center gap-3 rounded-lg px-3 py-2 text-[13px] font-medium transition ${
    isActive ? 'bg-gradient-to-r from-sky-400/15 to-transparent text-white shadow-[inset_2px_0_0_0_#2ee1ff]' : 'text-slate-500 hover:bg-white/[0.04] hover:text-slate-900'
  }`

export default function Layout() {
  const params = useParams()
  const pid = params.pid ? Number(params.pid) : null
  const navigate = useNavigate()
  const location = useLocation()
  const clients = useAsync(() => api.clients(), [])
  const session = getSession()
  const portfolio = pid ?? lastPortfolio() ?? clients.data?.[0]?.accounts[0]?.id ?? null

  useEffect(() => { if (pid) rememberPortfolio(pid) }, [pid])

  const name = session?.fullName ?? session?.email ?? ''
  return (
    <div className="flex min-h-screen">
      <div className="w-60 shrink-0 border-r border-white/[0.06] bg-[#05080d]">
      <aside className="sticky top-0 flex h-screen flex-col px-3 py-5 text-slate-600">
        <div className="flex items-center gap-2.5 px-2">
          <Logo />
          <div className="leading-tight">
            <div className="text-[14px] font-semibold tracking-tight text-white">Tax-Aware</div>
            <div className="bg-gradient-to-r from-sky-400 to-indigo-400 bg-clip-text text-[11px] font-semibold uppercase tracking-[0.18em] text-transparent">Rebalancer</div>
          </div>
        </div>

        <nav className="mt-8 flex-1 space-y-6 overflow-y-auto" aria-label="Main">
          <div className="space-y-0.5">
            <div className="px-3 pb-1.5 text-[10px] font-semibold uppercase tracking-[0.12em] text-slate-400">Book</div>
            <NavLink to="/clients" className={navClass}>
              <Icon name="clients" /> Clients
            </NavLink>
          </div>
          {portfolio && (
            <div className="space-y-0.5">
              <div className="px-3 pb-1.5 text-[10px] font-semibold uppercase tracking-[0.12em] text-slate-400">Portfolio</div>
              {tabs.map((t) => (
                <NavLink key={t.to} to={`/p/${portfolio}/${t.to}`} className={navClass}>
                  <Icon name={t.icon} /> {t.label}
                </NavLink>
              ))}
            </div>
          )}
          {hasRole('ADMIN') && (
            <div className="space-y-0.5">
              <div className="px-3 pb-1.5 text-[10px] font-semibold uppercase tracking-[0.12em] text-slate-400">Administration</div>
              <NavLink to="/admin" className={navClass}>
                <Icon name="shield" /> Users & roles
              </NavLink>
            </div>
          )}
        </nav>

        <div className="mt-4 rounded-xl border border-white/[0.06] bg-white/[0.03] p-2.5">
          <div className="flex items-center gap-2.5">
            <Avatar name={name || '?'} size="sm" />
            <div className="min-w-0 flex-1 leading-tight">
              <div className="truncate text-[13px] font-medium text-white" title={session?.email}>{name}</div>
              <div className="truncate text-[11px] text-slate-500">{session?.roles.map((r) => ROLE_LABEL[r] ?? r).join(', ')}</div>
            </div>
          </div>
          <button
            className="mt-2 flex w-full items-center justify-center gap-2 rounded-lg py-1.5 text-xs font-medium text-slate-500 transition hover:bg-white/5 hover:text-white"
            onClick={async () => {
              // Revoke on the server (refresh family and this access token), then forget locally.
              try { await api.logout() } catch { /* already signed out */ }
              setSession(null)
              navigate('/login')
            }}
          >
            <Icon name="logout" className="h-4 w-4" /> Sign out
          </button>
        </div>
      </aside>
      </div>

      <div className="min-w-0 flex-1">
        <header className="sticky top-0 z-20 border-b border-white/[0.06] bg-canvas/70 backdrop-blur-xl">
          <div className="mx-auto flex max-w-[1400px] items-center gap-4 px-8 py-3">
            {clients.data && <ClientSwitcher clients={clients.data} pid={pid} />}
            <div className="ml-auto flex items-center gap-2 text-xs text-slate-500">
              <span className="relative flex h-2 w-2">
                <span className="absolute inline-flex h-full w-full animate-ping rounded-full bg-emerald-500 opacity-60" />
                <span className="relative inline-flex h-2 w-2 rounded-full bg-emerald-500 shadow-[0_0_8px_#2cf0a8]" />
              </span>
              Live
            </div>
          </div>
        </header>
        <main className="mx-auto max-w-[1400px] px-8 py-7">
          <ErrorBoundary key={location.pathname}>
            <Outlet />
          </ErrorBoundary>
        </main>
      </div>
    </div>
  )
}
