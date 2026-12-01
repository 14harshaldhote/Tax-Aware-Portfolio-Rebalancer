import { Area, AreaChart, CartesianGrid, Legend, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import type { HistoryPoint } from '../../api/types'
import { axisProps, chart, tooltipProps, legendProps } from '../../chartTheme'
import { money, moneyCompact } from '../../format'

/** Today's holdings against the same amount in the index: cyan area for us, grey dashed line for the market. */
export default function PerformanceChart({ data }: { data: HistoryPoint[] }) {
  return (
    <ResponsiveContainer width="100%" height="100%">
      <AreaChart data={data} margin={{ top: 8, right: 8, bottom: 0, left: 0 }}>
        <defs>
          <linearGradient id="perf-fill" x1="0" y1="0" x2="0" y2="1">
            <stop offset="0%" stopColor={chart.series1} stopOpacity={0.35} />
            <stop offset="100%" stopColor={chart.series1} stopOpacity={0} />
          </linearGradient>
          <filter id="perf-glow" x="-5%" y="-20%" width="110%" height="140%">
            <feGaussianBlur stdDeviation="3" result="b" />
            <feMerge><feMergeNode in="b" /><feMergeNode in="SourceGraphic" /></feMerge>
          </filter>
        </defs>
        <CartesianGrid stroke={chart.grid} vertical={false} />
        <XAxis dataKey="date" {...axisProps} minTickGap={48} tickFormatter={(d: string) => d.slice(5)} />
        <YAxis {...axisProps} width={64} domain={['auto', 'auto']} tickFormatter={(v: number) => moneyCompact(v)} />
        <Tooltip {...tooltipProps} formatter={(v: number) => money(v)} />
        <Legend iconType="plainline" {...legendProps} />
        <Area name="Index" type="monotone" dataKey="index" stroke={chart.benchmark} strokeDasharray="4 4" strokeWidth={1.5}
          fill="transparent" dot={false} isAnimationActive={false} />
        <Area name="Portfolio" type="monotone" dataKey="holdings" stroke={chart.series1} strokeWidth={2} fill="url(#perf-fill)"
          dot={false} filter="url(#perf-glow)" isAnimationActive={false} activeDot={{ r: 4, stroke: chart.surface, strokeWidth: 2 }} />
      </AreaChart>
    </ResponsiveContainer>
  )
}
