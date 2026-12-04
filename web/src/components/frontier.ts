type FrontierPoint = { te: number; tax: number; label: string }

/** Blank labels that would collide with the previous labelled point (distance in chart-relative units). */
export function labelSparse(points: FrontierPoint[], minGap = 0.12): FrontierPoint[] {
  const span = (k: 'te' | 'tax') => Math.max(...points.map((p) => p[k])) - Math.min(...points.map((p) => p[k])) || 1
  const teSpan = span('te')
  const taxSpan = span('tax')
  let last: FrontierPoint | null = null
  return points.map((p) => {
    const far = !last || Math.hypot((p.te - last.te) / teSpan, (p.tax - last.tax) / taxSpan) >= minGap
    if (far) last = p
    return far ? p : { ...p, label: '' }
  })
}
