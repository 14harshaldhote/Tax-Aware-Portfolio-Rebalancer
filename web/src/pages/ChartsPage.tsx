import { useMemo, useState, type ReactNode } from 'react'
import { useParams } from 'react-router-dom'
import type { Data } from 'plotly.js'
import { api } from '../api/client'
import { useAsync } from '../api/useAsync'
import { chart } from '../chartTheme'
import { ErrorBox, Loading, Segmented } from '../components/ui'
import Plot from '../quant/Plot'
import { diverging, sequential } from '../quant/theme'
import * as q from '../quant/quant'
import { prepare, type Prepared } from '../quant/series'

const pct = (x: number, d = 1) => (Number.isFinite(x) ? `${(x * 100).toFixed(d)}%` : 'n/a')
const num = (x: number, d = 2) => (Number.isFinite(x) ? x.toFixed(d) : 'n/a')

/** A glass card whose chart sits in a darker well, with one line saying what the chart answers. */
function ChartCard({ title, question, children, wide = false, id }: {
  title: string
  question: string
  children: ReactNode
  wide?: boolean
  id?: string
}) {
  return (
    <section className={`card ${wide ? 'xl:col-span-2' : ''}`} aria-labelledby={id}>
      <h2 id={id} className="card-title">{title}</h2>
      <p className="mt-1 text-xs text-slate-500">{question}</p>
      <div className="well mt-3">{children}</div>
    </section>
  )
}

function Tile({ label, value, hint }: { label: string; value: string; hint: string }) {
  return (
    <div className="card py-4">
      <div className="eyebrow">{label}</div>
      <div className="mt-1.5 text-[22px] font-semibold tabular-nums tracking-tight text-slate-900">{value}</div>
      <div className="mt-1 text-xs text-slate-500">{hint}</div>
    </div>
  )
}

const RANGES = [
  { value: 252, label: '1Y' },
  { value: 504, label: '2Y' },
  { value: 756, label: '3Y' },
]

export default function ChartsPage() {
  const pid = Number(useParams().pid)
  const { data, error, reload } = useAsync(() => api.prices(pid, 1830), [pid])
  const [days, setDays] = useState(756)

  const all = useMemo(() => (data ? prepare(data) : null), [data])
  const p = useMemo(() => {
    if (!all) return null
    const n = Math.min(days + 1, all.dates.length)
    const cut = all.dates.length - n
    const value = all.value.slice(cut)
    const index = all.index.slice(cut)
    return {
      dates: all.dates.slice(cut),
      value,
      index,
      returns: q.simpleReturns(value),
      indexReturns: q.simpleReturns(index),
      names: all.names.map((s) => ({ ...s, prices: s.prices.slice(cut), returns: q.simpleReturns(s.prices.slice(cut)) })),
    }
  }, [all, days])

  if (error) return <ErrorBox message={error} onRetry={reload} />
  if (!p) return <Loading />
  if (p.dates.length < 60 || p.names.length < 3) return <div className="card">Not enough price history to draw the charts yet. Run the seed job.</div>

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-end justify-between gap-4">
        <div>
          <h1 className="text-2xl font-semibold tracking-tight text-slate-900">Charts</h1>
          <p className="mt-1 text-sm text-slate-500">
            Risk, return and behaviour of this account from {p.dates[0]} to {p.dates[p.dates.length - 1]}, worked out from daily closes.
          </p>
        </div>
        <Segmented label="Time range" value={days} options={RANGES} onChange={setDays} />
      </div>
      <Charts p={p} />
    </div>
  )
}

