import { CONFIG_PROPERTIES } from '../constants/config'

/**
 * Single place that turns the status payload's aiService block into
 * plain-English copy. Every surface (chat banner, mock-data hint,
 * settings dialog, chat/mock error messages) renders what this returns
 * instead of re-deriving mode/state wording, so the fix-it guidance can
 * never disagree between views.
 *
 * Input is the normalised block from statusApi:
 *   { enabled, reachable, mode, state, message }
 *   mode:  'embedded' | 'external' | 'disabled' | null (older backend)
 *   state: 'starting' | 'ready' | 'unavailable' | 'external' |
 *          'disabled' | null (older backend)
 *   message: backend's plain-English detail, or null
 *
 * Returns null when AI features can work (or the backend is too old to
 * say), otherwise { kind, tone, title, summary, message }:
 *   kind 'starting'    embedded service is auto-starting; the shared
 *                      status poll clears this on its own once ready
 *   kind 'unavailable' enabled but not answering (embedded failed to
 *                      start, or the external service is down)
 *   kind 'disabled'    turned off by configuration
 * `summary` is one sentence for inline hints; `message` is the full
 * guidance for banners/dialogs, including the backend's own message
 * when it adds detail.
 */

const sentence = (text) => {
  const trimmed = typeof text === 'string' ? text.trim() : ''
  if (!trimmed) return null
  return /[.!?…]$/.test(trimmed) ? trimmed : `${trimmed}.`
}

/** Backend detail, dropped when our own copy already says it. */
function backendDetail(aiService, ownCopy) {
  const detail = sentence(aiService?.message)
  if (!detail) return null
  const haystack = ownCopy.toLowerCase()
  const needle = detail.replace(/[.!?…]$/, '').toLowerCase()
  return haystack.includes(needle) ? null : detail
}

function startingCopy(aiService) {
  const title = 'AI service is starting automatically…'
  const guidance =
    'Wait a moment — this clears automatically once it is ready. ' +
    'There is nothing to start yourself.'
  const detail = backendDetail(aiService, `${title} ${guidance}`)
  return {
    kind: 'starting',
    tone: 'info',
    title,
    summary: title,
    message: detail ? `${detail} ${guidance}` : guidance,
  }
}

function unavailableCopy(aiService) {
  const mode = aiService.mode
  const baseUrl = CONFIG_PROPERTIES.aiServiceBaseUrl
  const modeProperty = CONFIG_PROPERTIES.aiServiceMode
  let title
  let summary
  let guidance
  if (mode === 'embedded') {
    title = 'The embedded AI service is unavailable'
    summary =
      'The embedded AI service is unavailable — it needs Python 3.11 ' +
      'or newer; check the application logs.'
    guidance =
      'Embedded mode starts the AI service automatically and needs ' +
      'Python 3.11 or newer available to this app. Check the ' +
      'application logs for the startup error, fix it and restart ' +
      `this app — or set ${modeProperty}=external and run the AI ` +
      `service separately (point ${baseUrl} at it).`
  } else if (mode === 'external' || aiService.state == null) {
    // state == null means an older backend with no mode: the service
    // was always separate there, so keep the original guidance.
    title = 'The APIScope AI service is not reachable'
    summary =
      `The APIScope AI service is not reachable — start it, or check ${baseUrl}.`
    guidance =
      'The AI service did not answer. Start it, or check that ' +
      `${baseUrl} points to where it is running, then check again — ` +
      'no restart of this app is needed, and documents sync ' +
      'automatically once it is back.'
  } else {
    // Newer backend, but no usable mode: cover both fixes honestly
    // instead of guessing which one applies.
    title = 'The APIScope AI service is unavailable'
    summary = 'The APIScope AI service is unavailable — check the application logs.'
    guidance =
      'Check the application logs for why. In embedded mode the AI ' +
      'service starts automatically and needs Python 3.11 or newer; ' +
      `in external mode, start the AI service yourself or check ${baseUrl}.`
  }
  const detail = backendDetail(aiService, `${title} ${guidance}`)
  return {
    kind: 'unavailable',
    tone: 'error',
    title,
    summary,
    message: detail ? `${detail} ${guidance}` : guidance,
  }
}

