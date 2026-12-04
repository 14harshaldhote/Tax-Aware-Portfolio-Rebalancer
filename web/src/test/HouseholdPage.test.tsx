import { screen } from '@testing-library/react'
import HouseholdPage from '../pages/HouseholdPage'
import { attention, check, hart, ytd } from './fixtures'
import { mockApi, renderAt } from './helpers'

const summary = {
  householdId: 1, household: 'Hart Family', rateShortTerm: 0.37, rateLongTerm: 0.2,
  accounts: [{ id: 1, name: 'Core direct index', accountType: 'TAXABLE' }, { id: 2, name: 'Legacy concentrated', accountType: 'TAXABLE' }],
  years: [{ year: 2026, shortTerm: -3044, longTerm: 294_478, carryInShortTerm: 0, carryInLongTerm: 0, netShortTerm: 0,
    netLongTerm: 291_434, ordinaryIncomeOffset: 0, carryForwardShortTerm: 0, carryForwardLongTerm: 0, dividends: 0,
    washSaleDeferred: 4919, washSaleLostInIra: 0, estimatedTax: 58_287 }],
}

afterEach(() => vi.unstubAllGlobals())

it('puts all of a household’s accounts, its tax year and its wash sales on one page', async () => {
  let n = 0
  mockApi({
    '/clients/1': hart,
    '/attention': attention,
    '/rebalance-check': check(1, 0.0348),
    '/tax-summary': summary,
    '/wash-sales': [{ id: 1, matchedAt: '', ticker: 'SLB', saleDate: '2026-11-30', lossPortfolioId: 1, replacementLotId: 9,
      replacementPortfolioId: 2, replacementBought: '2026-11-30', shares: 10, disallowedLoss: 71, permanent: false }],
  })
  // Answer tax-ytd per account: the first has room in its budget, the second is past it.
  const base = globalThis.fetch as unknown as (u: string, i?: RequestInit) => Promise<Response>
  vi.stubGlobal('fetch', vi.fn(async (url: string, init?: RequestInit) => {
    if (url.includes('/tax-ytd')) {
      n += 1
      const body = url.includes('/portfolios/2/') ? ytd({ estimatedTaxSaved: 0, netGains: 295_680, gainBudget: 150_000, budgetUsed: 1.97 }) : ytd()
      return new Response(JSON.stringify(body), { status: 200, headers: { 'Content-Type': 'application/json' } })
    }
    return base(url, init)
  }))
  renderAt('/clients/1', '/clients/:householdId', <HouseholdPage />)

  expect(await screen.findByRole('heading', { name: /Hart Family/ })).toBeInTheDocument()
  expect(screen.getByText('$2,000,000')).toBeInTheDocument()
  expect(await screen.findByText('Tax year 2026, household')).toBeInTheDocument()
  expect(screen.getAllByText('+$58,287').length).toBe(2) // headline tile and the tax-year table
  expect(screen.getByText('Deferred by wash sales')).toBeInTheDocument()
  expect(await screen.findByText(/^\$295\.68K \/ \$150/)).toBeInTheDocument()
  expect(screen.getAllByRole('meter', { name: 'Gains budget used' })).toHaveLength(2)
  expect(screen.getAllByText('3.48%').length).toBeGreaterThan(0)
  expect(screen.getByText('SLB')).toBeInTheDocument()
  expect(screen.getByText('Core direct index → Legacy concentrated')).toBeInTheDocument()
  // Only this household's items: Chen's tracking error isn't listed.
  expect(screen.getByText('Gains budget exceeded')).toBeInTheDocument()
  expect(screen.queryByText('Founder shares')).not.toBeInTheDocument()
  expect(n).toBe(2)
})
