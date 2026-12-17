import { DetailShell, EndpointLinks } from './DetailPanel'

/**
 * Detail panel for an endpoint sub-node of an expanded service: which
 * service/controller owns it, and a jump into the API Explorer.
 */
export default function EndpointNodeDetail({ endpoint, serviceLabel, onOpenEndpoint, onClose }) {
  return (
    <DetailShell
      title={`${endpoint.httpMethod ?? endpoint.method ?? ''} ${endpoint.path ?? ''}`.trim()}
      subtitle={serviceLabel ? `Endpoint of ${serviceLabel}` : 'Endpoint'}
      onClose={onClose}
    >
      <dl className="space-y-1.5 text-sm text-slate-300">
        {endpoint.controllerName && (
          <div className="flex gap-2">
            <dt className="w-28 shrink-0 text-slate-400">Controller</dt>
            <dd className="font-mono break-all text-slate-100">{endpoint.controllerName}</dd>
          </div>
        )}
        {endpoint.description && (
          <div className="flex gap-2">
            <dt className="w-28 shrink-0 text-slate-400">Description</dt>
            <dd className="text-slate-100">{endpoint.description}</dd>
          </div>
        )}
        {(endpoint.authRequired || endpoint.deprecated) && (
          <div className="flex gap-2">
            <dt className="w-28 shrink-0 text-slate-400">Notes</dt>
            <dd className="text-slate-100">
              {[endpoint.authRequired && 'Requires authentication', endpoint.deprecated && 'Deprecated']
                .filter(Boolean)
                .join(' · ')}
            </dd>
          </div>
        )}
      </dl>
      <div className="mt-4">
        <EndpointLinks
          endpoints={[
            {
              method: endpoint.httpMethod ?? endpoint.method,
              path: endpoint.path,
              serviceName: endpoint.serviceName ?? serviceLabel ?? undefined,
            },
          ]}
          onOpenEndpoint={onOpenEndpoint}
        />
      </div>
      <p className="mt-3 text-sm leading-relaxed text-slate-400">
        Traffic numbers for this endpoint are on the Traffic tab; the full
        request/response detail is in the API Explorer.
      </p>
    </DetailShell>
  )
}
