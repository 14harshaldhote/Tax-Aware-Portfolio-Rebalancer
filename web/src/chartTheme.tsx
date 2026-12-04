/**
 * Chart colours for the dark surface (#0b111a). The three series hues pass the dataviz palette
 * checks for dark mode (lightness band, chroma, colour-blind separation, contrast). The index /
 * benchmark is always the neutral grey, so "ours vs the market" reads the same on every chart.
 */
export const chart = {
  series1: '#00a9c8', // cyan: the portfolio, tax-aware, our strategy
  series2: '#9d70f5', // violet
  series3: '#d48806', // amber
  benchmark: '#7d8899', // the index / naive comparison
  gain: '#14b47f',
  loss: '#f0436d',
  grid: 'rgba(255,255,255,0.06)',
  axis: '#8794a8',
  surface: '#0b111a',
}

export const axisProps = {
  tick: { fill: chart.axis, fontSize: 11 },
  axisLine: false,
  tickLine: false,
} as const

export const tooltipProps = {
  contentStyle: {
    background: 'rgba(17,25,39,0.96)',
    border: '1px solid rgba(255,255,255,0.1)',
    borderRadius: 12,
    boxShadow: '0 12px 32px -8px rgba(0,0,0,0.7)',
    color: '#f1f5f9',
    fontSize: 12,
  },
  labelStyle: { color: '#a3aebf', marginBottom: 4 },
  itemStyle: { color: '#f1f5f9' },
  cursor: { stroke: 'rgba(255,255,255,0.2)', strokeWidth: 1 },
} as const

export const barCursor = { fill: 'rgba(255,255,255,0.04)' }

/** Legend labels in the text colour (the swatch carries the series colour, never the words). */
export const legendProps = {
  wrapperStyle: { fontSize: 12, paddingTop: 8 },
  formatter: (value: string) => <span style={{ color: '#a3aebf' }}>{value}</span>,
}
