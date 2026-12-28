/**
 * Quant maths for the charts page, all computed in the browser from one price response.
 * Pure functions on plain arrays, so every chart's numbers are unit-tested without a DOM.
 */

export const TRADING_DAYS = 252

/** Fill gaps forward (a holiday for one name), and backward at the very start. */
export function fillGaps(closes: (number | null)[]): number[] {
  const out: number[] = new Array(closes.length)
  let last: number | null = null
  for (let i = 0; i < closes.length; i++) {
    const c = closes[i]
    if (c != null && Number.isFinite(c) && c > 0) last = c
    out[i] = last ?? NaN
  }
  const first = out.find((v) => Number.isFinite(v))
  for (let i = 0; i < out.length && !Number.isFinite(out[i]); i++) out[i] = first ?? NaN
  return out
}

/** Daily log returns: ln(p[t] / p[t-1]). One shorter than the input. */
export function logReturns(prices: number[]): number[] {
  const out: number[] = []
  for (let i = 1; i < prices.length; i++) out.push(Math.log(prices[i] / prices[i - 1]))
  return out
}

/** Daily simple returns: p[t] / p[t-1] - 1. */
export function simpleReturns(prices: number[]): number[] {
  const out: number[] = []
  for (let i = 1; i < prices.length; i++) out.push(prices[i] / prices[i - 1] - 1)
  return out
}

export const mean = (xs: number[]) => (xs.length ? xs.reduce((a, b) => a + b, 0) / xs.length : NaN)

/** Sample standard deviation (n - 1). */
export function stdev(xs: number[]): number {
  if (xs.length < 2) return NaN
  const m = mean(xs)
  return Math.sqrt(xs.reduce((a, x) => a + (x - m) ** 2, 0) / (xs.length - 1))
}

export function covariance(a: number[], b: number[]): number {
  const n = Math.min(a.length, b.length)
  if (n < 2) return NaN
  const ma = mean(a.slice(0, n))
  const mb = mean(b.slice(0, n))
  let s = 0
  for (let i = 0; i < n; i++) s += (a[i] - ma) * (b[i] - mb)
  return s / (n - 1)
}

export function correlation(a: number[], b: number[]): number {
  const n = Math.min(a.length, b.length)
  return covariance(a, b) / (stdev(a.slice(0, n)) * stdev(b.slice(0, n)))
}

/** Pairwise correlation of each series with every other one. */
export function correlationMatrix(series: number[][]): number[][] {
  return series.map((a, i) => series.map((b, j) => (i === j ? 1 : correlation(a, b))))
}

/** Annualised volatility of daily returns. */
export const annualVol = (returns: number[]) => stdev(returns) * Math.sqrt(TRADING_DAYS)

/** Annualised (geometric) return from a price series. */
export function annualReturn(prices: number[]): number {
  if (prices.length < 2) return NaN
  const years = (prices.length - 1) / TRADING_DAYS
  return (prices[prices.length - 1] / prices[0]) ** (1 / years) - 1
}

/** Rolling annualised volatility over `window` daily returns; NaN until the window fills. */
export function rollingVol(returns: number[], window: number): number[] {
  const out: number[] = new Array(returns.length).fill(NaN)
  let s = 0
  let s2 = 0
  for (let i = 0; i < returns.length; i++) {
    s += returns[i]
    s2 += returns[i] ** 2
    if (i >= window) {
      s -= returns[i - window]
      s2 -= returns[i - window] ** 2
    }
    if (i >= window - 1) {
      const m = s / window
      const v = Math.max(0, (s2 - window * m * m) / (window - 1))
      out[i] = Math.sqrt(v * TRADING_DAYS)
    }
  }
  return out
}

/** Simple moving average; NaN until the window fills. */
export function sma(xs: number[], window: number): number[] {
  const out: number[] = new Array(xs.length).fill(NaN)
  let s = 0
  for (let i = 0; i < xs.length; i++) {
    s += xs[i]
    if (i >= window) s -= xs[i - window]
    if (i >= window - 1) out[i] = s / window
  }
  return out
}

