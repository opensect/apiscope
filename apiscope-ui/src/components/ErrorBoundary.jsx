import { Component } from 'react'
import { AlertTriangle, RefreshCw, RotateCcw } from 'lucide-react'

/**
 * Catches render errors anywhere below it and shows a recoverable,
 * explained fallback instead of a blank page. Used per view (compact)
 * inside the providers, so one broken view keeps the others — and the
 * in-memory tokens/chat — alive; the root instance is the last resort.
 */
export default class ErrorBoundary extends Component {
  constructor(props) {
    super(props)
    this.state = { error: null }
  }

  static getDerivedStateFromError(error) {
    return { error }
  }

  componentDidCatch(error, info) {
    console.error('[APIScope] UI error:', error, info.componentStack)
  }

  handleReset = () => {
    this.setState({ error: null })
    this.props.onReset?.()
  }

  render() {
    const { error } = this.state
    if (!error) return this.props.children

    const { compact = false, label } = this.props
    return (
      <div
        className={`flex flex-col items-center justify-center bg-ink-900 px-6 text-center ${
          compact ? 'min-h-64 flex-1 py-10' : 'min-h-dvh py-12'
        }`}
      >
        <div className="flex h-16 w-16 items-center justify-center rounded-2xl border border-red-500/40 bg-red-500/10">
          <AlertTriangle size={30} className="text-red-300" aria-hidden="true" />
        </div>
        <h1 className="mt-5 text-xl font-semibold text-white">
          {label ? `Something went wrong in ${label}` : 'Something went wrong in the APIScope UI'}
        </h1>
        <p className="mt-2 max-w-md text-sm leading-relaxed text-slate-300">
          This view hit an unexpected error and stopped rendering. Your app
          itself{compact ? ' and the other views are' : ' is'} unaffected.
          Try resetting the view; if it keeps happening, reload the page
          and check the browser console for details.
        </p>
        {error.message && (
          <pre className="scrollbar-thin mt-4 max-w-lg overflow-x-auto rounded-lg border border-line bg-ink-950 px-4 py-3 text-left font-mono text-[13px] whitespace-pre-wrap text-red-200">
            {error.message}
          </pre>
        )}
        <div className="mt-6 flex flex-wrap items-center justify-center gap-2">
          <button
            type="button"
            onClick={this.handleReset}
            className="inline-flex items-center gap-2 rounded-lg bg-violet-600 px-4 py-2 text-sm font-semibold text-white transition-colors hover:bg-violet-500"
          >
            <RotateCcw size={15} aria-hidden="true" /> Reset the view
          </button>
          <button
            type="button"
            onClick={() => window.location.reload()}
            className="inline-flex items-center gap-2 rounded-lg border border-line-strong bg-ink-800 px-4 py-2 text-sm font-semibold text-slate-200 transition-colors hover:border-violet-500/50 hover:text-white"
          >
            <RefreshCw size={15} aria-hidden="true" /> Reload the page
          </button>
        </div>
      </div>
    )
  }
}
