import { fireEvent, render, screen } from '@testing-library/react'
import { CharityCard, RebalanceCheckCard } from '../components/Analytics'
import { mockApi } from './helpers'

afterEach(() => vi.unstubAllGlobals())

it('explains why a rebalance is worth doing', async () => {
  mockApi({
    '/rebalance-check': { portfolioId: 1, asOf: '2026-11-27', shouldRebalance: true,
      reasons: ['AAPL is 1.20% off its benchmark weight (limit 1.00%)'], trackingError: 0.012, maxDrift: 0.012,
      maxDriftTicker: 'AAPL', harvestableLoss: -2500, cashWeight: 0.01 },
  })
  render(<RebalanceCheckCard pid={1} />)
  expect(await screen.findByText('worth a look')).toBeInTheDocument()
  expect(screen.getByText(/AAPL is 1.20% off/)).toBeInTheDocument()
})

it('plans a gift of appreciated lots only when asked', async () => {
  const calls = mockApi({
    '/charity': { portfolioId: 1, asOf: '2026-11-27', target: 10000, donatedValue: 10000, taxAvoided: 1600,
      lots: [{ lotId: 7, securityId: 3, ticker: 'NVDA', acquiredOn: '2020-03-02', shares: 20, marketValue: 10000,
        unrealizedGain: 8000, taxAvoided: 1600 }], note: 'Give these lots in kind instead of cash.' },
  })
  render(<CharityCard pid={1} />)
  expect(calls).toHaveLength(0)
  fireEvent.submit(screen.getByText('Plan the gift').closest('form')!)
  expect(await screen.findByText('NVDA')).toBeInTheDocument()
  expect(screen.getAllByText('$1,600')).toHaveLength(2)          // the headline and the lot row
  expect(calls[0].url).toContain('/charity?amount=10000')
})