function disabledCopy(aiService) {
  const modeProperty = CONFIG_PROPERTIES.aiServiceMode
  const title = 'AI features are turned off in this app'
  let summary
  let guidance
  if (aiService.mode === 'disabled' || aiService.enabled !== false) {
    // mode=disabled, or a disabled state with no enabled=false to blame.
    summary =
      aiService.mode === 'disabled'
        ? `AI features are turned off (${modeProperty}=disabled).`
        : 'AI features are turned off in this app.'
    guidance =
      (aiService.mode === 'disabled'
        ? `This app set ${modeProperty}=disabled. `
        : '') +
      'Set ' +
      `${modeProperty}=embedded to start the AI service automatically ` +
      '(needs Python 3.11 or newer), or ' +
      `${modeProperty}=external to use a separately running AI ` +
      'service, then restart this app.'
  } else {
    // Older backend: only the enabled flag existed.
    summary =
      `AI features are turned off (${CONFIG_PROPERTIES.aiServiceEnabled}=false).`
    guidance =
      `This app set ${CONFIG_PROPERTIES.aiServiceEnabled}=false. ` +
      'Set it to true and restart this app to turn AI features back on.'
  }
  const detail = backendDetail(aiService, `${title} ${guidance}`)
  return {
    kind: 'disabled',
    tone: 'error',
    title,
    summary,
    message: detail ? `${detail} ${guidance}` : guidance,
  }
}

/**
 * Copy for a known aiService block, or null when AI features can work
 * (reachable, or an older backend that does not report the block).
 * Defensive about contradictory fields: disabled configuration wins,
 * then a reachable service is usable whatever a stale state says.
 */
export function describeAiService(aiService) {
  if (!aiService || typeof aiService !== 'object') return null
  if (aiService.mode === 'disabled' || aiService.enabled === false) {
    return disabledCopy(aiService)
  }
  if (aiService.reachable === true) return null
  if (aiService.state === 'starting') return startingCopy(aiService)
  if (
    aiService.enabled === true ||
    aiService.reachable === false ||
    aiService.state === 'unavailable' ||
    aiService.state === 'disabled'
  ) {
    return aiService.state === 'disabled'
      ? disabledCopy(aiService)
      : unavailableCopy(aiService)
  }
  return null
}

/**
 * { title, message } for a failed AI call (chat stream, mock data,
 * settings save). Uses the last known aiService block when it explains
 * the failure; otherwise — the service looked fine a moment ago, or
 * the backend is too old to report it — gives the conditional fix for
 * each mode instead of guessing. `serverMessage` is the backend's own
 * plain-English detail from the failed response, when it sent one.
 */
export function aiServiceErrorCopy(aiService, serverMessage) {
  const known = describeAiService(aiService)
  if (known) {
    const detail = sentence(serverMessage)
    const alreadySaid =
      detail &&
      `${known.title} ${known.message}`
        .toLowerCase()
        .includes(detail.replace(/[.!?…]$/, '').toLowerCase())
    return {
      title: known.title,
      message:
        detail && !alreadySaid ? `${detail} ${known.message}` : known.message,
    }
  }
  const detail = sentence(serverMessage)
  const guidance =
    'Check the AI service status above: in embedded mode it starts ' +
    'automatically and needs Python 3.11 or newer (the application ' +
    'logs say why it failed); in external mode, start the AI service ' +
    `or check ${CONFIG_PROPERTIES.aiServiceBaseUrl}; if AI features ` +
    `are turned off, check ${CONFIG_PROPERTIES.aiServiceMode}.`
  return {
    title: 'The AI service is not reachable',
    message: detail ? `${detail} ${guidance}` : guidance,
  }
}
