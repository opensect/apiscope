import { Ban, Lock, Server } from 'lucide-react'

/**
 * Optional scanner-metadata badges, shared by Explorer, the API Testing
 * picker/form and Flow Tracer: Deprecated, Auth required, and the service
 * name when the backend reports one. Absent fields render nothing, so
 * older backends are unaffected. Icon + text, never colour alone.
 */
export default function EndpointBadges({ endpoint, showService = false }) {
  if (!endpoint) return null
  const badges = []
  if (endpoint.deprecated) {
    badges.push(
      <span
        key="deprecated"
        title="This endpoint is marked deprecated — prefer its replacement if one exists"
        className="inline-flex shrink-0 items-center gap-1 rounded-md border border-amber-500/40 bg-amber-500/10 px-2 py-0.5 text-xs font-semibold text-amber-200"
      >
        <Ban size={12} aria-hidden="true" /> Deprecated
      </span>,
    )
  }
  if (endpoint.authRequired) {
    badges.push(
      <span
        key="auth"
        title="This endpoint requires authentication — set a bearer token before calling it"
        className="inline-flex shrink-0 items-center gap-1 rounded-md border border-sky-500/40 bg-sky-500/10 px-2 py-0.5 text-xs font-semibold text-sky-200"
      >
        <Lock size={12} aria-hidden="true" /> Auth required
      </span>,
    )
  }
  if (showService && endpoint.serviceName) {
    badges.push(
      <span
        key="service"
        title={`Service: ${endpoint.serviceName}`}
        className="inline-flex shrink-0 items-center gap-1 rounded-md border border-line-strong bg-white/5 px-2 py-0.5 text-xs font-semibold text-slate-200"
      >
        <Server size={12} aria-hidden="true" /> {endpoint.serviceName}
      </span>,
    )
  }
  if (badges.length === 0) return null
  return <span className="inline-flex flex-wrap items-center gap-1.5">{badges}</span>
}
