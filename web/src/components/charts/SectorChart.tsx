import { Bar, BarChart, CartesianGrid, Legend, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import type { SectorAttribution } from '../../api/types'
import { axisProps, barCursor, chart, tooltipProps, legendProps } from '../../chartTheme'
import { pct } from '../../format'

const SHORT: Record<string, string> = {
  'Information Technology': 'Tech', 'Communication Services': 'Comm.', 'Consumer Discretionary': 'Cons. disc.',
  'Consumer Staples': 'Staples', 'Health Care': 'Health', Financials: 'Financials', Industrials: 'Industrials',
  Energy: 'Energy', Utilities: 'Utilities', Materials: 'Materials', 'Real Estate': 'Real estate',
}

/** Sector weights, portfolio next to index, largest index sector first. */
export default function SectorChart({ sectors }: { sectors: SectorAttribution[] }) {
  const data = [...sectors]
    .sort((a, b) => b.benchmarkWeight - a.benchmarkWeight)
    .map((s) => ({ sector: SHORT[s.sector] ?? s.sector, full: s.sector, Portfolio: s.portfolioWeight, Index: s.benchmarkWeight }))
  return (
    <ResponsiveContainer width="100%" height="100%">
      <BarChart data={data} layout="vertical" margin={{ top: 0, right: 8, bottom: 0, left: 0 }} barGap={2} barCategoryGap="22%">
        <CartesianGrid stroke={chart.grid} horizontal={false} />
        <XAxis type="number" {...axisProps} tickFormatter={(v: number) => pct(v, 0)} />
        <YAxis type="category" dataKey="sector" {...axisProps} width={78} />
        <Tooltip {...tooltipProps} cursor={barCursor} formatter={(v: number) => pct(v, 1)}
          labelFormatter={(_l, p) => (p?.[0]?.payload as { full?: string } | undefined)?.full ?? ''} />
        <Legend iconType="circle" iconSize={8} {...legendProps} />
        <Bar dataKey="Portfolio" fill={chart.series1} radius={[0, 4, 4, 0]} isAnimationActive={false} />
        <Bar dataKey="Index" fill={chart.benchmark} fillOpacity={0.55} radius={[0, 4, 4, 0]} isAnimationActive={false} />
      </BarChart>
    </ResponsiveContainer>
  )
}
