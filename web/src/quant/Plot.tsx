import { useEffect, useRef, useState } from 'react'
import type { Config, Data, Layout } from 'plotly.js'
import { plotLayout } from './theme'

type PlotlyModule = typeof import('plotly.js-dist-min').default

let plotly: Promise<PlotlyModule> | null = null
/** Plotly is about 1.4 MB gzipped, so it loads only when the first chart on the page mounts. */
const loadPlotly = () => (plotly ??= import('plotly.js-dist-min').then((m) => m.default))

const config: Partial<Config> = {
  displaylogo: false,
  responsive: true,
  modeBarButtonsToRemove: ['lasso2d', 'select2d', 'autoScale2d', 'toggleSpikelines'],
  toImageButtonOptions: { format: 'png', scale: 2 },
}

/**
 * One Plotly chart in the glass theme. `label` is read out by screen readers in place of the
 * canvas; each panel also offers the numbers as a table.
 */
export default function Plot({ data, layout, height = 320, label }: {
  data: Data[]
  layout?: Partial<Layout>
  height?: number
  label: string
}) {
  const ref = useRef<HTMLDivElement>(null)
  const [failed, setFailed] = useState(false)

  useEffect(() => {
    let cancelled = false
    const el = ref.current
    if (!el) return
    loadPlotly()
      .then((P) => {
        if (cancelled) return
        return P.react(el, data, { ...plotLayout(layout, height), width: el.clientWidth || undefined }, config)
      })
      .catch((e: unknown) => {
        console.error('Chart failed:', e)
        if (!cancelled) setFailed(true)
      })
    return () => { cancelled = true }
  }, [data, layout, height])

  // Plotly sizes itself once, at the first draw; follow the card when the grid or window changes.
  useEffect(() => {
    const el = ref.current
    if (!el || typeof ResizeObserver === 'undefined') return
    const ro = new ResizeObserver(() => {
      if (plotly && el.childElementCount && el.clientWidth) plotly.then((P) => P.relayout(el, { width: el.clientWidth })).catch(() => undefined)
    })
    ro.observe(el)
    return () => ro.disconnect()
  }, [])

  useEffect(() => {
    const el = ref.current
    return () => { if (el && plotly) plotly.then((P) => P.purge(el)).catch(() => undefined) }
  }, [])

  if (failed) return <p className="py-10 text-center text-sm text-slate-500">This chart could not be drawn in this browser.</p>
  return <div ref={ref} role="img" aria-label={label} style={{ height }} className="w-full" />
}
