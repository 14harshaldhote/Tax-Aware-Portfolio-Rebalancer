import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import ErrorBoundary from '../components/ErrorBoundary'

let broken = true

function Flaky() {
  if (broken) throw new Error('price is undefined')
  return <p>Portfolio loaded</p>
}

describe('ErrorBoundary', () => {
  beforeEach(() => {
    broken = true
    vi.spyOn(console, 'error').mockImplementation(() => {}) // React logs caught errors too
  })
  afterEach(() => vi.restoreAllMocks())

  it('shows a message instead of a blank screen, and the rest of the page survives', () => {
    render(
      <>
        <nav>Tabs</nav>
        <ErrorBoundary>
          <Flaky />
        </ErrorBoundary>
      </>,
    )
    expect(screen.getByRole('alert')).toHaveTextContent("couldn't be shown")
    expect(screen.getByRole('alert')).toHaveTextContent('price is undefined')
    expect(screen.getByText('Tabs')).toBeInTheDocument()
  })

  it('renders the page again after "Try again" once the cause is gone', async () => {
    render(
      <ErrorBoundary>
        <Flaky />
      </ErrorBoundary>,
    )
    broken = false
    await userEvent.click(screen.getByRole('button', { name: 'Try again' }))
    expect(screen.getByText('Portfolio loaded')).toBeInTheDocument()
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
  })

  it('renders children untouched when nothing fails', () => {
    broken = false
    render(
      <ErrorBoundary>
        <Flaky />
      </ErrorBoundary>,
    )
    expect(screen.getByText('Portfolio loaded')).toBeInTheDocument()
  })
})