function Charts({ p }: { p: Prepared }) {
  const s = useMemo(() => {
    const b = q.beta(p.returns, p.indexReturns)
    const v = q.valueAtRisk(p.returns, 0.95)
    return {
      ret: q.annualReturn(p.value),
      idxRet: q.annualReturn(p.index),
      vol: q.annualVol(p.returns),
      sharpe: q.sharpe(p.returns),
      mdd: q.maxDrawdown(p.value),
      beta: b.beta,
      r2: b.r2,
      var95: v.var,
      cvar95: v.cvar,
      ...q.moments(p.returns),
    }
  }, [p])

  return (
    <>
      <div className="grid grid-cols-2 gap-4 md:grid-cols-4">
        <Tile label="Annual return" value={pct(s.ret)} hint={`index ${pct(s.idxRet)}`} />
        <Tile label="Volatility" value={pct(s.vol)} hint="yearly, from daily moves" />
        <Tile label="Sharpe ratio" value={num(s.sharpe)} hint="return per unit of risk, 4% cash rate" />
        <Tile label="Worst fall" value={pct(s.mdd)} hint="peak to trough" />
        <Tile label="Beta" value={num(s.beta)} hint={`moves ${num(s.beta)}x the index, R² ${num(s.r2)}`} />
        <Tile label="1-day VaR, 95%" value={pct(s.var95, 2)} hint="a worse day comes 1 in 20" />
        <Tile label="Expected shortfall" value={pct(s.cvar95, 2)} hint="average of those worst days" />
        <Tile label="Fat tails" value={num(s.kurtosis, 1)} hint={`excess kurtosis; skew ${num(s.skew)}`} />
      </div>

      <div className="grid grid-cols-1 gap-6 xl:grid-cols-2">
        <GrowthChart p={p} />
        <DrawdownChart p={p} />
        <CandleChart p={p} />
        <DistributionChart p={p} var95={s.var95} />
        <RollingVolChart p={p} />
        <RollingBetaChart p={p} />
        <MonthlyHeatmap p={p} />
        <CorrelationHeatmap p={p} />
        <RiskReturnBubbles p={p} />
        <MonteCarloFan p={p} />
        <HoldingsTreemap p={p} />
        <SectorWaterfall p={p} />
        <SectorViolins p={p} />
        <SectorPolar p={p} />
      </div>

      <div>
        <h2 className="mt-4 text-lg font-semibold tracking-tight text-slate-900">In three dimensions</h2>
        <p className="mt-1 text-sm text-slate-500">Drag to turn, scroll to zoom. Each one has a flat chart above that shows the same numbers.</p>
      </div>
      <div className="grid grid-cols-1 gap-6 xl:grid-cols-2">
        <FrontierCloud3d p={p} />
        <RiskSpace3d p={p} />
        <VolSurface3d p={p} />
      </div>
    </>
  )
}

const rebase = (xs: number[]) => xs.map((x) => (x / xs[0]) * 100)

function GrowthChart({ p }: { p: Prepared }) {
  const [log, setLog] = useState(false)
  const data = useMemo<Data[]>(() => [
    { x: p.dates, y: rebase(p.index), name: 'Index', type: 'scatter', mode: 'lines', line: { color: chart.benchmark, width: 1.5, dash: 'dot' }, hovertemplate: '%{y:.1f}' },
    { x: p.dates, y: rebase(p.value), name: 'Portfolio', type: 'scatter', mode: 'lines', line: { color: chart.series1, width: 2 }, hovertemplate: '%{y:.1f}' },
  ], [p])
  const layout = useMemo(() => ({ yaxis: { type: log ? 'log' as const : 'linear' as const, ticksuffix: '' }, margin: { t: 28 } }), [log])
  return (
    <ChartCard title="Growth of 100" question="Did the account keep up with its index? Both lines start at 100." wide id="growth">
      <div className="mb-2 flex justify-end">
        <Segmented label="Scale" value={log ? 'log' : 'lin'} options={[{ value: 'lin', label: 'Linear' }, { value: 'log', label: 'Log' }]} onChange={(v) => setLog(v === 'log')} />
      </div>
      <Plot data={data} layout={layout} height={320} label="Line chart of the portfolio and its index, both rebased to 100" />
    </ChartCard>
  )
}

