import { screen } from '@testing-library/react'
import HarvestPage from '../pages/HarvestPage'
import { mockApi, renderAt } from './helpers'

const scan = {
  portfolioId: 1, asOf: '2026-11-27', thresholdPct: 0.05, totalHarvestableLoss: -20000, totalTaxSaved: 4100,
  opportunities: [
    { securityId: 3, ticker: 'NVDA', sector: 'Information Technology', price: 14, totalLoss: -20000, taxSaved: 4100,
      washSaleBlocked: false, washSaleReason: null,
      lots: [{ lotId: 1, acquiredOn: '2025-02-24', openQty: 10, costBasis: 26, loss: -20000, lossPct: -0.46, term: 'LT', taxSaved: 4100 }],
      replacements: [{ securityId: 2, ticker: 'MSFT', correlation: 0.54 }] },
    { securityId: 43, ticker: 'COP', sector: 'Energy', price: 90, totalLoss: -500, taxSaved: 185,
      washSaleBlocked: true, washSaleReason: 'COP was bought on 2026-11-16', lots: [], replacements: [] },
  ],
}

afterEach(() => vi.unstubAllGlobals())

it('lists opportunities, totals and wash-sale status', async () => {
  mockApi({ 'harvest-opportunities': scan, restrictions: [{ securityId: 9, ticker: 'AMD', until: '2026-12-20', reason: 'WASH_SALE' }] })
  renderAt('/p/1/harvest', '/p/:pid/harvest', <HarvestPage />)

  expect(await screen.findByText('NVDA')).toBeInTheDocument()
  expect(screen.getByText('$4,100', { selector: 'div' })).toBeInTheDocument()
  expect(screen.getByText('Blocked')).toBeInTheDocument()
  expect(screen.getByText('MSFT 0.54')).toBeInTheDocument()
  expect(await screen.findByText('AMD until 2026-12-20')).toBeInTheDocument()
})
