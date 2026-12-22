/** "Bearer <token>" header value, or null when no token is set. */
export function bearerHeader(token) {
  const trimmed = token?.trim()
  if (!trimmed) return null
  // The auth scheme is case-insensitive (RFC 9110): a pasted
  // "bearer <token>" / "BEARER <token>" must not gain a second prefix.
  return /^bearer\s+/i.test(trimmed) ? trimmed : `Bearer ${trimmed}`
}
