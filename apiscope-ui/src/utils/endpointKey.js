/**
 * Stable identity for one scanned endpoint. Method+path alone is NOT
 * unique — different controllers (or services) can expose the same
 * method+path, and both must stay visible and selectable distinctly.
 */
export function endpointKey(endpoint) {
  return [
    endpoint.serviceName ?? '',
    endpoint.controllerName ?? '',
    endpoint.methodName ?? '',
    endpoint.httpMethod ?? '',
    endpoint.path ?? '',
  ].join('|')
}
