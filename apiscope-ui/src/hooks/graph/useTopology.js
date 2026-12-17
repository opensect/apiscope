import { useState } from 'react'
import { fetchTopology } from '../../api/graphApi'
import { useGraphResource } from './useGraphResource'

/** Fallback window choices, used until the backend sends its own list. */
export const DEFAULT_WINDOW_OPTIONS = [5, 15, 60, 360]

/**
 * Topology state: the selected time window plus the auto-refreshing
 * topology payload. Refresh uses the backend's refreshSeconds and pauses
 * while the browser tab is hidden (see useGraphResource). The previous
 * payload stays on screen while a new window loads or a refresh fails, so
 * the graph never blanks out from under the user.
 */
export function useTopology(active = true) {
  const [windowMinutes, setWindowMinutes] = useState(60)
  const resource = useGraphResource(
    (signal) => fetchTopology(windowMinutes, signal),
    `topology:${windowMinutes}`,
    {
      keepPrevious: true,
      active,
      refreshSeconds: (data) => data?.refreshSeconds ?? null,
    },
  )
  return { windowMinutes, setWindowMinutes, ...resource }
}