function DrawdownChart({ p }: { p: Prepared }) {
  const data = useMemo<Data[]>(() => [
    { x: p.dates, y: q.drawdown(p.index), name: 'Index', type: 'scatter', mode: 'lines', line: { color: chart.benchmark, width: 1.5, dash: 'dot' }, hovertemplate: '%{y:.1%}' },
    { x: p.dates, y: q.drawdown(p.value), name: 'Portfolio', type: 'scatter', mode: 'lines', fill: 'tozeroy', fillcolor: 'rgba(240,67,109,0.16)', line: { color: chart.loss, width: 2 }, hovertemplate: '%{y:.1%}' },
  ], [p])
  return (
    <ChartCard title="Drawdown" question="How far below its last high was the account on each day?" id="drawdown">
      <Plot data={data} layout={{ yaxis: { tickformat: '.0%' }, margin: { t: 28 } }} height={280} label="Area chart of the fall from the running peak" />
    </ChartCard>
  )
}

function CandleChart({ p }: { p: Prepared }) {
  const [ticker, setTicker] = useState(p.names[0].ticker)
  const sec = p.names.find((n) => n.ticker === ticker) ?? p.names[0]
  const data = useMemo<Data[]>(() => {
    const bars = q.weeklyBars(p.dates, sec.prices)
    const closes = bars.map((b) => b.close)
    const bb = q.bollinger(closes, 20, 2)
    const x = bars.map((b) => b.date)
    return [
      { x, y: bb.upper, name: 'Upper band', type: 'scatter', mode: 'lines', line: { color: 'rgba(157,112,245,0.6)', width: 1 }, hoverinfo: 'skip' },
      { x, y: bb.lower, name: 'Lower band', type: 'scatter', mode: 'lines', line: { color: 'rgba(157,112,245,0.6)', width: 1 }, fill: 'tonexty', fillcolor: 'rgba(157,112,245,0.08)', hoverinfo: 'skip' },
      { x, y: bb.mid, name: '20-week average', type: 'scatter', mode: 'lines', line: { color: chart.series2, width: 1.5 } },
      {
        x, open: bars.map((b) => b.open), high: bars.map((b) => b.high), low: bars.map((b) => b.low), close: closes,
        type: 'candlestick', name: ticker,
        increasing: { line: { color: chart.gain, width: 1.5 }, fillcolor: 'rgba(0,0,0,0)' },
        decreasing: { line: { color: chart.loss, width: 1 }, fillcolor: chart.loss },
      } as Data,
    ]
  }, [p, sec, ticker])
  return (
    <ChartCard title="Weekly candles with Bollinger bands" question="How did one holding trade week by week, and when did it break out of its usual range? Up weeks are hollow green, down weeks solid red." id="candles">
      <div className="mb-2 flex justify-end">
        <label className="flex items-center gap-2 text-xs text-slate-500">
          Holding
          <select className="input py-1 text-xs" value={ticker} onChange={(e) => setTicker(e.target.value)}>
            {p.names.slice(0, 25).map((n) => <option key={n.ticker} value={n.ticker}>{n.ticker} · {n.name}</option>)}
          </select>
        </label>
      </div>
      <Plot data={data} layout={{ xaxis: { rangeslider: { visible: false } }, hovermode: 'x', margin: { t: 28 } }} height={300} label={`Weekly candlestick chart of ${ticker} with Bollinger bands`} />
    </ChartCard>
  )
}

function DistributionChart({ p, var95 }: { p: Prepared; var95: number }) {
  const data = useMemo<Data[]>(() => {
    const m = q.mean(p.returns)
    const sd = q.stdev(p.returns)
    const bins = q.histogram(p.returns, 50)
    const width = bins[0].x1 - bins[0].x0
    const xs = bins.map((b) => (b.x0 + b.x1) / 2)
    return [
      { x: xs, y: bins.map((b) => b.count), type: 'bar', name: 'Days', marker: { color: bins.map((b) => (b.x1 <= var95 ? chart.loss : chart.series1)) }, hovertemplate: '%{x:.2%}: %{y} days<extra></extra>' },
      { x: xs, y: xs.map((x) => q.normalPdf(x, m, sd) * p.returns.length * width), type: 'scatter', mode: 'lines', name: 'Bell curve', line: { color: chart.benchmark, width: 1.5, dash: 'dot' }, hoverinfo: 'skip' },
    ]
  }, [p, var95])
  return (
    <ChartCard title="Daily returns" question="How often does a big day happen? Red bars are the worst 5% of days, beyond the 95% VaR." id="dist">
      <Plot data={data} layout={{ bargap: 0.08, xaxis: { tickformat: '.1%' }, hovermode: 'closest', margin: { t: 28 } }} height={280} label="Histogram of daily returns with a fitted bell curve" />
    </ChartCard>
  )
}

