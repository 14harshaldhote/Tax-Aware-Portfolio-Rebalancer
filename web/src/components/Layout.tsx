import { NavLink, Outlet, useLocation, useNavigate, useParams } from 'react-router-dom'
import { api } from '../api/client'
import { getSession, setSession } from '../api/auth'
import { useAsync } from '../api/useAsync'
import ErrorBoundary from './ErrorBoundary'

const tabs = [
  { to: 'overview', label: 'Overview' },
  { to: 'harvest', label: 'Harvest' },
  { to: 'optimize', label: 'Optimize' },
  { to: 'transition', label: 'Transition' },
  { to: 'backtest', label: 'Backtest' },
  { to: 'taxes', label: 'Taxes' },
  { to: 'activity', label: 'Activity' },
]

export default function Layout() {
  const { pid } = useParams()
  const navigate = useNavigate()
  const location = useLocation()
  const { data: portfolios } = useAsync(() => api.portfolios(), [])
  const session = getSession()

  return (
    <div className="min-h-screen">
      <header className="border-b border-slate-200 bg-white">
        <div className="mx-auto flex max-w-7xl flex-wrap items-center gap-x-4 gap-y-2 px-6 py-3">
          <div className="font-semibold text-indigo-700">Tax-Aware Rebalancer</div>
          <select
            aria-label="Portfolio"
            className="rounded-lg border border-slate-300 px-3 py-1.5 text-sm"
            value={pid ?? ''}
            onChange={(e) => navigate(`/p/${e.target.value}/overview`)}
          >
            {portfolios?.map((p) => (
              <option key={p.id} value={p.id}>
                {p.name}
              </option>
            ))}
          </select>
          <nav className="flex gap-1">
            {tabs.map((t) => (
              <NavLink
                key={t.to}
                to={`/p/${pid}/${t.to}`}
                className={({ isActive }) =>
                  `rounded-lg px-3 py-1.5 text-sm font-medium ${isActive ? 'bg-indigo-50 text-indigo-700' : 'text-slate-600 hover:bg-slate-100'}`
                }
              >
                {t.label}
              </NavLink>
            ))}
          </nav>
          <div className="ml-auto flex items-center gap-2 whitespace-nowrap">
          <span className="text-xs text-slate-500" title="Signed in as">
            {session?.email} · {session?.roles.join(', ')}
          </span>
          <button
            className="rounded-lg px-3 py-1.5 text-sm text-slate-500 hover:bg-slate-100"
            onClick={async () => {
              // Revoke on the server (refresh family and this access token), then forget locally.
              try { await api.logout() } catch { /* already signed out */ }
              setSession(null)
              navigate('/login')
            }}
          >
            Sign out
          </button>
          </div>
        </div>
      </header>
      <main className="mx-auto max-w-7xl px-6 py-8">
        <ErrorBoundary key={location.pathname}>
          <Outlet />
        </ErrorBoundary>
      </main>
    </div>
  )
}