/** Bollinger bands: SMA plus and minus k standard deviations of price over the window. */
export function bollinger(xs: number[], window = 20, k = 2): { mid: number[]; upper: number[]; lower: number[] } {
  const mid = sma(xs, window)
  const upper: number[] = new Array(xs.length).fill(NaN)
  const lower: number[] = new Array(xs.length).fill(NaN)
  for (let i = window - 1; i < xs.length; i++) {
    const sd = stdev(xs.slice(i - window + 1, i + 1))
    upper[i] = mid[i] + k * sd
    lower[i] = mid[i] - k * sd
  }
  return { mid, upper, lower }
}

/** Fall from the running peak, as a fraction (0 at a new high, -0.3 for 30% below it). */
export function drawdown(prices: number[]): number[] {
  let peak = -Infinity
  return prices.map((p) => {
    peak = Math.max(peak, p)
    return p / peak - 1
  })
}

export const maxDrawdown = (prices: number[]) => Math.min(...drawdown(prices))

/** Least-squares beta and alpha (per day) of an asset's returns on the market's. */
export function beta(asset: number[], market: number[]): { beta: number; alpha: number; r2: number } {
  const b = covariance(asset, market) / covariance(market, market)
  const alpha = mean(asset) - b * mean(market)
  const r = correlation(asset, market)
  return { beta: b, alpha, r2: r * r }
}

/** Sharpe ratio of daily returns, annualised, against a yearly risk-free rate. */
export function sharpe(returns: number[], riskFree = 0.04): number {
  const daily = riskFree / TRADING_DAYS
  return ((mean(returns) - daily) / stdev(returns)) * Math.sqrt(TRADING_DAYS)
}

/** Historical value at risk and expected shortfall at a confidence level (losses as negative returns). */
export function valueAtRisk(returns: number[], level = 0.95): { var: number; cvar: number } {
  const sorted = [...returns].sort((a, b) => a - b)
  const idx = Math.max(0, Math.floor((1 - level) * sorted.length) - 1)
  const tail = sorted.slice(0, idx + 1)
  return { var: sorted[idx], cvar: mean(tail) }
}

export interface Bar {
  date: string
  open: number
  high: number
  low: number
  close: number
}

/** Weekly bars from daily closes: open is the week's first close, close its last, high and low its extremes. */
export function weeklyBars(dates: string[], closes: number[]): Bar[] {
  const bars: Bar[] = []
  let key = ''
  for (let i = 0; i < dates.length; i++) {
    const k = isoWeek(dates[i])
    const c = closes[i]
    if (!Number.isFinite(c)) continue
    if (k !== key) {
      bars.push({ date: dates[i], open: c, high: c, low: c, close: c })
      key = k
    } else {
      const b = bars[bars.length - 1]
      b.high = Math.max(b.high, c)
      b.low = Math.min(b.low, c)
      b.close = c
    }
  }
  return bars
}

function isoWeek(iso: string): string {
  const d = new Date(`${iso}T00:00:00Z`)
  const day = (d.getUTCDay() + 6) % 7 // Monday = 0
  d.setUTCDate(d.getUTCDate() - day)
  return d.toISOString().slice(0, 10)
}

/** Month-by-month returns as a year x month grid (null where the month is not in the data). */
export function monthlyReturns(dates: string[], prices: number[]): { years: number[]; grid: (number | null)[][] } {
  const ends = new Map<string, number>()
  for (let i = 0; i < dates.length; i++) ends.set(dates[i].slice(0, 7), prices[i])
  const keys = [...ends.keys()].sort()
  const years = [...new Set(keys.map((k) => Number(k.slice(0, 4))))]
  const grid = years.map(() => new Array<number | null>(12).fill(null))
  for (let i = 1; i < keys.length; i++) {
    const r = ends.get(keys[i])! / ends.get(keys[i - 1])! - 1
    const y = years.indexOf(Number(keys[i].slice(0, 4)))
    grid[y][Number(keys[i].slice(5, 7)) - 1] = r
  }
  return { years, grid }
}

