/**
 * Path-template helpers shared by Try It, Flow Tracer, Request Flow and
 * API Testing. Parameter names may contain hyphens etc. ({user-id}), and
 * a name may appear more than once in one path — every occurrence is
 * filled, URL-encoded, exactly as it will be sent.
 */

/** Unique {name} placeholders in a path template, in order. */
export function extractPathParams(path) {
  const names = []
  for (const match of String(path ?? '').matchAll(/\{([^{}]+)\}/g)) {
    if (!names.includes(match[1])) names.push(match[1])
  }
  return names
}

/**
 * Fills every {name} occurrence with its encoded value. Missing values
 * keep the {name} placeholder (callers block sending and list them).
 */
export function fillPath(path, values = {}) {
  return String(path ?? '').replace(/\{([^{}]+)\}/g, (whole, name) => {
    const value = values[name]
    return value == null || value === '' ? whole : encodeURIComponent(value)
  })
}

const isBlank = (value) => value == null || String(value).trim() === ''

/**
 * Required inputs still blank, as display labels like "{id}" / "?q" /
 * "header X-Key" / "cookie session". Empty array means safe to send.
 */
export function missingRequired({
  path,
  pathParams = {},
  requiredQueryParams = [],
  queryParams = {},
  requiredHeaders = [],
  headerValues = {},
  requiredCookies = [],
  cookieParams = {},
} = {}) {
  const missing = []
  for (const name of extractPathParams(path)) {
    if (isBlank(pathParams[name])) missing.push(`{${name}}`)
  }
  for (const name of requiredQueryParams ?? []) {
    if (isBlank(queryParams[name])) missing.push(`?${name}`)
  }
  const headerByLower = new Map(
    Object.entries(headerValues).map(([name, value]) => [name.toLowerCase(), value]),
  )
  for (const name of requiredHeaders ?? []) {
    if (isBlank(headerByLower.get(String(name).toLowerCase()))) {
      missing.push(`header ${name}`)
    }
  }
  for (const name of requiredCookies ?? []) {
    if (isBlank(cookieParams[name])) missing.push(`cookie ${name}`)
  }
  return missing
}
