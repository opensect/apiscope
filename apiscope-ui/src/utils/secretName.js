// Field/header names that look like secrets. Their values are masked in
// forms and blanked before anything is kept in session history.
//
// Two matching styles:
//  - substring terms that are unambiguous inside a longer name
//    (userPassword, refreshToken, sessionId, privateKey, ...);
//  - short terms (otp, pin) matched only as a whole word/token, so
//    innocent names like "shipping", "pinned" or "footpath" stay usable
//    while "otp", "otpCode", "user_pin" and "pinCode" are caught.
const SECRET_SUBSTRING =
  /password|passwd|token|secret|api[-_]?key|authorization|credential|cookie|session|jwt|bearer|private[-_]?key|signature/i
const SECRET_WORDS = new Set(['otp', 'pin'])

/** Splits a name into lowercase word tokens (camelCase + separators). */
function wordTokens(name) {
  return name
    .replace(/([a-z0-9])([A-Z])/g, '$1 $2')
    .replace(/([A-Z]+)([A-Z][a-z])/g, '$1 $2')
    .split(/[^a-zA-Z0-9]+/)
    .filter(Boolean)
    .map((token) => token.toLowerCase())
}

/** True for field/header names that look like secrets. */
export function isSecretName(name) {
  const text = name ?? ''
  if (SECRET_SUBSTRING.test(text)) return true
  return wordTokens(text).some((token) => SECRET_WORDS.has(token))
}
