import { describe, expect, it } from 'vitest'
import { labelSparse } from '../components/frontier'

describe('labelSparse', () => {
  it('keeps the first label and blanks points crowded onto the last labelled one', () => {
    const out = labelSparse([
      { te: 0.1, tax: 100_000, label: 'a' },
      { te: 0.11, tax: 99_000, label: 'b' },
      { te: 1.5, tax: 40_000, label: 'c' },
      { te: 3.5, tax: 0, label: 'd' },
      { te: 3.5, tax: 0, label: 'e' },
    ])
    expect(out.map((p) => p.label)).toEqual(['a', '', 'c', 'd', ''])
  })
})
