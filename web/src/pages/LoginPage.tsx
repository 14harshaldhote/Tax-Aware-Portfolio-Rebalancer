import { useState } from 'react'
import type { FormEvent } from 'react'
import { useNavigate } from 'react-router-dom'
import { api, toSession } from '../api/client'
import { setSession } from '../api/auth'
import { ErrorBox } from '../components/ui'
import { Logo } from '../components/Icon'

/** Demo users, all with password demo1234. Each role sees and may do different things. */
const DEMO_USERS = [
  { email: 'demo@rebalancer.local', role: 'Client', hint: 'owns the portfolios; proposes and trades' },
  { email: 'advisor@rebalancer.local', role: 'Advisor', hint: 'proposes and trades for clients' },
  { email: 'approver@rebalancer.local', role: 'Approver', hint: 'signs off proposals made by others' },
  { email: 'viewer@rebalancer.local', role: 'Viewer', hint: 'read-only' },
  { email: 'admin@rebalancer.local', role: 'Admin', hint: 'everything, plus the audit check' },
]

export default function LoginPage() {
  const navigate = useNavigate()
  const [email, setEmail] = useState('demo@rebalancer.local')
  const [password, setPassword] = useState('demo1234')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  async function submit(e: FormEvent) {
    e.preventDefault()
    setBusy(true)
    setError(null)
    try {
      const res = await api.login(email, password)
      setSession(toSession(res))
      navigate('/', { replace: true })
    } catch (err) {
      setError((err as Error).message)
      setBusy(false)
    }
  }

  return (
    <div className="grid min-h-screen lg:grid-cols-[1.1fr_1fr]">
      <section className="relative hidden overflow-hidden border-r border-white/[0.06] bg-[#05080d] p-12 lg:flex lg:flex-col">
        <div className="pointer-events-none absolute -left-40 top-1/3 h-[520px] w-[520px] rounded-full bg-indigo-500/20 blur-[120px]" />
        <div className="pointer-events-none absolute -right-20 -top-20 h-[380px] w-[380px] rounded-full bg-sky-400/10 blur-[100px]" />
        <div className="relative flex items-center gap-3">
          <Logo className="h-11 w-11" />
          <div className="leading-tight">
            <div className="text-lg font-semibold tracking-tight text-white">Tax-Aware</div>
            <div className="bg-gradient-to-r from-sky-400 to-indigo-400 bg-clip-text text-xs font-semibold uppercase tracking-[0.22em] text-transparent">Rebalancer</div>
          </div>
        </div>
        <div className="relative mt-auto max-w-lg">
          <h2 className="text-4xl font-semibold leading-tight tracking-tight text-white">
            Track the index.<br />
            <span className="bg-gradient-to-r from-sky-400 via-indigo-400 to-emerald-500 bg-clip-text text-transparent">Keep the tax.</span>
          </h2>
          <svg viewBox="0 0 400 120" className="mt-10 w-full" aria-hidden>
            <defs>
              <linearGradient id="hero-fill" x1="0" y1="0" x2="0" y2="1">
                <stop offset="0" stopColor="#22d8f5" stopOpacity=".35" />
                <stop offset="1" stopColor="#22d8f5" stopOpacity="0" />
              </linearGradient>
            </defs>
            <path d="M0 96 C40 90 60 70 100 74 S160 50 200 56 S260 30 300 34 S360 14 400 10 L400 120 L0 120Z" fill="url(#hero-fill)" />
            <path d="M0 96 C40 90 60 70 100 74 S160 50 200 56 S260 30 300 34 S360 14 400 10" fill="none" stroke="#22d8f5" strokeWidth="2.5" style={{ filter: 'drop-shadow(0 0 6px #22d8f5)' }} />
            <path d="M0 100 C40 96 60 84 100 86 S160 72 200 76 S260 60 300 62 S360 48 400 46" fill="none" stroke="#7d8899" strokeWidth="1.5" strokeDasharray="4 4" />
          </svg>
          <dl className="mt-8 grid grid-cols-3 gap-4">
            {[['3.21%', 'tax alpha a year'], ['30-day', 'wash-sale guard'], ['4-eyes', 'trade approval']].map(([v, l]) => (
              <div key={l} className="rounded-xl border border-white/[0.06] bg-white/[0.03] p-4">
                <dt className="text-xl font-semibold text-emerald-600 glow-green">{v}</dt>
                <dd className="mt-1 text-xs text-slate-500">{l}</dd>
              </div>
            ))}
          </dl>
        </div>
      </section>

      <div className="flex items-center justify-center px-6 py-12">
        <form onSubmit={submit} className="w-full max-w-sm space-y-5">
          <div className="flex items-center gap-3 lg:hidden">
            <Logo />
            <span className="font-semibold text-white">Tax-Aware Rebalancer</span>
          </div>
          <h1 className="text-2xl font-semibold tracking-tight">Sign in</h1>
          <label className="block text-sm font-medium text-slate-700">
            Email
            <input
              type="email"
              autoComplete="username"
              value={email}
              onChange={(e) => setEmail(e.target.value)}
              className="input mt-1.5 block w-full py-2.5"
            />
          </label>
          <label className="block text-sm font-medium text-slate-700">
            Password
            <input
              type="password"
              autoComplete="current-password"
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              className="input mt-1.5 block w-full py-2.5"
            />
          </label>
          {error && <ErrorBox message={error} />}
          <fieldset className="space-y-2">
            <legend className="eyebrow">Demo users · password demo1234</legend>
            <div className="flex flex-wrap gap-1.5 pt-1">
              {DEMO_USERS.map((u) => (
                <button
                  key={u.email}
                  type="button"
                  title={u.hint}
                  aria-pressed={email === u.email}
                  onClick={() => { setEmail(u.email); setPassword('demo1234') }}
                  className={`rounded-lg px-2.5 py-1 text-xs font-medium ring-1 ring-inset transition ${email === u.email ? 'bg-sky-400/15 text-sky-700 ring-sky-400/60 shadow-glow-cyan' : 'text-slate-600 ring-white/10 hover:text-slate-900 hover:ring-white/25'}`}
                >
                  {u.role}
                </button>
              ))}
            </div>
          </fieldset>
          <button type="submit" className="btn-primary w-full justify-center py-2.5" disabled={busy}>
            {busy ? 'Signing in…' : 'Sign in'}
          </button>
        </form>
      </div>
    </div>
  )
}
