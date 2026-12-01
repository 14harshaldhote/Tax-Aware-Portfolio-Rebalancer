import { screen } from '@testing-library/react'
import TaxPage from '../pages/TaxPage'
import { mockApi, renderAt } from './helpers'

const zero = { carryInShortTerm: 0, carryInLongTerm: 0, dividends: 0, washSaleDeferred: 0, washSaleLostInIra: 0 }

const summary = {
  householdId: 1, household: 'demo@rebalancer.local', rateShortTerm: 0.37, rateLongTerm: 0.2,
  accounts: [{ id: 1, name: 'Core', accountType: 'TAXABLE' }, { id: 2, name: 'Retirement', accountType: 'IRA' }],
  years: [
    { ...zero, year: 2025, shortTerm: -10000, longTerm: 2000, netShortTerm: -8000, netLongTerm: 0, ordinaryIncomeOffset: 3000,
      carryForwardShortTerm: -5000, carryForwardLongTerm: 0, estimatedTax: -1110 },
    { ...zero, year: 2026, shortTerm: 1000, longTerm: 0, carryInShortTerm: -5000, netShortTerm: -4000, netLongTerm: 0,
      ordinaryIncomeOffset: 3000, carryForwardShortTerm: -1000, carryForwardLongTerm: 0, washSaleDeferred: 2000, estimatedTax: -1110 },
  ],
}

afterEach(() => vi.unstubAllGlobals())

it('shows netting, the income offset, the carryforward and wash sales across accounts', async () => {
  mockApi({
    '/tax-summary': summary,
    '/wash-sales': [{ id: 1, matchedAt: '', ticker: 'XOM', saleDate: '2026-01-02', lossPortfolioId: 1, replacementLotId: 9,
      replacementPortfolioId: 2, replacementBought: '2025-12-20', shares: 40, disallowedLoss: 2000, permanent: true }],
    '/corporate-actions': [{ id: 1, ticker: 'NVDA', kind: 'SPLIT', exDate: '2024-06-10', ratio: 10, cashPerShare: null,
      newTicker: null, basisAllocation: null, portfolios: 2 }],
  })
  renderAt('/p/1/taxes', '/p/:pid/taxes', <TaxPage />)

  expect(await screen.findByText('2026 estimated tax')).toBeInTheDocument()
  expect(screen.getByText('$1,000')).toBeInTheDocument()                 // carried forward into 2027
  expect(screen.getAllByText('-$5,000').length).toBeGreaterThanOrEqual(2) // 2025's carryforward, 2026's carry-in
  expect(await screen.findByText('lost (IRA)')).toBeInTheDocument()
  expect(screen.getByText(/Retirement, 2025-12-20/)).toBeInTheDocument()
  expect(await screen.findByText('10-for-1')).toBeInTheDocument()
})