function RollingVolChart({ p }: { p: Prepared }) {
  const data = useMemo<Data[]>(() => {
    const x = p.dates.slice(1)
    return [
      { x, y: q.rollingVol(p.indexReturns, 63), name: 'Index', type: 'scatter', mode: 'lines', line: { color: chart.benchmark, width: 1.5, dash: 'dot' }, hovertemplate: '%{y:.1%}' },
      { x, y: q.rollingVol(p.returns, 63), name: 'Portfolio', type: 'scatter', mode: 'lines', line: { color: chart.series1, width: 2 }, hovertemplate: '%{y:.1%}' },
    ]
  }, [p])
  return (
    <ChartCard title="Rolling volatility, 3 months" question="Is the account calmer or wilder than usual right now?" id="rvol">
      <Plot data={data} layout={{ yaxis: { tickformat: '.0%' }, margin: { t: 28 } }} height={260} label="Line chart of 63-day rolling volatility" />
    </ChartCard>
  )
}

function RollingBetaChart({ p }: { p: Prepared }) {
  const data = useMemo<Data[]>(() => {
    const w = 126
    const y: number[] = p.returns.map((_, i) => (i < w - 1 ? NaN : q.beta(p.returns.slice(i - w + 1, i + 1), p.indexReturns.slice(i - w + 1, i + 1)).beta))
    return [
      { x: p.dates.slice(1), y: y.map(() => 1), name: 'Same as index', type: 'scatter', mode: 'lines', line: { color: chart.benchmark, width: 1, dash: 'dot' }, hoverinfo: 'skip' },
      { x: p.dates.slice(1), y, name: 'Beta', type: 'scatter', mode: 'lines', line: { color: chart.series2, width: 2 }, hovertemplate: '%{y:.2f}' },
    ]
  }, [p])
  return (
    <ChartCard title="Rolling beta, 6 months" question="How strongly has the account followed the index lately? 1 means move for move." id="rbeta">
      <Plot data={data} layout={{ margin: { t: 28 } }} height={260} label="Line chart of 126-day rolling beta against the index" />
    </ChartCard>
  )
}

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec']

function MonthlyHeatmap({ p }: { p: Prepared }) {
  const data = useMemo<Data[]>(() => {
    const { years, grid } = q.monthlyReturns(p.dates, p.value)
    const lim = Math.max(0.01, ...grid.flat().filter((v): v is number => v != null).map(Math.abs))
    return [{
      z: grid, x: MONTHS, y: years.map(String), type: 'heatmap', colorscale: diverging, zmin: -lim, zmax: lim, zmid: 0,
      xgap: 2, ygap: 2, hoverongaps: false,
      text: grid.map((r) => r.map((v) => (v == null ? '' : `${(v * 100).toFixed(1)}%`))), texttemplate: '%{text}', textfont: { size: 10, color: '#f1f5f9' },
      hovertemplate: '%{x} %{y}: %{text}<extra></extra>', colorbar: { tickformat: '.0%', thickness: 10, outlinewidth: 0, tickfont: { color: chart.axis } },
    } as unknown as Data]
  }, [p])
  return (
    <ChartCard title="Month by month" question="Which months were good and which were bad? Blue is up, red is down." id="monthly">
      <Plot data={data} layout={{ yaxis: { autorange: 'reversed', type: 'category' }, hovermode: 'closest' }} height={260} label="Heatmap of monthly returns by year" />
    </ChartCard>
  )
}

