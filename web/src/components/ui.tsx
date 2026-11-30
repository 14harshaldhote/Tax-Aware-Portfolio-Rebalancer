import type { ReactNode } from 'react'

export function StatCard({ label, value, hint, valueClass = '' }: {
  label: string
  value: ReactNode
  hint?: ReactNode
  valueClass?: string
}) {
  return (
    <div className="card">
      <div className="text-xs font-medium uppercase tracking-wide text-slate-500">{label}</div>
      <div className={`mt-1 text-2xl font-semibold tabular-nums ${valueClass}`}>{value}</div>
      {hint && <div className="mt-1 text-xs text-slate-500">{hint}</div>}
    </div>
  )
}

export function Loading({ what = 'Loading' }: { what?: string }) {
  return <div className="py-10 text-center text-sm text-slate-500" role="status">{what}…</div>
}

export function ErrorBox({ message, onRetry }: { message: string; onRetry?: () => void }) {
  return (
    <div className="rounded-lg border border-rose-200 bg-rose-50 p-4 text-sm text-rose-800" role="alert">
      {message}
      {onRetry && (
        <button className="ml-3 underline" onClick={onRetry}>
          Retry
        </button>
      )}
    </div>
  )
}

export function Badge({ children, tone = 'slate' }: { children: ReactNode; tone?: 'slate' | 'green' | 'red' | 'amber' | 'indigo' }) {
  const tones = {
    slate: 'bg-slate-100 text-slate-700',
    green: 'bg-emerald-100 text-emerald-800',
    red: 'bg-rose-100 text-rose-800',
    amber: 'bg-amber-100 text-amber-800',
    indigo: 'bg-indigo-100 text-indigo-800',
  }
  return <span className={`inline-block rounded-full px-2 py-0.5 text-xs font-medium ${tones[tone]}`}>{children}</span>
}

/** Portfolio weight against benchmark weight, drawn on one shared scale. */
export function WeightBar({ weight, benchmark, max }: { weight: number; benchmark: number; max: number }) {
  const w = Math.min(100, (weight / max) * 100)
  const b = Math.min(100, (benchmark / max) * 100)
  return (
    <div className="relative h-2 w-32 rounded bg-slate-100" title={`portfolio ${weight} vs index ${benchmark}`}>
      <div className="absolute inset-y-0 left-0 rounded bg-indigo-500" style={{ width: `${w}%` }} />
      <div className="absolute -inset-y-1 w-0.5 bg-slate-800" style={{ left: `${b}%` }} />
    </div>
  )
}

export function PageHeader({ title, subtitle, actions }: { title: string; subtitle?: ReactNode; actions?: ReactNode }) {
  return (
    <div className="mb-6 flex flex-wrap items-end justify-between gap-4">
      <div>
        <h1 className="text-xl font-semibold">{title}</h1>
        {subtitle && <p className="mt-1 text-sm text-slate-500">{subtitle}</p>}
      </div>
      {actions}
    </div>
  )
}
