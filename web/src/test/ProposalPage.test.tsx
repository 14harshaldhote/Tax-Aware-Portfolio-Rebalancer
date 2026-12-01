import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { setSession } from '../api/auth'
import ProposalPage from '../pages/ProposalPage'
import { mockApi, renderAt } from './helpers'

const run = {
  id: 7, portfolioId: 1, kind: 'REBALANCE', status: 'COMPLETED', lambdaTax: 0.05, createdAt: '', completedAt: '', error: null,
  createdBy: 1, decidedBy: null, decidedAt: null,
  proposal: {
    portfolioId: 1, asOf: '2026-11-27', lambdaTax: 0.05, status: 'COMPLETED', trackingErrorBefore: 0.0213,
    trackingErrorAfter: 0.0132, estTaxCost: -5806, realizedShortTerm: -1000, realizedLongTerm: -20000,
    harvestedLosses: -21000, turnover: 0.16, cashAfter: 50,
    sells: [{ lotId: 11, securityId: 3, ticker: 'NVDA', shares: 100, price: 14, costBasis: 26, realizedGain: -1200, term: 'LT' }],
    buys: [{ securityId: 2, ticker: 'MSFT', shares: 3, price: 400, amount: 1200 }],
  },
}

beforeEach(() => setSession({ token: 't', refreshToken: null, userId: 3, email: 'approver', roles: ['APPROVER'] }))
const checks = {
  runId: 7, ready: true, checks: [
    { id: 'FOUR_EYES', label: 'A second person approves', passed: true, blocking: true, detail: 'Proposed by Maya Patel' },
    { id: 'BUDGET', label: 'Gains within the yearly budget', passed: false, blocking: false, detail: '$60,000 of $50,000 after these trades' },
  ],
}

afterEach(() => {
  vi.unstubAllGlobals()
  setSession(null)
})

it('shows before/after metrics and approves the proposal', async () => {
  const calls = mockApi({
    '/checks': checks,
    '/approve': { runId: 7, status: 'APPROVED', sells: 1, buys: 1, tradeIds: [1, 2], cashAfter: 50 },
    '/optimizations/7': run,
  })
  renderAt('/p/1/runs/7', '/p/:pid/runs/:runId', <ProposalPage />)

  expect(await screen.findByText('2.13% → 1.32%')).toBeInTheDocument()
  expect(screen.getByText('-$5,806')).toBeInTheDocument()
  expect(screen.getByText('these trades lower this year’s tax')).toBeInTheDocument()
  expect(await screen.findByText('Ready · 1 to note')).toBeInTheDocument()
  expect(screen.getByText('$60,000 of $50,000 after these trades')).toBeInTheDocument()

  await userEvent.click(screen.getByRole('button', { name: 'Approve and trade' }))
  expect(await screen.findByText(/Executed 1 sells and 1 buys/)).toBeInTheDocument()
  await waitFor(() => expect(calls.some((c) => c.url.endsWith('/approve') && c.method === 'POST')).toBe(true))
})

it('polls a queued proposal until the worker has solved it', async () => {
  let gets = 0
  vi.stubGlobal('fetch', vi.fn(async (url: string) => {
    if (url.endsWith('/checks')) {
      return new Response(JSON.stringify(checks), { status: 200, headers: { 'Content-Type': 'application/json' } })
    }
    gets += 1
    const body = gets < 2 ? { ...run, status: 'PENDING', proposal: null, completedAt: null } : run
    return new Response(JSON.stringify(body), { status: 200, headers: { 'Content-Type': 'application/json' } })
  }))
  renderAt('/p/1/runs/7', '/p/:pid/runs/:runId', <ProposalPage />)

  expect(await screen.findByText(/optimizer is working on this proposal/)).toBeInTheDocument()
  expect(screen.queryByRole('button', { name: 'Approve and trade' })).not.toBeInTheDocument()
  expect(await screen.findByRole('button', { name: 'Approve and trade' }, { timeout: 3000 })).toBeInTheDocument()
  expect(gets).toBeGreaterThanOrEqual(2)
})

it('hides approve for the person who made the proposal (four-eyes)', async () => {
  setSession({ token: 't', refreshToken: null, userId: 1, email: 'demo', roles: ['CLIENT', 'APPROVER'] })
  mockApi({ '/checks': checks, '/optimizations/7': run })
  renderAt('/p/1/runs/7', '/p/:pid/runs/:runId', <ProposalPage />)

  expect(await screen.findByText(/a different approver has to sign it off/)).toBeInTheDocument()
  expect(screen.queryByRole('button', { name: 'Approve and trade' })).not.toBeInTheDocument()
})
