import type { PriceHistory } from '../api/types'
import * as q from './quant'

export interface Prepared {
  dates: string[]
  value: number[]
  index: number[]
  returns: number[]
  indexReturns: number[]
  names: { ticker: string; name: string; sector: string; weight: number; prices: number[]; returns: number[] }[]
}

/** Turn the API's price table into filled series: the portfolio's value, the index, each holding. */
export function prepare(h: PriceHistory): Prepared {
  const filled = h.securities.map((s) => ({ s, prices: q.fillGaps(s.closes) }))
  const value = h.dates.map((_, i) => filled.reduce((a, f) => a + f.s.quantity * (Number.isFinite(f.prices[i]) ? f.prices[i] : 0), 0))
  const last = value[value.length - 1] || 1
  const names = filled
    .filter((f) => f.prices.every(Number.isFinite))
    .map((f) => ({
      ticker: f.s.ticker,
      name: f.s.name,
      sector: f.s.sector,
      weight: (f.s.quantity * f.prices[f.prices.length - 1]) / last,
      prices: f.prices,
      returns: q.simpleReturns(f.prices),
    }))
    .sort((a, b) => b.weight - a.weight)
  const index = q.fillGaps(h.index)
  return { dates: h.dates, value, index, returns: q.simpleReturns(value), indexReturns: q.simpleReturns(index), names }
}

