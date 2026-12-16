/** Display name for an endpoint's owning service. */
export function endpointService(endpoint, localServiceName) {
  return endpoint?.serviceName || localServiceName || 'Local service'
}

/**
 * True when an endpoint belongs to this app (so execute/try-it, which call
 * this app itself, are meaningful). Peer endpoints are for browsing, chat
 * and mock generation; executing them here would call the wrong service.
 */
export function isLocalEndpoint(endpoint, localServiceName) {
  if (!endpoint?.serviceName) return true
  if (!localServiceName) return false
  return endpoint.serviceName === localServiceName
}
