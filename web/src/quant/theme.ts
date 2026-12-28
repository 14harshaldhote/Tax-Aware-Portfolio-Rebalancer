import type { Layout } from 'plotly.js'
import { chart } from '../chartTheme'

/**
 * Colour scales for the quant charts on the dark glass surface. All are from the validated
 * dataviz ramps (see docs/ui-design.md): sequential is one hue, dark (near zero) to light;
 * diverging is blue for up, red for down, with a neutral grey midpoint.
 */
export const sequential: [number, string][] = [
  [0, '#0e3d7e'], [0.25, '#1b64be'], [0.5, '#338ced'], [0.75, '#84b9f3'], [1, '#cce3fd'],
]

export const diverging: [number, string][] = [
  [0, '#eb6263'], [0.25, '#b8494b'], [0.5, '#383838'], [0.75, '#2a6bb8'], [1, '#338ced'],
]

const font = { family: '"Inter Variable", Inter, system-ui, sans-serif', size: 11, color: chart.axis }

const axis = {
  gridcolor: chart.grid,
  zerolinecolor: 'rgba(255,255,255,0.14)',
  linecolor: 'rgba(255,255,255,0.08)',
  tickfont: { color: chart.axis, size: 11 },
  title: { font: { color: '#a3aebf', size: 11 } },
  automargin: true,
}

const axis3d = {
  gridcolor: 'rgba(255,255,255,0.10)',
  zerolinecolor: 'rgba(255,255,255,0.18)',
  backgroundcolor: '#0c1320',
  showbackground: true,
  tickfont: { color: chart.axis, size: 10 },
  title: { font: { color: '#a3aebf', size: 11 } },
}

/** Merge a chart's own layout over the glass defaults: transparent paper, quiet grid, glass tooltip. */
export function plotLayout(own: Partial<Layout> | undefined, height: number): Partial<Layout> {
  const o = own ?? {}
  return {
    height,
    autosize: true,
    paper_bgcolor: 'rgba(0,0,0,0)',
    plot_bgcolor: 'rgba(0,0,0,0)',
    font,
    hoverlabel: {
      bgcolor: 'rgba(17,25,39,0.92)',
      bordercolor: 'rgba(255,255,255,0.18)',
      font: { color: '#f1f5f9', size: 12, family: font.family },
    },
    legend: { orientation: 'h', y: 1.12, x: 0, font: { color: '#a3aebf', size: 12 }, bgcolor: 'rgba(0,0,0,0)', ...o.legend },
    hovermode: o.hovermode ?? 'x unified',
    dragmode: o.dragmode ?? 'zoom',
    ...o,
    margin: { l: 8, r: 8, t: 8, b: 8, ...o.margin },
    xaxis: { ...axis, ...o.xaxis },
    yaxis: { ...axis, ...o.yaxis },
    ...(o.scene && { scene: {
      ...o.scene,
      xaxis: { ...axis3d, ...o.scene.xaxis },
      yaxis: { ...axis3d, ...o.scene.yaxis },
      zaxis: { ...axis3d, ...o.scene.zaxis },
      // Solid, not transparent: some WebGL drivers draw a transparent 3D scene as white.
      bgcolor: '#070b12',
    } }),
  } as Partial<Layout>
}
