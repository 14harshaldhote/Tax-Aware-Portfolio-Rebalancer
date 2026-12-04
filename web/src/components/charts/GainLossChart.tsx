import { Bar, BarChart, Cell, ReferenceLine, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { axisProps, barCursor, chart, tooltipProps } from '../../chartTheme'
import { moneyCompact, signedMoney } from '../../format'

/** Biggest unrealised gains and losses: green to the right of zero, red to the left. */
export default function GainLossChart({ rows }: { rows: { label: string; value: number }[] }) {
  return (
    <ResponsiveContainer width="100%" height="100%">
      <BarChart data={rows} layout="vertical" margin={{ top: 0, right: 12, bottom: 0, left: 0 }} barCategoryGap="24%">
        <XAxis type="number" {...axisProps} tickFormatter={(v: number) => moneyCompact(v)} />
        <YAxis type="category" dataKey="label" {...axisProps} width={52} />
        <ReferenceLine x={0} stroke="rgba(255,255,255,0.2)" />
        <Tooltip {...tooltipProps} cursor={barCursor} formatter={(v: number) => [signedMoney(v), 'Unrealised']} />
        <Bar dataKey="value" radius={4} isAnimationActive={false}>
          {rows.map((r) => <Cell key={r.label} fill={r.value >= 0 ? chart.gain : chart.loss} />)}
        </Bar>
      </BarChart>
    </ResponsiveContainer>
  )
}
