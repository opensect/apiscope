import { useCallback, useEffect, useRef, useState } from 'react'
import { fetchLlmModels } from '../api/llmModelsApi'

/**
 * Loads the available-models list for one provider when the panel opens
 * (and when the provider tab changes). State is explicit — idle /
 * loading / ready / error — so the panel always shows what is happening
 * instead of a silent blank. In-flight requests are aborted on provider
 * change or unmount; retry re-runs the same provider.
 */
export function useLlmModels(provider, enabled) {
  const [state, setState] = useState({ phase: 'idle', data: null, error: null })
  const abortRef = useRef(null)

  const load = useCallback(async () => {
    if (!provider) return
    abortRef.current?.abort()
    const controller = new AbortController()
    abortRef.current = controller
    setState({ phase: 'loading', data: null, error: null })
    try {
      const data = await fetchLlmModels(provider, controller.signal)
      if (!controller.signal.aborted) {
        setState({ phase: 'ready', data, error: null })
      }
    } catch (err) {
      if (err?.name === 'AbortError') return
      setState({ phase: 'error', data: null, error: err })
    }
  }, [provider])

  useEffect(() => {
    if (enabled) load()
    return () => abortRef.current?.abort()
  }, [enabled, load])

  return { ...state, retry: load }
}
