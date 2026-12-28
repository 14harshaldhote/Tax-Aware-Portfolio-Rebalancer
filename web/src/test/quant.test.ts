import { describe, expect, it } from 'vitest'
import * as q from '../quant/quant'
import { prepare } from '../quant/series'

describe('quant maths', () => {
  it('fills gaps forward, and backward at the start', () => {
    expect(q.fillGaps([null, 2, null, 4, 0])).toEqual([2, 2, 2, 4, 4])
  })

  it('computes returns, mean and sample deviation', () => {
    expect(q.simpleReturns([100, 110, 99])).toEqual([0.10000000000000009, -0.09999999999999998])
    expect(q.logReturns([1, Math.E])[0]).toBeCloseTo(1)
    expect(q.stdev([2, 4, 4, 4, 5, 5, 7, 9])).toBeCloseTo(2.138, 3)
  })

  it('gives correlation 1 for a scaled copy and -1 for a mirror', () => {
    const a = [0.01, -0.02, 0.03, 0.005, -0.01]
    expect(q.correlation(a, a.map((x) => x * 3))).toBeCloseTo(1)
    expect(q.correlation(a, a.map((x) => -x))).toBeCloseTo(-1)
    const m = q.correlationMatrix([a, a])
    expect(m[0][0]).toBe(1)
    expect(m[0][1]).toBeCloseTo(1)
  })

  it('finds beta 2 for an asset that moves twice the market', () => {
    const mkt = [0.01, -0.02, 0.015, -0.005, 0.02, -0.01]
    const b = q.beta(mkt.map((x) => 2 * x + 0.001), mkt)
    expect(b.beta).toBeCloseTo(2)
    expect(b.alpha).toBeCloseTo(0.001)
    expect(b.r2).toBeCloseTo(1)
  })

  it('annualises return over 252 trading days', () => {
    const prices = Array.from({ length: 253 }, (_, i) => 100 * 1.1 ** (i / 252))
    expect(q.annualReturn(prices)).toBeCloseTo(0.1)
  })

  it('matches a direct calculation for rolling volatility', () => {
    const r = [0.01, -0.01, 0.02, 0.0, -0.03, 0.01, 0.02]
    const rv = q.rollingVol(r, 3)
    expect(Number.isNaN(rv[1])).toBe(true)
    expect(rv[4]).toBeCloseTo(q.stdev(r.slice(2, 5)) * Math.sqrt(252))
    expect(rv[6]).toBeCloseTo(q.stdev(r.slice(4, 7)) * Math.sqrt(252))
  })

  it('measures drawdown from the running peak', () => {
    expect(q.drawdown([100, 120, 90, 130])).toEqual([0, 0, -0.25, 0])
    expect(q.maxDrawdown([100, 120, 90, 130])).toBe(-0.25)
  })

  it('puts the Bollinger mid line on the moving average', () => {
    const xs = [1, 2, 3, 4, 5, 6]
    const bb = q.bollinger(xs, 3, 2)
    expect(bb.mid[2]).toBe(2)
    expect(bb.upper[5] - bb.mid[5]).toBeCloseTo(2 * q.stdev([4, 5, 6]))
  })

  it('takes VaR from the tail and expected shortfall as its average', () => {
    const r = Array.from({ length: 100 }, (_, i) => (i - 50) / 1000)
    const v = q.valueAtRisk(r, 0.95)
    expect(v.var).toBeCloseTo(-0.046)
    expect(v.cvar).toBeLessThan(v.var)
  })

  it('builds weekly bars with open, high, low and close', () => {
    const dates = ['2026-01-05', '2026-01-06', '2026-01-07', '2026-01-12', '2026-01-13']
    const bars = q.weeklyBars(dates, [10, 12, 11, 9, 8])
    expect(bars).toEqual([
      { date: '2026-01-05', open: 10, high: 12, low: 10, close: 11 },
      { date: '2026-01-12', open: 9, high: 9, low: 8, close: 8 },
    ])
  })

  it('puts monthly returns on a year by month grid', () => {
    const { years, grid } = q.monthlyReturns(['2025-12-31', '2026-01-30', '2026-02-27'], [100, 110, 99])
    expect(years).toEqual([2025, 2026])
    expect(grid[1][0]).toBeCloseTo(0.1)
    expect(grid[1][1]).toBeCloseTo(-0.1)
    expect(grid[0][11]).toBeNull()
  })

  it('makes the same Monte Carlo fan for the same seed, with ordered percentiles', () => {
    const r = [0.01, -0.01, 0.02, -0.015, 0.005]
    const a = q.monteCarloFan(r, 20, 200, [0.05, 0.5, 0.95])
    const b = q.monteCarloFan(r, 20, 200, [0.05, 0.5, 0.95])
    expect(a).toEqual(b)
    expect(a[0][0]).toBe(1)
    expect(a[0][20]).toBeLessThanOrEqual(a[1][20])
    expect(a[1][20]).toBeLessThanOrEqual(a[2][20])
  })

  it('draws random portfolios whose weights add to 1 and stay inside the assets', () => {
    const r1 = [0.01, -0.01, 0.02, 0.0, 0.01]
    const r2 = [0.0, 0.01, -0.01, 0.02, -0.005]
    const pts = q.randomPortfolios([r1, r2], 50)
    for (const p of pts) {
      expect(p.weights.reduce((a, w) => a + w, 0)).toBeCloseTo(1)
      expect(p.vol).toBeGreaterThanOrEqual(0)
    }
  })

  it('bins every value into the histogram', () => {
    const h = q.histogram([0, 0.1, 0.2, 0.3, 1], 4)
    expect(h.reduce((a, b) => a + b.count, 0)).toBe(5)
    expect(h[3].count).toBe(1)
  })

  it('reports zero skew for a symmetric sample', () => {
    expect(q.moments([-2, -1, 0, 1, 2]).skew).toBeCloseTo(0)
  })
})

describe('prepare', () => {
  it('values the account from quantities and fills holidays', () => {
    const p = prepare({
      portfolioId: 1,
      dates: ['2026-01-02', '2026-01-05', '2026-01-06'],
      index: [100, null, 102],
      securities: [
        { securityId: 1, ticker: 'AAA', name: 'A', sector: 'Tech', quantity: 2, closes: [10, 11, null] },
        { securityId: 2, ticker: 'BBB', name: 'B', sector: 'Energy', quantity: 1, closes: [50, 50, 55] },
      ],
    })
    expect(p.value).toEqual([70, 72, 77])
    expect(p.index).toEqual([100, 100, 102])
    expect(p.names[0].ticker).toBe('BBB')
    expect(p.names.reduce((a, n) => a + n.weight, 0)).toBeCloseTo(1)
  })
})
