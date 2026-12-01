import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { getSession, getToken, setSession, setToken } from '../api/auth'
import { api } from '../api/client'
import LoginPage from '../pages/LoginPage'
import { mockApi, renderAt } from './helpers'

afterEach(() => {
  vi.unstubAllGlobals()
  setToken(null)
})

it('signs in, stores the token and sends it on later calls', async () => {
  const calls = mockApi({ '/auth/login': { token: 'abc.def.ghi', tokenType: 'Bearer', expiresAt: '', refreshToken: 'r1', refreshExpiresAt: '', userId: 1, email: 'd', roles: ['CLIENT'] }, '/portfolios': [] })
  renderAt('/login', '/login', <LoginPage />)

  await userEvent.click(screen.getByRole('button', { name: 'Sign in' }))
  await waitFor(() => expect(getToken()).toBe('abc.def.ghi'))
  expect(calls[0]).toMatchObject({ method: 'POST' })

  await api.portfolios()
  const fetchMock = vi.mocked(fetch)
  const headers = fetchMock.mock.calls[1][1]?.headers as Record<string, string>
  expect(headers.Authorization).toBe('Bearer abc.def.ghi')
})

it('sends an Idempotency-Key on every POST, a fresh one each time', async () => {
  mockApi({ '/auth/login': { token: 't', roles: [] }, '/reject': { id: 1 } })
  await api.reject(1)
  await api.reject(1)
  const keys = vi.mocked(fetch).mock.calls.map((c) => (c[1]?.headers as Record<string, string>)['Idempotency-Key'])
  expect(keys[0]).toBeTruthy()
  expect(keys[1]).toBeTruthy()
  expect(keys[0]).not.toBe(keys[1])
})

it('refreshes an expired access token once and repeats the call with the same key', async () => {
  setSession({ token: 'old', refreshToken: 'r1', userId: 1, email: 'd', roles: ['CLIENT'] })
  const seen: { url: string; auth?: string; key?: string }[] = []
  vi.stubGlobal('fetch', vi.fn(async (url: string, init?: RequestInit) => {
    const h = (init?.headers ?? {}) as Record<string, string>
    seen.push({ url, auth: h.Authorization, key: h['Idempotency-Key'] })
    if (url.endsWith('/auth/refresh')) {
      return new Response(JSON.stringify({ token: 'new', refreshToken: 'r2', userId: 1, email: 'd', roles: ['CLIENT'] }), { status: 200 })
    }
    if (h.Authorization === 'Bearer old') return new Response('{}', { status: 401 })
    return new Response(JSON.stringify({ id: 1 }), { status: 200 })
  }))

  await api.reject(1)

  expect(seen.map((s) => s.url.split('/api/v1')[1])).toEqual(['/optimizations/1/reject', '/auth/refresh', '/optimizations/1/reject'])
  expect(seen[2].auth).toBe('Bearer new')
  expect(seen[2].key).toBe(seen[0].key)
  expect(getSession()?.refreshToken).toBe('r2')
})
