import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { AskPanel, ExplanationCard, FlagsPanel, TaxLetterCard } from '../components/Assistant'
import { mockApi } from './helpers'

afterEach(() => vi.unstubAllGlobals())

const note = (over = {}) => ({
  id: 1, runId: 7, text: 'This proposal sells from 1 holding (AAPL) and buys 1 (MSFT).', source: 'TEMPLATE', status: 'DRAFT',
  edited: false, createdBy: 2, createdAt: '2026-12-28T10:00:00Z', approvedBy: null, approvedAt: null,
  heldBackReason: null, ...over,
})

it('lists unusual activity with its numbers in words', async () => {
  mockApi({ '/flags': { portfolioId: 1, asOf: '2026-11-30', flags: [
    { kind: 'BIG_MOVE', severity: 'WARN', ticker: 'ORCL', title: 'ORCL moved +36.0% on the last day',
      detail: 'That is 14.2 times its usual daily move of 2.5%.', numbers: {} },
  ] } })
  render(<FlagsPanel pid={1} />)
  expect(await screen.findByText('ORCL moved +36.0% on the last day')).toBeInTheDocument()
  expect(screen.getByText('Look at this')).toBeInTheDocument()
  expect(screen.getByText('Plain statistics, no AI')).toBeInTheDocument()
})

it('shows a draft explanation as a draft and lets an approver approve it', async () => {
  const calls = mockApi({
    '/explanation/approve': { note: note({ status: 'APPROVED', approvedBy: 3 }), canDraft: false, canEdit: false, canApprove: false, claude: false },
    '/explanation': { note: note(), canDraft: false, canEdit: false, canApprove: true, claude: false },
  })
  render(<ExplanationCard runId={7} />)
  expect(await screen.findByText('Draft, the client does not see this yet')).toBeInTheDocument()
  expect(screen.getByText('Built-in wording')).toBeInTheDocument()
  await userEvent.click(screen.getByRole('button', { name: 'Approve for the client' }))
  expect(await screen.findByText('Approved, the client sees this')).toBeInTheDocument()
  expect(calls.some((c) => c.url.endsWith('/explanation/approve') && c.method === 'POST')).toBe(true)
})

it('shows a client nothing when there is no approved explanation', async () => {
  mockApi({ '/explanation': { note: null, canDraft: false, canEdit: false, canApprove: false, claude: true } })
  const { container } = render(<ExplanationCard runId={7} />)
  await new Promise((r) => setTimeout(r, 20))
  expect(container).toBeEmptyDOMElement()
})

it('drafts the tax letter and says why Claude was held back', async () => {
  mockApi({ '/tax-letter': { year: 2026, text: 'Dear Chen household,', source: 'TEMPLATE', model: 'claude-opus-5-6',
    heldBackReason: 'Claude\u2019s answer used numbers that are not in the data ($9,999).', logId: 4 } })
  render(<TaxLetterCard pid={1} year={2026} />)
  await userEvent.click(screen.getByRole('button', { name: 'Draft the letter' }))
  expect(await screen.findByText('Dear Chen household,')).toBeInTheDocument()
  expect(screen.getByText(/numbers that are not in the data/)).toBeInTheDocument()
})

it('answers a question and names what it looked at', async () => {
  mockApi({ '/ask': { question: 'What is my largest holding?', text: 'Your largest holding is AAPL.', source: 'CLAUDE',
    model: 'claude-opus-5-6', heldBackReason: null, toolsUsed: ['holdings'], logId: 9 } })
  render(<AskPanel pid={1} />)
  await userEvent.click(screen.getByRole('button', { name: 'What is my largest holding?' }))
  expect(await screen.findByText('Your largest holding is AAPL.')).toBeInTheDocument()
  expect(screen.getByText('Written by Claude (claude-opus-5-6)')).toBeInTheDocument()
  expect(screen.getByText('Looked at: holdings')).toBeInTheDocument()
})
