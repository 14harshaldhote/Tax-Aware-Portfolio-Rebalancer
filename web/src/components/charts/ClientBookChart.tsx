import { Bar, BarChart, CartesianGrid, Legend, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import type { Client } from '../../api/types'
import { axisProps, barCursor, chart, tooltipProps, legendProps } from '../../chartTheme'
import { money, moneyCompact } from '../../format'

/** Each client's value split into what they paid and the gain on top: the gain is the tax problem. */
export default function ClientBookChart({ clients }: { clients: Client[] }) {
  const data = clients.map((c) => ({
    name: c.name,
    'Cost basis': Math.max(0, c.costBasis),
    'Unrealised gain': Math.max(0, c.unrealizedGain),
  }))
  return (
    <ResponsiveContainer width="100%" height="100%">
      <BarChart data={data} layout="vertical" margin={{ top: 0, right: 12, bottom: 0, left: 0 }} barCategoryGap="28%">
        <CartesianGrid stroke={chart.grid} horizontal={false} />
        <XAxis type="number" {...axisProps} tickFormatter={(v: number) => moneyCompact(v)} />
        <YAxis type="category" dataKey="name" {...axisProps} width={128} />
        <Tooltip {...tooltipProps} cursor={barCursor} formatter={(v: number) => money(v)} />
        <Legend iconType="circle" iconSize={8} {...legendProps} />
        <Bar dataKey="Cost basis" stackId="v" fill={chart.series2} isAnimationActive={false} stroke={chart.surface} strokeWidth={2} />
        <Bar dataKey="Unrealised gain" stackId="v" fill={chart.gain} radius={[0, 4, 4, 0]} isAnimationActive={false} stroke={chart.surface} strokeWidth={2} />
      </BarChart>
    </ResponsiveContainer>
  )
}
