import { useState } from 'react'
import type { FormEvent } from 'react'
import { api } from '../api/client'
import { useAsync } from '../api/useAsync'
import type { AiSource, AskAnswer, Explanation, TaxLetter } from '../api/types'
import { Badge, ErrorBox, Loading, Panel } from './ui'

/** Who wrote the words: Claude, or the built-in wording. Said in text, never by colour alone. */
export function SourceBadge({ source, model }: { source: AiSource; model?: string | null }) {
  return source === 'CLAUDE'
    ? <Badge tone="indigo">Written by Claude{model ? ` (${model})` : ''}</Badge>
    : <Badge tone="slate">Built-in wording</Badge>
}

/** Why the built-in wording is shown instead of Claude's, when it is. */
function HeldBack({ reason }: { reason: string | null }) {
  if (!reason) return null
  return <p className="mt-2 text-xs text-slate-500">{reason}</p>
}

/** Unusual activity, from plain statistics: the same data always gives the same flags. */
export function FlagsPanel({ pid }: { pid: number }) {
  const flags = useAsync(() => api.flags(pid), [pid])
  return (
    <Panel title="Unusual activity" actions={<span className="text-xs text-slate-500">Plain statistics, no AI</span>}>
      {flags.error ? <ErrorBox message={flags.error} onRetry={flags.reload} />
        : !flags.data ? <Loading what="Checking" />
        : flags.data.flags.length === 0 ? (
          <p className="text-sm text-slate-600">Nothing unusual: swings, daily moves, drift and concentration are within their usual ranges.</p>
        ) : (
          <ul className="space-y-3" aria-label="Unusual activity">
            {flags.data.flags.map((f, i) => (
              <li key={i} className="flex gap-3">
                <span className="mt-0.5 shrink-0">
                  <Badge tone={f.severity === 'WARN' ? 'amber' : 'sky'}>{f.severity === 'WARN' ? 'Look at this' : 'Note'}</Badge>
                </span>
                <div>
                  <p className="text-sm font-medium text-slate-900">{f.title}</p>
                  <p className="text-sm text-slate-600">{f.detail}</p>
                </div>
              </li>
            ))}
          </ul>
        )}
    </Panel>
  )
}

/** "Why these trades": an adviser drafts, may edit, someone else approves; clients see only approved text. */
export function ExplanationCard({ runId }: { runId: number }) {
  const state = useAsync(() => api.explanation(runId), [runId])
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [editing, setEditing] = useState<string | null>(null)
  const [override, setOverride] = useState<Explanation | null>(null)
  const e = override ?? state.data

  async function act(fn: () => Promise<Explanation>) {
    setBusy(true)
    setError(null)
    try {
      setOverride(await fn())
      setEditing(null)
    } catch (err) {
      setError((err as Error).message)
    } finally {
      setBusy(false)
    }
  }

  if (state.error) return <ErrorBox message={state.error} onRetry={state.reload} />
  if (!e) return <div className="card mt-6"><Loading what="Loading the explanation" /></div>
  const n = e.note
  if (!n && !e.canDraft) return null

  return (
    <section className="card mt-6" aria-label="Why these trades">
      <div className="mb-3 flex flex-wrap items-center justify-between gap-3">
        <h2 className="card-title">Why these trades, in plain words</h2>
        <div className="flex items-center gap-2">
          {n && <SourceBadge source={n.source} />}
          {n && <Badge tone={n.status === 'APPROVED' ? 'green' : 'amber'}>{n.status === 'APPROVED' ? 'Approved, the client sees this' : 'Draft, the client does not see this yet'}</Badge>}
          {n?.edited && <Badge tone="slate">Edited by the adviser</Badge>}
        </div>
      </div>

      {!n && <p className="text-sm text-slate-600">No explanation yet. {e.claude ? 'Claude drafts one from this proposal\u2019s numbers.' : 'Claude is not set up, so the built-in wording is used.'} You can edit it, and someone with approval rights signs it off before the client sees it.</p>}

      {n && editing === null && <p className="whitespace-pre-line text-[15px] leading-relaxed text-slate-800">{n.text}</p>}
      {n && editing !== null && (
        <textarea aria-label="Explanation text" className="input min-h-32 w-full text-sm" value={editing}
          maxLength={4000} onChange={(ev) => setEditing(ev.target.value)} />
      )}
      {n && <HeldBack reason={n.heldBackReason} />}
      {error && <p className="mt-2 text-sm text-rose-600">{error}</p>}

      <div className="mt-4 flex flex-wrap gap-2">
        {e.canDraft && editing === null && (
          <button className="btn-secondary" disabled={busy} onClick={() => act(() => api.draftExplanation(runId))}>
            {n ? 'Draft again' : 'Draft an explanation'}
          </button>
        )}
        {e.canEdit && n && editing === null && <button className="btn-secondary" disabled={busy} onClick={() => setEditing(n.text)}>Edit</button>}
        {editing !== null && (
          <>
            <button className="btn-primary" disabled={busy || !editing.trim()} onClick={() => act(() => api.editExplanation(runId, editing))}>Save</button>
            <button className="btn-secondary" disabled={busy} onClick={() => setEditing(null)}>Cancel</button>
          </>
        )}
        {e.canApprove && editing === null && (
          <button className="btn-primary" disabled={busy} onClick={() => act(() => api.approveExplanation(runId))}>Approve for the client</button>
        )}
      </div>
    </section>
  )
}

