/** "Bearer <token>" header value, or null when no token is set. */
export function bearerHeader(token) {
  const trimmed = token?.trim()
  if (!trimmed) return null
  return trimmed.startsWith('Bearer ') ? trimmed : `Bearer ${trimmed}`
}
