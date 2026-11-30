import { money, pct, signedMoney, tone } from '../format'

describe('format', () => {
  it('formats money and percentages', () => {
    expect(money(1234567.8)).toBe('$1,234,568')
    expect(pct(0.02131)).toBe('2.13%')
    expect(signedMoney(500)).toBe('+$500')
    expect(signedMoney(-500)).toBe('-$500')
  })

  it('treats negative tax as good when inverted', () => {
    expect(tone(-100, true)).toContain('emerald')
    expect(tone(-100)).toContain('rose')
  })
})