function CorrelationHeatmap({ p }: { p: Prepared }) {
  const data = useMemo<Data[]>(() => {
    const top = p.names.slice(0, 15)
    const m = q.correlationMatrix(top.map((n) => n.returns))
    const t = top.map((n) => n.ticker)
    return [{
      z: m, x: t, y: t, type: 'heatmap', colorscale: diverging, zmin: -1, zmax: 1, zmid: 0, xgap: 1, ygap: 1,
      hovertemplate: '%{y} and %{x}: %{z:.2f}<extra></extra>', colorbar: { thickness: 10, outlinewidth: 0, tickfont: { color: chart.axis } },
    } as Data]
  }, [p])
  return (
    <ChartCard title="Correlation of the 15 largest holdings" question="Which holdings move together? Pairs that move together give less protection." id="corr">
      <Plot data={data} layout={{ yaxis: { autorange: 'reversed' }, hovermode: 'closest' }} height={340} label="Heatmap of pairwise correlations between the 15 largest holdings" />
    </ChartCard>
  )
}

function RiskReturnBubbles({ p }: { p: Prepared }) {
  const data = useMemo<Data[]>(() => {
    const pts = p.names.map((n) => ({ n, vol: q.annualVol(n.returns), ret: q.annualReturn(n.prices) }))
    const top = new Set(p.names.slice(0, 8).map((n) => n.ticker))
    return [
      {
        x: pts.map((d) => d.vol), y: pts.map((d) => d.ret), type: 'scatter', mode: 'text+markers' as never, name: 'Holdings',
        text: pts.map((d) => (top.has(d.n.ticker) ? d.n.ticker : '')), textposition: 'top center', textfont: { color: '#c2cad7', size: 10 },
        customdata: pts.map((d) => [d.n.ticker, d.n.weight]),
        marker: { size: pts.map((d) => 8 + Math.sqrt(d.n.weight) * 70), color: 'rgba(0,169,200,0.45)', line: { color: chart.series1, width: 1.5 } },
        hovertemplate: '%{customdata[0]}: return %{y:.1%}, volatility %{x:.1%}, weight %{customdata[1]:.1%}<extra></extra>',
      },
      {
        x: [q.annualVol(p.returns)], y: [q.annualReturn(p.value)], type: 'scatter', mode: 'text+markers' as never, name: 'Whole account',
        text: ['Account'], textposition: 'bottom center', textfont: { color: '#f1f5f9', size: 11 },
        marker: { size: 16, color: chart.series3, symbol: 'diamond', line: { color: '#0b111a', width: 2 } },
        hovertemplate: 'Whole account: return %{y:.1%}, volatility %{x:.1%}<extra></extra>',
      },
    ]
  }, [p])
  return (
    <ChartCard title="Risk and return of each holding" question="Up and to the left is better. Bubble size is the holding's weight; the diamond is the whole account." id="bubbles">
      <Plot data={data} layout={{ xaxis: { tickformat: '.0%', title: { text: 'Volatility' } }, yaxis: { tickformat: '.0%', title: { text: 'Annual return' } }, hovermode: 'closest', margin: { t: 28 } }} height={340} label="Bubble chart of each holding's volatility against its return" />
    </ChartCard>
  )
}

