import { useCallback, useEffect, useRef, useState } from 'react'

/**
 * Full-screen state for one element, via the Fullscreen API with a
 * graceful fallback: if the API is unavailable or the browser rejects
 * the request (permissions, iframe policy, …) the element is maximised
 * as a fixed in-page overlay instead, so the toggle always works.
 *
 * Returns { isFullscreen, isFallback, toggle } — attach the same ref
 * you pass in to the element that should fill the screen. Native mode
 * exits with ESC automatically; fallback mode listens for ESC itself
 * and locks body scroll while open. State stays in sync when the user
 * exits through the browser UI (fullscreenchange).
 */
export function useFullscreen(elementRef) {
  // 'off' | 'native' | 'fallback'
  const [mode, setMode] = useState('off')
  const modeRef = useRef(mode)
  modeRef.current = mode

  // Keep state honest when fullscreen is entered/exited outside the
  // toggle (ESC key, browser UI, another element taking over).
  useEffect(() => {
    const onChange = () => {
      const element = elementRef.current
      if (element && document.fullscreenElement === element) {
        setMode('native')
      } else if (modeRef.current === 'native') {
        setMode('off')
      }
    }
    document.addEventListener('fullscreenchange', onChange)
    return () => document.removeEventListener('fullscreenchange', onChange)
  }, [elementRef])

  // Fallback overlay: ESC exits, body scroll is locked while open.
  useEffect(() => {
    if (mode !== 'fallback') return undefined
    const onKeyDown = (event) => {
      if (event.key === 'Escape') setMode('off')
    }
    const previousOverflow = document.body.style.overflow
    document.body.style.overflow = 'hidden'
    document.addEventListener('keydown', onKeyDown)
    return () => {
      document.body.style.overflow = previousOverflow
      document.removeEventListener('keydown', onKeyDown)
    }
  }, [mode])

  // Never leave the page stuck in fullscreen/overlay on unmount.
  useEffect(
    () => () => {
      const element = elementRef.current
      if (element && document.fullscreenElement === element) {
        document.exitFullscreen?.().catch(() => {})
      }
    },
    [elementRef],
  )

  const toggle = useCallback(async () => {
    const element = elementRef.current
    if (!element) return
    if (modeRef.current === 'fallback') {
      setMode('off')
      return
    }
    if (document.fullscreenElement === element) {
      try {
        await document.exitFullscreen()
      } catch {
        setMode('off')
      }
      return
    }
    if (typeof element.requestFullscreen !== 'function') {
      setMode('fallback')
      return
    }
    try {
      await element.requestFullscreen()
      // fullscreenchange also fires; set here too so the UI reacts
      // even if the event is delayed.
      if (document.fullscreenElement === element) setMode('native')
    } catch {
      setMode('fallback')
    }
  }, [elementRef])

  return {
    isFullscreen: mode !== 'off',
    isFallback: mode === 'fallback',
    toggle,
  }
}
