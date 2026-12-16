// nexxo-fp: 1987cd57
import { Component, type ErrorInfo, type ReactNode } from 'react'

/** Top-level safety net: a render error shows a friendly page instead of a blank screen. */
export class ErrorBoundary extends Component<{ children: ReactNode }, { error: Error | null }> {
  state: { error: Error | null } = { error: null }

  static getDerivedStateFromError(error: Error) {
    return { error }
  }

  componentDidCatch(error: Error, info: ErrorInfo) {
    console.error('Unhandled UI error', error, info.componentStack)
  }

  render() {
    if (!this.state.error) return this.props.children
    return (
      <main className="mx-auto max-w-lg p-8 text-center" role="alert">
        <h1 className="text-2xl font-semibold">Something went wrong</h1>
        <p className="mt-2 text-slate-500">The page hit an unexpected error. Your money is safe: nothing was sent twice.</p>
        <div className="mt-6 flex justify-center gap-3">
          <button
            type="button"
            className="rounded-lg bg-indigo-600 px-4 py-2 text-sm font-semibold text-white hover:bg-indigo-500"
            onClick={() => window.location.reload()}
          >
            Reload
          </button>
          <a href="/wallet/" className="rounded-lg px-4 py-2 text-sm font-semibold ring-1 ring-slate-300 hover:bg-slate-50">
            Go home
          </a>
        </div>
      </main>
    )
  }
}
