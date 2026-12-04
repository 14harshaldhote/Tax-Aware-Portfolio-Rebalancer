import type { ReactNode } from 'react'
import { initials } from '../format'

export function StatCard({ label, value, hint, valueClass = '', icon }: {
  label: string
  value: ReactNode
  hint?: ReactNode
  valueClass?: string
  icon?: ReactNode
}) {
  return (
    <div className="card relative overflow-hidden">
      <div className="flex items-center justify-between">
        <div className="eyebrow">{label}</div>
        {icon && <div className="text-slate-400">{icon}</div>}
      </div>
      <div className={`mt-2 text-[26px] font-semibold leading-none tracking-tight tabular-nums ${valueClass}`}>{value}</div>
      {hint && <div className="mt-2 text-xs text-slate-500">{hint}</div>}
    </div>
  )
}

/** A card with a title row: the title on the left, controls on the right. */
export function Panel({ title, actions, children, className = '', flush = false }: {
  title: ReactNode
  actions?: ReactNode
  children: ReactNode
  className?: string
  flush?: boolean
}) {
  return (
    <section className={`card ${flush ? 'p-0' : ''} ${className}`}>
      <div className={`flex flex-wrap items-center justify-between gap-3 ${flush ? 'px-5 pt-4 pb-3' : 'mb-4'}`}>
        <h2 className="card-title">{title}</h2>
        {actions}
      </div>
      {children}
    </section>
  )
}

/** ▲ +1.2% in green, ▼ −0.8% in red: the arrow carries the sign as well as the colour. */
export function Delta({ value, children, invert = false }: { value: number; children: ReactNode; invert?: boolean }) {
  const good = invert ? value < 0 : value > 0
  const cls = value === 0 ? 'bg-white/5 text-slate-600' : good ? 'bg-emerald-400/10 text-emerald-600' : 'bg-rose-400/10 text-rose-600'
  return (
    <span className={`inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-xs font-semibold tabular-nums ${cls}`}>
      <span aria-hidden>{value > 0 ? '▲' : value < 0 ? '▼' : '•'}</span>
      {children}
    </span>
  )
}

/** Pick one of a few options, e.g. a chart's time range. */
export function Segmented<T extends string | number>({ value, options, onChange, label }: {
  value: T
  options: { value: T; label: string }[]
  onChange: (v: T) => void
  label: string
}) {
  return (
    <div role="group" aria-label={label} className="inline-flex rounded-lg bg-slate-100 p-0.5">
      {options.map((o) => (
        <button
          key={String(o.value)}
          type="button"
          aria-pressed={o.value === value}
          onClick={() => onChange(o.value)}
          className={`rounded-md px-2.5 py-1 text-xs font-medium transition ${o.value === value ? 'bg-slate-300 text-slate-950 shadow-sm ring-1 ring-sky-400/40' : 'text-slate-600 hover:text-slate-900'}`}
        >
          {o.label}
        </button>
      ))}
    </div>
  )
}

const AVATAR_TONES = ['bg-indigo-100 text-indigo-800 ring-indigo-300/50', 'bg-sky-100 text-sky-700 ring-sky-300/50',
  'bg-emerald-100 text-emerald-700 ring-emerald-300/50', 'bg-amber-100 text-amber-700 ring-amber-300/50',
  'bg-rose-100 text-rose-700 ring-rose-300/50', 'bg-violet-100 text-violet-700 ring-violet-300/50']

export function Avatar({ name, size = 'md' }: { name: string; size?: 'sm' | 'md' | 'lg' }) {
  const tone = AVATAR_TONES[[...name].reduce((a, c) => a + c.charCodeAt(0), 0) % AVATAR_TONES.length]
  const dims = { sm: 'h-7 w-7 text-[11px]', md: 'h-9 w-9 text-xs', lg: 'h-11 w-11 text-sm' }[size]
  return <span aria-hidden className={`inline-flex shrink-0 items-center justify-center rounded-full font-semibold ring-1 ${dims} ${tone}`}>{initials(name)}</span>
}

export function Loading({ what = 'Loading' }: { what?: string }) {
  return (
    <div className="space-y-3 py-6" role="status">
      <span className="sr-only">{what}…</span>
      <div className="h-3 w-1/3 animate-pulse rounded bg-white/[0.06]" />
      <div className="h-3 w-2/3 animate-pulse rounded bg-white/[0.06]" />
      <div className="h-3 w-1/2 animate-pulse rounded bg-white/[0.06]" />
    </div>
  )
}

export function ErrorBox({ message, onRetry }: { message: string; onRetry?: () => void }) {
  return (
    <div className="rounded-xl border border-rose-400/30 bg-rose-400/10 p-4 text-sm text-rose-800" role="alert">
      {message}
      {onRetry && (
        <button className="ml-3 font-medium underline" onClick={onRetry}>
          Retry
        </button>
      )}
    </div>
  )
}

export function Badge({ children, tone = 'slate' }: { children: ReactNode; tone?: 'slate' | 'green' | 'red' | 'amber' | 'indigo' | 'sky' }) {
  const tones = {
    slate: 'bg-white/[0.05] text-slate-700 ring-white/10',
    green: 'bg-emerald-400/10 text-emerald-600 ring-emerald-400/30',
    red: 'bg-rose-400/10 text-rose-600 ring-rose-400/30',
    amber: 'bg-amber-400/10 text-amber-600 ring-amber-400/30',
    indigo: 'bg-indigo-400/10 text-indigo-700 ring-indigo-400/30',
    sky: 'bg-sky-400/10 text-sky-600 ring-sky-400/30',
  }
  return <span className={`inline-flex items-center rounded-md px-1.5 py-0.5 text-[11px] font-semibold ring-1 ring-inset ${tones[tone]}`}>{children}</span>
}

/** Portfolio weight against benchmark weight, drawn on one shared scale. */
export function WeightBar({ weight, benchmark, max }: { weight: number; benchmark: number; max: number }) {
  const w = Math.min(100, (weight / max) * 100)
  const b = Math.min(100, (benchmark / max) * 100)
  return (
    <div className="relative h-1.5 w-28 rounded-full bg-white/[0.08]" title={`portfolio ${weight} vs index ${benchmark}`}>
      <div className="absolute inset-y-0 left-0 rounded-full bg-sky-400 shadow-[0_0_8px_rgba(46,225,255,.6)]" style={{ width: `${w}%` }} />
      <div className="absolute -inset-y-1 w-0.5 rounded bg-slate-900" style={{ left: `${b}%` }} />
    </div>
  )
}

/** Page title with optional data chips under it and actions on the right. No prose subtitles. */
export function PageHeader({ title, subtitle, actions, eyebrow }: {
  title: ReactNode
  subtitle?: ReactNode
  actions?: ReactNode
  eyebrow?: ReactNode
}) {
  return (
    <div className="mb-6 flex flex-wrap items-end justify-between gap-4">
      <div>
        {eyebrow && <div className="eyebrow mb-1">{eyebrow}</div>}
        <h1 className="text-2xl font-semibold tracking-tight">{title}</h1>
        {subtitle && <div className="mt-1.5 flex flex-wrap items-center gap-2 text-sm text-slate-500">{subtitle}</div>}
      </div>
      {actions}
    </div>
  )
}

/** A small grey tag for facts like "as of 2026-11-30" or "HIFO". */
export function Chip({ children }: { children: ReactNode }) {
  return <span className="inline-flex items-center gap-1 rounded-md border border-white/10 bg-white/[0.03] px-2 py-0.5 text-xs text-slate-600">{children}</span>
}