/** A small, fast, seeded generator (mulberry32), so simulated charts are the same on every load. */
export function rng(seed: number): () => number {
  let a = seed >>> 0
  return () => {
    a = (a + 0x6d2b79f5) >>> 0
    let t = a
    t = Math.imul(t ^ (t >>> 15), t | 1)
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61)
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296
  }
}

/**
 * Bootstrap Monte Carlo: resample real daily returns with replacement to make `paths` futures of
 * `days` steps, then report the given percentiles of value at each step (start = 1).
 */
export function monteCarloFan(returns: number[], days: number, paths: number, percentiles: number[], seed = 7) {
  const rand = rng(seed)
  const values: Float64Array[] = Array.from({ length: days + 1 }, () => new Float64Array(paths))
  for (let p = 0; p < paths; p++) {
    let v = 1
    values[0][p] = v
    for (let d = 1; d <= days; d++) {
      v *= 1 + returns[Math.floor(rand() * returns.length)]
      values[d][p] = v
    }
  }
  return percentiles.map((q) => values.map((col) => quantileSorted(Float64Array.from(col).sort(), q)))
}

function quantileSorted(sorted: ArrayLike<number>, q: number): number {
  const pos = (sorted.length - 1) * q
  const lo = Math.floor(pos)
  const hi = Math.ceil(pos)
  return sorted[lo] + (sorted[hi] - sorted[lo]) * (pos - lo)
}

/**
 * Random long-only portfolios over the given assets: annual return, volatility and Sharpe for
 * each, from the assets' mean returns and covariance. The cloud's upper-left edge is the
 * efficient frontier.
 */
export function randomPortfolios(returns: number[][], count: number, seed = 11, riskFree = 0.04) {
  const n = returns.length
  const mu = returns.map((r) => mean(r) * TRADING_DAYS)
  const cov = returns.map((a) => returns.map((b) => covariance(a, b) * TRADING_DAYS))
  const rand = rng(seed)
  const out: { ret: number; vol: number; sharpe: number; weights: number[] }[] = []
  for (let k = 0; k < count; k++) {
    // Exponential draws normalised to 1 are a uniform sample of the weight simplex.
    const raw = Array.from({ length: n }, () => -Math.log(1 - rand()))
    const sum = raw.reduce((a, b) => a + b, 0)
    const w = raw.map((x) => x / sum)
    let ret = 0
    let variance = 0
    for (let i = 0; i < n; i++) {
      ret += w[i] * mu[i]
      for (let j = 0; j < n; j++) variance += w[i] * w[j] * cov[i][j]
    }
    const vol = Math.sqrt(Math.max(variance, 0))
    out.push({ ret, vol, sharpe: (ret - riskFree) / vol, weights: w })
  }
  return out
}

/** Bin values into `bins` equal-width buckets. */
export function histogram(xs: number[], bins: number): { x0: number; x1: number; count: number }[] {
  const lo = Math.min(...xs)
  const hi = Math.max(...xs)
  const width = (hi - lo) / bins || 1
  const out = Array.from({ length: bins }, (_, i) => ({ x0: lo + i * width, x1: lo + (i + 1) * width, count: 0 }))
  for (const x of xs) out[Math.min(bins - 1, Math.floor((x - lo) / width))].count++
  return out
}

/** The normal density with the sample's mean and deviation, for overlaying on a histogram. */
export const normalPdf = (x: number, m: number, sd: number) =>
  Math.exp(-0.5 * ((x - m) / sd) ** 2) / (sd * Math.sqrt(2 * Math.PI))

/** Skewness and excess kurtosis: how far daily returns are from a bell curve. */
export function moments(xs: number[]): { skew: number; kurtosis: number } {
  const m = mean(xs)
  const sd = Math.sqrt(xs.reduce((a, x) => a + (x - m) ** 2, 0) / xs.length)
  const skew = xs.reduce((a, x) => a + ((x - m) / sd) ** 3, 0) / xs.length
  const kurtosis = xs.reduce((a, x) => a + ((x - m) / sd) ** 4, 0) / xs.length - 3
  return { skew, kurtosis }
}
