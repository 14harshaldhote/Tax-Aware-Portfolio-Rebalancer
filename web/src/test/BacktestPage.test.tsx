import { screen } from '@testing-library/react'
import BacktestPage from '../pages/BacktestPage'
import { mockApi, renderAt } from './helpers'

const strategy = (name: string, taxesPaid: number, liquidationTax: number) => ({
  name, finalValue: 1_150_000, taxesPaid, afterTaxValue: 1_150_000 - taxesPaid, liquidationTax,
  afterTaxLiquidated: 1_150_000 - taxesPaid - liquidationTax, totalReturn: 0.15, trackingError: 0.02,
  turnover: 1.5, trades: 300, harvestedLosses: -40_000,
  years: [{ year: 2025, realizedShortTerm: -10_000, realizedLongTerm: 0, tax: -3_700 }],
})

const backtest = {
  portfolioId: 1, start: '2024-11-14', end: '2026-11-27', years: 2.03, rebalances: 25, lambdaTax: 1,
  benchmarkReturn: 0.137, naive: strategy('naive', 28_660, 5_909), taxAware: strategy('tax_aware', -59_860, 77_437),
  pretaxDifference: 0.0296, taxAlpha: 0.0435, taxAlphaLiquidated: 0.0084, assumption: 'Tax settled yearly.',
  series: [
    { date: '2024-11-14', naive: 1_000_000, taxAware: 1_000_000 },
    { date: '2026-11-27', naive: 1_137_000, taxAware: 1_197_000 },
  ],
}

afterEach(() => vi.unstubAllGlobals())

it('shows tax alpha before and after liquidation, and the yearly tax', async () => {
  const calls = mockApi({ '/backtest': backtest })
  renderAt('/p/1/backtest', '/p/:pid/backtest', <BacktestPage />)

  expect(await screen.findByText('4.35% / yr')).toBeInTheDocument()
  expect(screen.getByText('0.84% / yr')).toBeInTheDocument()
  expect(screen.getByText('+$28,660')).toBeInTheDocument()
  expect(screen.getByText('-$59,860')).toBeInTheDocument()
  expect(screen.getByText('Tax settled yearly.')).toBeInTheDocument()
  expect(calls[0].url).toContain('/portfolios/1/backtest?lambda=1')
})