/** A draft year-end letter for the adviser to read, change and send. */
export function TaxLetterCard({ pid, year }: { pid: number; year?: number }) {
  const [letter, setLetter] = useState<TaxLetter | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [copied, setCopied] = useState(false)

  async function draft() {
    setBusy(true)
    setError(null)
    try {
      setLetter(await api.taxLetter(pid, year))
    } catch (err) {
      setError((err as Error).message)
    } finally {
      setBusy(false)
    }
  }

  async function copy() {
    if (!letter) return
    await navigator.clipboard?.writeText(letter.text)
    setCopied(true)
  }

  return (
    <Panel title={`Year-end letter${letter ? `, ${letter.year}` : ''}`}
      actions={<div className="flex items-center gap-2">
        {letter && <SourceBadge source={letter.source} model={letter.model} />}
        {letter && <button className="btn-secondary" onClick={copy}>{copied ? 'Copied' : 'Copy text'}</button>}
        <button className="btn-primary" onClick={draft} disabled={busy}>{busy ? 'Drafting' : letter ? 'Draft again' : 'Draft the letter'}</button>
      </div>}>
      {error && <ErrorBox message={error} />}
      {!letter && !error && <p className="text-sm text-slate-600">A draft letter to the household about this year&apos;s realised gains and losses, carryforward, wash sales and estimated tax. Every number in it comes from the table below; read it before sending.</p>}
      {letter && <div className="well rounded-xl p-5"><p className="whitespace-pre-line text-[15px] leading-relaxed text-slate-800">{letter.text}</p></div>}
      {letter && <HeldBack reason={letter.heldBackReason} />}
    </Panel>
  )
}

const EXAMPLES = ['What is my largest holding?', 'Is anything unusual?', 'How far am I from the benchmark?', 'What tax do I owe this year?']

/** Questions in plain words, answered from this portfolio's data only. */
export function AskPanel({ pid }: { pid: number }) {
  const [question, setQuestion] = useState('')
  const [answers, setAnswers] = useState<AskAnswer[]>([])
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  async function ask(q: string) {
    if (!q.trim()) return
    setBusy(true)
    setError(null)
    try {
      const a = await api.ask(pid, q.trim())
      setAnswers((prev) => [a, ...prev].slice(0, 5))
      setQuestion('')
    } catch (err) {
      setError((err as Error).message)
    } finally {
      setBusy(false)
    }
  }

  function submit(ev: FormEvent) {
    ev.preventDefault()
    void ask(question)
  }

  return (
    <Panel title="Ask the dashboard" actions={<span className="text-xs text-slate-500">Answers use this portfolio&apos;s data only; every number is checked</span>}>
      <form onSubmit={submit} className="flex gap-2">
        <input aria-label="Your question" className="input flex-1" placeholder="Ask about value, holdings, drift, tax or anything unusual"
          value={question} maxLength={500} onChange={(ev) => setQuestion(ev.target.value)} />
        <button className="btn-primary" disabled={busy || !question.trim()}>{busy ? 'Thinking' : 'Ask'}</button>
      </form>
      <div className="mt-3 flex flex-wrap gap-2">
        {EXAMPLES.map((q) => <button key={q} type="button" className="btn-secondary px-2.5 py-1 text-xs" disabled={busy} onClick={() => ask(q)}>{q}</button>)}
      </div>
      {error && <p className="mt-3 text-sm text-rose-600">{error}</p>}
      <ul className="mt-4 space-y-4" aria-live="polite">
        {answers.map((a) => (
          <li key={a.logId} className="well rounded-xl p-4">
            <p className="text-xs font-medium text-slate-500">{a.question}</p>
            <p className="mt-1 text-[15px] leading-relaxed text-slate-800">{a.text}</p>
            <div className="mt-2 flex flex-wrap items-center gap-2">
              <SourceBadge source={a.source} model={a.model} />
              {a.toolsUsed.length > 0 && <span className="text-xs text-slate-500">Looked at: {a.toolsUsed.map((t) => t.replace(/_/g, ' ')).join(', ')}</span>}
            </div>
            <HeldBack reason={a.heldBackReason} />
          </li>
        ))}
      </ul>
    </Panel>
  )
}