function MonteCarloFan({ p }: { p: Prepared }) {
  const data = useMemo<Data[]>(() => {
    const steps = 252
    const [p5, p25, p50, p75, p95] = q.monteCarloFan(p.returns, steps, 2000, [0.05, 0.25, 0.5, 0.75, 0.95])
    const now = p.value[p.value.length - 1]
    const x = Array.from({ length: steps + 1 }, (_, i) => i)
    const v = (a: number[]) => a.map((r) => r * now)
    const band = (lo: number[], hi: number[], name: string, a: number): Data[] => [
      { x, y: v(lo), type: 'scatter', mode: 'lines', line: { width: 0 }, showlegend: false, hoverinfo: 'skip' },
      { x, y: v(hi), type: 'scatter', mode: 'lines', line: { width: 0 }, fill: 'tonexty', fillcolor: `rgba(0,169,200,${a})`, name, hoverinfo: 'skip' },
    ]
    return [
      ...band(p5, p95, '90 in 100 paths', 0.14),
      ...band(p25, p75, 'Middle half', 0.28),
      { x, y: v(p50), type: 'scatter', mode: 'lines', name: 'Median', line: { color: chart.series1, width: 2 }, hovertemplate: 'Day %{x}: $%{y:,.0f}<extra>median</extra>' },
    ]
  }, [p])
  return (
    <ChartCard title="Next 12 months, 2,000 simulated paths" question="A range of outcomes drawn from the account's own past days, not a forecast. The shaded areas hold the middle half and 90% of paths." id="mc">
      <Plot data={data} layout={{ xaxis: { title: { text: 'Trading days from today' } }, yaxis: { tickprefix: '$', tickformat: ',.3s' }, hovermode: 'x', margin: { t: 28 } }} height={300} label="Fan chart of simulated account values over the next year" />
    </ChartCard>
  )
}

function HoldingsTreemap({ p }: { p: Prepared }) {
  const data = useMemo<Data[]>(() => {
    const sectors = [...new Set(p.names.map((n) => n.sector))]
    const rets = p.names.map((n) => n.prices[n.prices.length - 1] / n.prices[0] - 1)
    const lim = Math.max(0.05, ...rets.map(Math.abs))
    return [{
      type: 'treemap', branchvalues: 'total',
      labels: [...sectors, ...p.names.map((n) => n.ticker)],
      parents: [...sectors.map(() => ''), ...p.names.map((n) => n.sector)],
      values: [...sectors.map((s) => p.names.filter((n) => n.sector === s).reduce((a, n) => a + n.weight, 0)), ...p.names.map((n) => n.weight)],
      marker: { colors: [...sectors.map(() => 0), ...rets], colorscale: diverging, cmid: 0, cmin: -lim, cmax: lim, line: { color: '#0b111a', width: 2 } },
      customdata: [...sectors.map(() => NaN), ...rets],
      texttemplate: '<b>%{label}</b><br>%{value:.1%}', textfont: { color: '#f1f5f9' },
      hovertemplate: '%{label}: weight %{value:.1%}<extra></extra>', tiling: { pad: 2 },
    } as Data]
  }, [p])
  return (
    <ChartCard title="What the account holds" question="Box size is weight, grouped by sector; colour is each holding's change over the range. Click a sector to zoom in." id="treemap">
      <Plot data={data} layout={{ margin: { t: 0, l: 0, r: 0, b: 0 } }} height={340} label="Treemap of holdings by sector and weight" />
    </ChartCard>
  )
}

function SectorWaterfall({ p }: { p: Prepared }) {
  const data = useMemo<Data[]>(() => {
    const start = p.value[0]
    const bySector = new Map<string, number>()
    for (const n of p.names) {
      const qty = (n.weight * p.value[p.value.length - 1]) / n.prices[n.prices.length - 1]
      bySector.set(n.sector, (bySector.get(n.sector) ?? 0) + (qty * (n.prices[n.prices.length - 1] - n.prices[0])) / start)
    }
    const rows = [...bySector.entries()].sort((a, b) => b[1] - a[1])
    return [{
      type: 'waterfall', orientation: 'v',
      x: [...rows.map((r) => r[0]), 'Total'], y: [...rows.map((r) => r[1]), 0],
      measure: [...rows.map(() => 'relative'), 'total'],
      increasing: { marker: { color: '#338ced' } }, decreasing: { marker: { color: '#eb6263' } }, totals: { marker: { color: chart.benchmark } },
      connector: { line: { color: 'rgba(255,255,255,0.15)', width: 1 } },
      hovertemplate: '%{x}: %{y:+.1%}<extra></extra>',
    } as Data]
  }, [p])
  return (
    <ChartCard title="Where the return came from" question="Each sector's share of the account's gain or loss over the range, adding up to the total." id="waterfall">
      <Plot data={data} layout={{ yaxis: { tickformat: '.0%' }, hovermode: 'closest', showlegend: false }} height={300} label="Waterfall chart of return contribution by sector" />
    </ChartCard>
  )
}

