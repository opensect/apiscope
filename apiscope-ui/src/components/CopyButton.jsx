import { useEffect, useRef, useState } from 'react'
import { Check, Copy, XCircle } from 'lucide-react'

/**
 * Copy-to-clipboard with visible feedback, including failure.
 * Falls back to a temporary textarea because navigator.clipboard is only
 * available in secure contexts — this UI is often served over plain HTTP
 * on a LAN address, where the Clipboard API does not exist. The textarea
 * is always removed and focus restored, even when copying throws.
 */
export default function CopyButton({ text, label = 'Copy', className = '' }) {
  const [state, setState] = useState('idle') // idle | copied | failed
  const timerRef = useRef(null)
  const buttonRef = useRef(null)
  const mountedRef = useRef(true)

  useEffect(() => {
    mountedRef.current = true
    return () => {
      mountedRef.current = false
      clearTimeout(timerRef.current)
    }
  }, [])

  const copy = async () => {
    let ok = false
    try {
      if (navigator.clipboard?.writeText) {
        await navigator.clipboard.writeText(text ?? '')
        ok = true
      } else {
        const textarea = document.createElement('textarea')
        textarea.value = text ?? ''
        textarea.style.position = 'fixed'
        textarea.style.opacity = '0'
        document.body.appendChild(textarea)
        try {
          textarea.select()
          ok = document.execCommand('copy')
        } finally {
          textarea.remove()
          buttonRef.current?.focus()
        }
      }
    } catch {
      ok = false
    }
    if (!mountedRef.current) return
    setState(ok ? 'copied' : 'failed')
    clearTimeout(timerRef.current)
    timerRef.current = setTimeout(() => {
      if (mountedRef.current) setState('idle')
    }, 2000)
  }

  return (
    <button
      ref={buttonRef}
      type="button"
      onClick={copy}
      aria-label={state === 'failed' ? 'Copy failed — select the text and copy it manually' : label}
      className={`inline-flex items-center gap-1.5 rounded-lg px-2 py-1 text-xs font-medium text-slate-300 transition-colors hover:bg-white/10 hover:text-white ${className}`}
    >
      {state === 'copied' ? (
        <>
          <Check size={13} className="text-emerald-300" aria-hidden="true" /> Copied
        </>
      ) : state === 'failed' ? (
        <>
          <XCircle size={13} className="text-red-300" aria-hidden="true" /> Copy failed
        </>
      ) : (
        <>
          <Copy size={13} aria-hidden="true" /> {label}
        </>
      )}
    </button>
  )
}
