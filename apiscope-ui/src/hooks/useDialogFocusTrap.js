import { useEffect, useLayoutEffect, useRef } from 'react'

const FOCUSABLE_SELECTOR = [
  'button:not([disabled])',
  'input:not([disabled])',
  'select:not([disabled])',
  'textarea:not([disabled])',
  'a[href]',
  '[tabindex]:not([tabindex="-1"]):not([disabled])',
].join(', ')

/**
 * Modal-dialog focus behaviour shared by every dialog: focus the
 * initial control on mount, trap Tab inside the dialog (disabled and
 * hidden controls are skipped; textareas/selects count), call
 * onEscape for Escape, and restore focus to whatever had it before
 * on unmount.
 *
 * onEscape is read through a ref, so it always sees the latest
 * state (e.g. "busy — do not close yet") without re-running the
 * effect and refocusing on every render/status poll.
 */
export function useDialogFocusTrap({ dialogRef, initialFocusRef, onEscape }) {
  const onEscapeRef = useRef(onEscape)
  useLayoutEffect(() => {
    onEscapeRef.current = onEscape
  })

  useEffect(() => {
    const previouslyFocused = document.activeElement
    initialFocusRef.current?.focus()
    const onKey = (event) => {
      if (event.key === 'Escape') {
        onEscapeRef.current?.()
        return
      }
      if (event.key !== 'Tab' || !dialogRef.current) return
      const focusable = [
        ...dialogRef.current.querySelectorAll(FOCUSABLE_SELECTOR),
      ].filter((element) => element.getClientRects().length > 0)
      if (focusable.length === 0) {
        event.preventDefault()
        return
      }
      const first = focusable[0]
      const last = focusable[focusable.length - 1]
      const active = document.activeElement
      if (!focusable.includes(active)) {
        // Focus escaped (or never landed) inside: pull it back in.
        event.preventDefault()
        ;(event.shiftKey ? last : first).focus()
      } else if (event.shiftKey && active === first) {
        event.preventDefault()
        last.focus()
      } else if (!event.shiftKey && active === last) {
        event.preventDefault()
        first.focus()
      }
    }
    document.addEventListener('keydown', onKey)
    return () => {
      document.removeEventListener('keydown', onKey)
      previouslyFocused?.focus?.()
    }
    // Mount-only by design: refs are stable and onEscape is ref-read.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])
}
