/**
 * Plain-English truncation for oversized bodies/messages: the UI caps
 * how much text it holds (see LIMITS in constants/config.js) and always
 * says so where the cut happens, never silently.
 */
export function truncationNotice(maxChars) {
  return (
    `[Truncated: this was longer than ${maxChars.toLocaleString()} ` +
    'characters, so only the first part is shown. The full content ' +
    'was not kept in the browser.]'
  )
}

/** Returns text unchanged, or cut to maxChars plus the notice. */
export function truncateWithNotice(text, maxChars) {
  if (typeof text !== 'string' || text.length <= maxChars) return text
  return `${text.slice(0, maxChars)}\n\n${truncationNotice(maxChars)}`
}
