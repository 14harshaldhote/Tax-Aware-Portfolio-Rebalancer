import { NavLink, Outlet, useLocation, useParams } from 'react-router-dom'
import { useEffect } from 'react'
import { api } from '../api/client'
import { hasRole, lastPortfolio, rememberPortfolio } from '../api/auth'
import { useAsync } from '../api/useAsync'
import ClientSwitcher from './ClientSwitcher'
import ErrorBoundary from './ErrorBoundary'
import Icon, { Logo, type IconName } from './Icon'
import UserMenu from './UserMenu'

const tabs: { to: string; label: string; icon: IconName }[] = [
  { to: 'overview', label: 'Overview', icon: 'overview' },
  { to: 'harvest', label: 'Harvest', icon: 'harvest' },
  { to: 'optimize', label: 'Optimize', icon: 'optimize' },
  { to: 'transition', label: 'Transition', icon: 'transition' },
  { to: 'charts', label: 'Charts', icon: 'layers' },
  { to: 'backtest', label: 'Backtest', icon: 'backtest' },
  { to: 'taxes', label: 'Taxes', icon: 'taxes' },
  { to: 'activity', label: 'Activity', icon: 'activity' },
]

const navClass = ({ isActive }: { isActive: boolean }) =>
  `group flex items-center gap-3 rounded-lg px-3 py-2 text-[13px] font-medium transition ${
    isActive ? 'bg-gradient-to-r from-sky-400/15 to-transparent text-white shadow-[inset_2px_0_0_0_#2ee1ff]' : 'text-slate-500 hover:bg-white/[0.04] hover:text-slate-900'
  }`

export default function Layout() {
  const params = useParams()
  const pid = params.pid ? Number(params.pid) : null
  const location = useLocation()
  const clients = useAsync(() => api.clients(), [])
  const portfolio = pid ?? lastPortfolio() ?? clients.data?.[0]?.accounts[0]?.id ?? null

  useEffect(() => { if (pid) rememberPortfolio(pid) }, [pid])

  return (
    <div className="flex min-h-screen">
      <div className="glass w-60 shrink-0 border-y-0 border-l-0 shadow-none">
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

      </aside>
      </div>

      <div className="min-w-0 flex-1">
        <header className="sticky top-0 z-20 border-b border-white/[0.06] bg-[rgba(11,18,32,0.55)] backdrop-blur-[16px] backdrop-saturate-150">
          <div className="mx-auto flex max-w-[1400px] items-center gap-4 px-8 py-3">
            {clients.data && <ClientSwitcher clients={clients.data} pid={pid} />}
            <div className="ml-auto"><UserMenu /></div>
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
