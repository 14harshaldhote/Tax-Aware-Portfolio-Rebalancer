const usd0 = new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD', maximumFractionDigits: 0 })
const usd2 = new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD' })

export const money = (v: number) => usd0.format(v)
export const money2 = (v: number) => usd2.format(v)
export const pct = (v: number, digits = 2) => `${(v * 100).toFixed(digits)}%`
export const signedMoney = (v: number) => (v > 0 ? '+' : '') + usd0.format(v)
export const shares = (v: number) => v.toLocaleString('en-US', { maximumFractionDigits: 4 })

/** Green for gains/savings, red for losses/costs. `invert` for tax, where negative is good. */
export const tone = (v: number, invert = false) => {
  const good = invert ? v < 0 : v > 0
  if (v === 0) return 'text-slate-600'
  return good ? 'text-emerald-700' : 'text-rose-600'
}