function SectorViolins({ p }: { p: Prepared }) {
  const data = useMemo<Data[]>(() => {
    const sectors = [...new Set(p.names.map((n) => n.sector))]
    return sectors.map((sec) => ({
      type: 'violin', name: sec, y: p.names.filter((n) => n.sector === sec).flatMap((n) => n.returns),
      line: { color: chart.series1, width: 1 }, fillcolor: 'rgba(0,169,200,0.25)', meanline: { visible: true, color: '#f1f5f9' },
      points: false, spanmode: 'hard', showlegend: false, hoverinfo: 'y',
    } as Data))
  }, [p])
  return (
    <ChartCard title="How bumpy each sector is" question="The spread of daily returns for the holdings in each sector. Wider and taller shapes mean bigger swings." id="violins">
      <Plot data={data} layout={{ yaxis: { tickformat: '.0%', range: [-0.08, 0.08] }, hovermode: 'closest' }} height={300} label="Violin plot of daily returns by sector" />
    </ChartCard>
  )
}

function SectorPolar({ p }: { p: Prepared }) {
  const data = useMemo<Data[]>(() => {
    const bySector = new Map<string, { w: number; vol: number }>()
    for (const n of p.names) {
      const e = bySector.get(n.sector) ?? { w: 0, vol: 0 }
      e.w += n.weight
      e.vol += n.weight * q.annualVol(n.returns)
      bySector.set(n.sector, e)
    }
    const rows = [...bySector.entries()].sort((a, b) => b[1].w - a[1].w)
    return [{
      type: 'barpolar', r: rows.map((r) => r[1].w), theta: rows.map((r) => r[0]),
      marker: { color: rows.map((r) => r[1].vol / r[1].w), colorscale: sequential, line: { color: '#0b111a', width: 2 }, colorbar: { title: { text: 'Volatility', font: { color: chart.axis } }, tickformat: '.0%', thickness: 10, outlinewidth: 0, tickfont: { color: chart.axis } } },
      hovertemplate: '%{theta}: weight %{r:.1%}<extra></extra>',
    } as Data]
  }, [p])
  return (
    <ChartCard title="Sector wheel" question="Petal length is the sector's weight; lighter petals are the more volatile sectors." id="polar">
      <Plot
        data={data}
        layout={{ polar: { bgcolor: 'rgba(0,0,0,0)', radialaxis: { tickformat: '.0%', gridcolor: chart.grid, tickfont: { color: chart.axis } }, angularaxis: { gridcolor: chart.grid, tickfont: { color: '#a3aebf', size: 10 } } }, hovermode: 'closest', margin: { t: 24, b: 24 } }}
        height={320}
        label="Polar bar chart of sector weights shaded by volatility"
      />
    </ChartCard>
  )
}

/* ---- 3D ---- */

function FrontierCloud3d({ p }: { p: Prepared }) {
  const data = useMemo<Data[]>(() => {
    const top = p.names.slice(0, 12)
    const pts = q.randomPortfolios(top.map((n) => n.returns), 3000)
    const conc = pts.map((pt) => pt.weights.reduce((a, w) => a + w * w, 0))
    return [{
      type: 'scatter3d', mode: 'markers', x: pts.map((d) => d.vol), y: pts.map((d) => d.ret), z: conc, name: 'Random mixes',
      marker: { size: 2.5, color: pts.map((d) => d.sharpe), colorscale: sequential, opacity: 0.85, colorbar: { title: { text: 'Sharpe', font: { color: chart.axis } }, thickness: 10, outlinewidth: 0, tickfont: { color: chart.axis } } },
      hovertemplate: 'volatility %{x:.1%}<br>return %{y:.1%}<br>concentration %{z:.2f}<extra></extra>',
    } as Data]
  }, [p])
  return (
    <ChartCard title="3,000 random mixes of the 12 largest holdings" question="Across volatility, return and concentration (higher means fewer names carry the weight). Lighter dots earn more per unit of risk; their upper-left edge is the efficient frontier." wide id="frontier3d">
      <Plot
        data={data}
        layout={{ scene: { xaxis: { title: { text: 'Volatility' }, tickformat: '.0%' }, yaxis: { title: { text: 'Return' }, tickformat: '.0%' }, zaxis: { title: { text: 'Concentration' } }, camera: { eye: { x: 1.6, y: -1.6, z: 0.9 } } }, margin: { t: 0, l: 0, r: 0, b: 0 }, hovermode: 'closest' }}
        height={460}
        label="3D scatter of random portfolios by volatility, return and concentration"
      />
    </ChartCard>
  )
}

