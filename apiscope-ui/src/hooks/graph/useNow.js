import { useEffect, useState } from 'react'

/** A ticking clock (epoch ms) so "updated 20s ago" / stale labels stay honest. */
export function useNow(intervalMs = 5000) {
  const [now, setNow] = useState(() => Date.now())
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), intervalMs)
    return () => clearInterval(timer)
  }, [intervalMs])
  return now
}
