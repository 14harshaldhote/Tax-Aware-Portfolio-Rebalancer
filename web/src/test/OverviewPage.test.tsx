import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { setSession } from '../api/auth'
import OverviewPage from '../pages/OverviewPage'
import { check, ytd } from './fixtures'
import { mockApi, renderAt } from './helpers'

const portfolio = {
  id: 1, name: 'Core direct index', lotMethod: 'HIFO', asOf: '2026-11-30', cash: 23_328, marketValue: 1_551_280,
  totalValue: 1_574_608, costBasis: 978_507, unrealizedGain: 572_773, openLots: 159, taxRateShortTerm: 0.37,
  taxRateLongTerm: 0.2, harvestThreshold: 0.05, accountNumber: '••••6789',
}
const holding = (securityId: number, ticker: string, unrealizedGain: number) => ({
  securityId, ticker, name: ticker + ' Inc', sector: 'Tech', quantity: 10, price: 100, marketValue: 1000, weight: 0.05,
  benchmarkWeight: 0.04, activeWeight: 0.01, costBasis: 1000 - unrealizedGain, unrealizedGain, lots: 2,
})

beforeEach(() => setSession({ token: 't', refreshToken: null, userId: 2, email: 'advisor', roles: ['ADVISOR'] }))
afterEach(() => { vi.unstubAllGlobals(); setSession(null) })

it('shows value, this year’s tax savings and the gains budget, and lets an advisor change the budget', async () => {
  const calls = mockApi({
    '/flags': { portfolioId: 1, asOf: '2026-11-30', flags: [] },
    '/gain-budget': ytd({ gainBudget: 20_000, budgetUsed: 0.9, netGains: 18_000 }),
    '/tax-ytd': ytd(),
    '/holdings': [holding(1, 'AAPL', 300), holding(2, 'XOM', -120)],
    '/lots': [{ lotId: 9, securityId: 1, ticker: 'AAPL', acquiredOn: '2024-01-02', daysHeld: 700, term: 'LT', openQty: 10,
      costBasisPerShare: 70, price: 100, unrealizedGain: 300, unrealizedGainPct: 0.43 }],
    '/risk': { portfolioId: 1, asOf: '2026-11-30', trackingError: 0.0134, portfolioVolatility: 0.2, benchmarkVolatility: 0.19,
      namesHeld: 50, cashWeight: 0.015 },
    '/history': [{ date: '2025-11-30', holdings: 100, index: 100 }, { date: '2026-11-30', holdings: 101, index: 102 }],
    '/attribution': { portfolioId: 1, start: '2026-10-30', end: '2026-11-30', portfolioReturn: 0.01, benchmarkReturn: 0.02,
      activeReturn: -0.01, sectors: [], assumption: '' },
    '/rebalance-check': check(1, 0.0134),
    '/portfolios/1': portfolio,
  })
  renderAt('/p/1/overview', '/p/:pid/overview', <OverviewPage />)

  expect(await screen.findByText('Tax savings, 2026')).toBeInTheDocument()
  expect(screen.getByText('$1,436')).toBeInTheDocument()
  expect(screen.getByText('0.28% of the account')).toBeInTheDocument()
  expect(screen.getByText('29 lot sales this year')).toBeInTheDocument()
  expect(screen.getByText('0% · within budget')).toBeInTheDocument()
  expect(await screen.findByText('within 1.50% target')).toBeInTheDocument()
  expect(await screen.findByText('AAPL Inc')).toBeInTheDocument()

  await userEvent.click(screen.getByText('AAPL Inc'))
  expect(await screen.findByText('#9')).toBeInTheDocument()

  await userEvent.click(screen.getByRole('button', { name: 'Edit' }))
  const input = screen.getByRole('spinbutton', { name: 'Yearly gains budget in dollars' })
  await userEvent.clear(input)
  await userEvent.type(input, '20000')
  await userEvent.click(screen.getByRole('button', { name: 'Save' }))
  await waitFor(() => expect(calls.some((c) => c.url.endsWith('/gain-budget') && c.method === 'PUT')).toBe(true))
})

it('says when no gains budget is set', async () => {
  mockApi({
    '/flags': { portfolioId: 1, asOf: '2026-11-30', flags: [] },
    '/tax-ytd': ytd({ gainBudget: null, budgetUsed: null, netGains: 5000 }), '/holdings': [], '/history': [],
    '/risk': { trackingError: 0.02 }, '/attribution': { sectors: [] }, '/rebalance-check': check(1, 0.02), '/portfolios/1': portfolio,
  })
  renderAt('/p/1/overview', '/p/:pid/overview', <OverviewPage />)
  expect(await screen.findByText(/No limit set · \$5,000 net gains realised/)).toBeInTheDocument()
  expect(screen.getByRole('button', { name: 'Set budget' })).toBeInTheDocument()
})