function RiskSpace3d({ p }: { p: Prepared }) {
  const data = useMemo<Data[]>(() => {
    const pts = p.names.map((n) => ({ n, vol: q.annualVol(n.returns), ret: q.annualReturn(n.prices), b: q.beta(n.returns, p.indexReturns).beta }))
    return [{
      type: 'scatter3d', mode: 'text+markers' as never, x: pts.map((d) => d.vol), y: pts.map((d) => d.b), z: pts.map((d) => d.ret),
      text: pts.map((d) => d.n.ticker), textfont: { color: '#c2cad7', size: 9 },
      marker: { size: pts.map((d) => 4 + Math.sqrt(d.n.weight) * 30), color: chart.series1, opacity: 0.8, line: { color: '#0b111a', width: 1 } },
      hovertemplate: '%{text}<br>volatility %{x:.1%}<br>beta %{y:.2f}<br>return %{z:.1%}<extra></extra>',
    } as Data]
  }, [p])
  return (
    <ChartCard title="Every holding by volatility, beta and return" question="Names far from the crowd behave differently from the rest of the account." id="space3d">
      <Plot
        data={data}
        layout={{ scene: { xaxis: { title: { text: 'Volatility' }, tickformat: '.0%' }, yaxis: { title: { text: 'Beta' } }, zaxis: { title: { text: 'Return' }, tickformat: '.0%' }, camera: { eye: { x: 1.5, y: 1.5, z: 0.8 } } }, margin: { t: 0, l: 0, r: 0, b: 0 }, hovermode: 'closest' }}
        height={420}
        label="3D scatter of holdings by volatility, beta and return"
      />
    </ChartCard>
  )
}

function VolSurface3d({ p }: { p: Prepared }) {
  const data = useMemo<Data[]>(() => {
    const top = p.names.slice(0, 12)
    const step = 5
    const idx: number[] = []
    for (let i = 62; i < p.dates.length - 1; i += step) idx.push(i)
    const z = top.map((n) => {
      const rv = q.rollingVol(n.returns, 63)
      return idx.map((i) => rv[i])
    })
    return [{
      type: 'surface', x: idx.map((i) => p.dates[i + 1]), y: top.map((n) => n.ticker), z, colorscale: sequential, showscale: true,
      colorbar: { title: { text: 'Volatility', font: { color: chart.axis } }, tickformat: '.0%', thickness: 10, outlinewidth: 0, tickfont: { color: chart.axis } },
      contours: { z: { show: true, usecolormap: true, project: { z: true } } },
      hovertemplate: '%{y} on %{x}: %{z:.1%}<extra></extra>',
    } as Data]
  }, [p])
  return (
    <ChartCard title="Volatility surface of the 12 largest holdings" question="Rolling 3-month volatility over time for each name. Ridges are stressed periods; the floor shows the same map flat." id="surface3d">
      <Plot
        data={data}
        layout={{ scene: { xaxis: { title: { text: '' } }, yaxis: { title: { text: '' }, type: 'category' }, zaxis: { title: { text: 'Volatility' }, tickformat: '.0%' }, camera: { eye: { x: -1.6, y: -1.5, z: 0.9 } } }, margin: { t: 0, l: 0, r: 0, b: 0 } }}
        height={420}
        label="3D surface of rolling volatility over time for the 12 largest holdings"
      />
    </ChartCard>
  )
}
