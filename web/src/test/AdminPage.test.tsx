import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { setSession } from '../api/auth'
import AdminPage from '../pages/AdminPage'
import { mockApi, renderAt } from './helpers'

const user = (id: number, email: string, roles: string[], active = true) => ({
  id, email, fullName: email.split('@')[0], roles, active, lastLoginAt: active ? '2026-12-01T10:00:00Z' : null,
  createdAt: '2026-11-01T00:00:00Z', portfolios: 1, household: null,
})

beforeEach(() => setSession({ token: 't', refreshToken: null, userId: 1, email: 'admin', roles: ['ADMIN'] }))
afterEach(() => { vi.unstubAllGlobals(); setSession(null) })

it('lists users and roles, toggles a role, switches a sign-in off and verifies the audit chain', async () => {
  const calls = mockApi({
    '/admin/users/3/roles': user(3, 'viewer@rebalancer.local', ['VIEWER', 'APPROVER']),
    '/admin/users/3/active': user(3, 'viewer@rebalancer.local', ['VIEWER'], false),
    '/admin/users': [user(1, 'admin@rebalancer.local', ['ADMIN']), user(3, 'viewer@rebalancer.local', ['VIEWER'])],
    '/admin/roles': [
      { role: 'ADMIN', permissions: ['VIEW', 'TRADE', 'APPROVE', 'ADMINISTER'], description: 'Everything', users: 1 },
      { role: 'VIEWER', permissions: ['VIEW'], description: 'Read only', users: 1 },
    ],
    '/admin/audit/verify': { valid: true, checked: 120, firstBrokenId: null },
  })
  renderAt('/admin', '/admin', <AdminPage />)

  const group = await screen.findByRole('group', { name: 'Roles for viewer@rebalancer.local' })
  await userEvent.click(screen.getAllByRole('button', { name: /approver/i, pressed: false }).find((b) => group.contains(b))!)
  await waitFor(() => expect(calls.some((c) => c.url.endsWith('/admin/users/3/roles') && c.method === 'PUT')).toBe(true))

  await userEvent.click(screen.getByRole('switch', { name: 'Sign-in for viewer@rebalancer.local' }))
  await waitFor(() => expect(calls.some((c) => c.url.endsWith('/admin/users/3/active') && c.method === 'PUT')).toBe(true))

  await userEvent.click(screen.getByRole('button', { name: 'Verify' }))
  await waitFor(() => expect(calls.some((c) => c.url.endsWith('/admin/audit/verify'))).toBe(true))

  await userEvent.type(screen.getByRole('textbox', { name: 'Search users' }), 'viewer')
  expect(screen.queryByRole('group', { name: 'Roles for admin@rebalancer.local' })).not.toBeInTheDocument()
})
