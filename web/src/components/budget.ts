/** Green while under 80% of the budget, amber from 80%, red past it. The 80% mark is drawn on the track. */
export function budgetTone(used: number): { bar: string; badge: 'green' | 'amber' | 'red'; label: string } {
  if (used > 1) return { bar: 'bg-rose-500 shadow-[0_0_10px_rgba(255,79,123,.6)]', badge: 'red', label: 'over budget' }
  if (used >= 0.8) return { bar: 'bg-amber-500 shadow-[0_0_10px_rgba(255,184,0,.5)]', badge: 'amber', label: 'nearly used' }
  return { bar: 'bg-emerald-500 shadow-[0_0_10px_rgba(44,240,168,.5)]', badge: 'green', label: 'within budget' }
}
