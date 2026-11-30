import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { getToken, setToken } from '../api/auth'
import { api } from '../api/client'
import LoginPage from '../pages/LoginPage'
import { mockApi, renderAt } from './helpers'

afterEach(() => {
  vi.unstubAllGlobals()
  setToken(null)
})

it('signs in, stores the token and sends it on later calls', async () => {
  const calls = mockApi({ '/auth/login': { token: 'abc.def.ghi', tokenType: 'Bearer', expiresAt: '', email: 'd', role: 'USER' }, '/portfolios': [] })
  renderAt('/login', '/login', <LoginPage />)

  await userEvent.click(screen.getByRole('button', { name: 'Sign in' }))
  await waitFor(() => expect(getToken()).toBe('abc.def.ghi'))
  expect(calls[0]).toMatchObject({ method: 'POST' })

  await api.portfolios()
  const fetchMock = vi.mocked(fetch)
  const headers = fetchMock.mock.calls[1][1]?.headers as Record<string, string>
  expect(headers.Authorization).toBe('Bearer abc.def.ghi')
})
