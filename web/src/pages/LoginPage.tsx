import { useState } from 'react'
import type { FormEvent } from 'react'
import { useNavigate } from 'react-router-dom'
import { api, toSession } from '../api/client'
import { setSession } from '../api/auth'
import { ErrorBox } from '../components/ui'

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
    <div className="flex min-h-screen items-center justify-center px-4">
      <form onSubmit={submit} className="card w-full max-w-sm space-y-4">
        <div>
          <h1 className="text-lg font-semibold text-indigo-700">Tax-Aware Rebalancer</h1>
          <p className="text-sm text-slate-500">Sign in. The demo account is filled in.</p>
        </div>
        <label className="block text-sm font-medium">
          Email
          <input
            type="email"
            autoComplete="username"
            value={email}
            onChange={(e) => setEmail(e.target.value)}
            className="mt-1 block w-full rounded-lg border border-slate-300 px-3 py-1.5"
          />
        </label>
        <label className="block text-sm font-medium">
          Password
          <input
            type="password"
            autoComplete="current-password"
            value={password}
            onChange={(e) => setPassword(e.target.value)}
            className="mt-1 block w-full rounded-lg border border-slate-300 px-3 py-1.5"
          />
        </label>
        {error && <ErrorBox message={error} />}
        <fieldset className="space-y-1">
          <legend className="text-xs font-medium text-slate-500">Demo users (password demo1234)</legend>
          <div className="flex flex-wrap gap-1.5">
            {DEMO_USERS.map((u) => (
              <button
                key={u.email}
                type="button"
                title={u.hint}
                aria-pressed={email === u.email}
                onClick={() => { setEmail(u.email); setPassword('demo1234') }}
                className={`rounded-full border px-2.5 py-0.5 text-xs ${email === u.email ? 'border-indigo-500 bg-indigo-50 text-indigo-700' : 'border-slate-300 text-slate-600 hover:bg-slate-50'}`}
              >
                {u.role}
              </button>
            ))}
          </div>
        </fieldset>
        <button type="submit" className="btn-primary w-full justify-center" disabled={busy}>
          {busy ? 'Signing in…' : 'Sign in'}
        </button>
      </form>
    </div>
  )
}
