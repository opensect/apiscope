import { useRef } from 'react'
import { Maximize2, Minimize2 } from 'lucide-react'
import { useFullscreen } from '../../hooks/useFullscreen'

/**
 * Wraps a graph (canvas/charts + detail panel) so it can fill the
 * screen. A slim header row carries the label and a clear
 * "Full screen" / "Exit full screen" toggle; the same header stays
 * visible in full screen, so exiting never depends on knowing ESC.
 *
 * Children may be a render function receiving { isFullscreen } so the
 * tab can stretch its canvas/detail layout to the available height.
 * Graph state (selection, zoom, window, heat mode) lives in the tab,
 * outside this wrapper, so entering/exiting loses nothing.
 *
 * Native fullscreen styling (opaque theme background, padding) lives
 * in index.css under .fullscreen-region:fullscreen; the fallback
 * overlay (Fullscreen API unavailable/rejected) is a fixed layer.
 */
export default function FullscreenRegion({ label, children }) {
  const regionRef = useRef(null)
  const { isFullscreen, isFallback, toggle } = useFullscreen(regionRef)

  return (
    <div
      ref={regionRef}
      className={`fullscreen-region flex flex-col bg-ink-900 ${
        isFallback ? 'fixed inset-0 z-50 overflow-hidden p-4' : ''
      } ${isFullscreen ? 'h-full' : ''}`}
    >
      <div className="flex shrink-0 items-center justify-between gap-2 pb-2">
        <span className="text-xs font-semibold tracking-widest text-slate-400 uppercase">
          {label}
        </span>
        <button
          type="button"
          onClick={toggle}
          aria-pressed={isFullscreen}
          aria-label={
            isFullscreen
              ? `Exit full screen (${label})`
              : `View ${label} in full screen`
          }
          className="inline-flex items-center gap-1.5 rounded-lg border border-line-strong bg-ink-800 px-2.5 py-1.5 text-xs font-semibold text-slate-200 transition-colors hover:border-violet-500/50 hover:text-white"
        >
          {isFullscreen ? (
            <Minimize2 size={13} aria-hidden="true" />
          ) : (
            <Maximize2 size={13} aria-hidden="true" />
          )}
          {isFullscreen ? 'Exit full screen' : 'Full screen'}
        </button>
      </div>
      <div
        className={`flex min-h-0 flex-1 flex-col ${
          isFullscreen ? 'scrollbar-thin overflow-y-auto' : ''
        }`}
      >
        {typeof children === 'function' ? children({ isFullscreen }) : children}
      </div>
    </div>
  )
}
