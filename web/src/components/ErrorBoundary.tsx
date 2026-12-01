import { Component, type ErrorInfo, type ReactNode } from 'react'

type Props = { children: ReactNode; fallback?: (error: Error, reset: () => void) => ReactNode }
type State = { error: Error | null }

/**
 * Catches a render error in one page so the rest of the app keeps working. Without it, a single
 * bad value (say, a missing field in an API response) blanks the whole screen.
 * The layout gives it a key per route, so moving to another tab clears the error.
 */
export default class ErrorBoundary extends Component<Props, State> {
  state: State = { error: null }

  static getDerivedStateFromError(error: Error): State {
    return { error }
  }

  componentDidCatch(error: Error, info: ErrorInfo) {
    console.error('Page crashed', error, info.componentStack)
  }

  reset = () => this.setState({ error: null })

  render() {
    const { error } = this.state
    if (!error) return this.props.children
    if (this.props.fallback) return this.props.fallback(error, this.reset)
    return (
      <div className="rounded-lg border border-rose-200 bg-rose-50 p-4 text-sm text-rose-800" role="alert">
        <p className="font-medium">This page hit an error and couldn't be shown.</p>
        <p className="mt-1 text-rose-700">{error.message}</p>
        <button className="mt-3 underline" onClick={this.reset}>
          Try again
        </button>
      </div>
    )
  }
}
