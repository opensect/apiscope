import { useEffect, useState } from 'react'

/**
 * A ticking clock (epoch ms) so "updated 20s ago" / stale labels stay
 * honest. Pauses while `active` is false (hidden view) and catches up
 * immediately when the view becomes active again.
 */
export function useNow(intervalMs = 5000, active = true) {
  const [now, setNow] = useState(() => Date.now())
  useEffect(() => {
    if (!active) return undefined
    setNow(Date.now())
    const timer = setInterval(() => setNow(Date.now()), intervalMs)
    return () => clearInterval(timer)
  }, [intervalMs, active])
  return now
}
