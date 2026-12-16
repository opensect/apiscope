import { ArrowRight } from 'lucide-react'

function IoRow({ label, hint, children }) {
  return (
    <div className="flex flex-col gap-1.5 bg-ink-850 px-4 py-3 sm:flex-row sm:items-start sm:gap-4">
      <div className="w-44 shrink-0">
        <p className="text-xs font-semibold tracking-widest text-slate-300 uppercase">{label}</p>
        {hint && <p className="mt-0.5 text-xs text-slate-400">{hint}</p>}
      </div>
      <div className="flex min-w-0 flex-wrap items-center gap-1.5">{children}</div>
    </div>
  )
}

function Chip({ className, children }) {
  return (
    <span className={`rounded-md border px-2 py-0.5 font-mono text-[13px] ${className}`}>
      {children}
    </span>
  )
}

/**
 * DTO fields (request body or response) with types, required flags and
 * constraints; nested DTO fields render indented under their parent.
 */
function FieldList({ fields }) {
  return (
    <ul className="flex w-full flex-col gap-1 pt-1">
      {fields.map((field) => (
        <li key={field.name} className="font-mono text-[13px] text-slate-200">
          {field.name}
          {field.type && <span className="text-slate-400"> : {field.type}</span>}
          {field.required && (
            <span className="ml-2 font-sans text-xs font-semibold text-red-300">
              required
            </span>
          )}
          {field.constraints?.length > 0 && (
            <span className="ml-2 font-sans text-xs text-amber-200">
              {field.constraints.join(', ')}
            </span>
          )}
          {field.fields?.length > 0 && (
            <div className="pl-4">
              <FieldList fields={field.fields} />
            </div>
          )}
        </li>
      ))}
    </ul>
  )
}

const paramChip = (param, prefix) => (
  <Chip
    key={param.name}
    className={
      param.required
        ? 'border-sky-500/40 bg-sky-500/10 text-sky-200'
        : 'border-line-strong bg-white/5 text-slate-300'
    }
  >
    {prefix}
    {param.name}
    {param.required ? ' *' : ''}
  </Chip>
)

/**
 * Inputs & outputs of one endpoint, including the additive scanner
 * metadata when present: consumes/produces media types, header and cookie
 * parameters, and request-body/response fields with types, required flags
 * and constraints. Every field is optional — older backends render the
 * subset they provide.
 */
export default function EndpointMeta({ endpoint }) {
  const bodyFields = Array.isArray(endpoint.requestBodyFields)
    ? endpoint.requestBodyFields
    : []
  const responseFields = Array.isArray(endpoint.responseFields)
    ? endpoint.responseFields
    : []
  const hasAny =
    endpoint.pathParams?.length > 0 ||
    endpoint.requiredQueryParams?.length > 0 ||
    endpoint.optionalQueryParams?.length > 0 ||
    endpoint.headerParams?.length > 0 ||
    endpoint.cookieParams?.length > 0 ||
    endpoint.consumes?.length > 0 ||
    endpoint.produces?.length > 0 ||
    endpoint.requestBodyType ||
    bodyFields.length > 0 ||
    endpoint.responseType ||
    responseFields.length > 0

  return (
    <div className="mt-3 overflow-hidden rounded-xl border border-line">
      <p className="border-b border-line bg-ink-900 px-4 py-2.5 text-xs font-semibold tracking-widest text-slate-300 uppercase">
        Inputs &amp; outputs
      </p>
      {!hasAny ? (
        <p className="bg-ink-850 px-4 py-3 text-sm text-slate-300">
          No parameters, request body or response type were detected for this
          endpoint.
        </p>
      ) : (
        <div className="divide-y divide-line">
          {endpoint.pathParams?.length > 0 && (
            <IoRow label="Path parameters" hint="Part of the URL">
              {endpoint.pathParams.map((param) => (
                <Chip key={param} className="border-amber-500/40 bg-amber-500/10 text-amber-200">
                  {`{${param}}`}
                </Chip>
              ))}
            </IoRow>
          )}
          {endpoint.requiredQueryParams?.length > 0 && (
            <IoRow label="Required query" hint="Must be sent as ?name=value">
              {endpoint.requiredQueryParams.map((param) => (
                <Chip key={param} className="border-sky-500/40 bg-sky-500/10 text-sky-200">
                  ?{param}
                </Chip>
              ))}
            </IoRow>
          )}
          {endpoint.optionalQueryParams?.length > 0 && (
            <IoRow label="Optional query" hint="May be sent as ?name=value">
              {endpoint.optionalQueryParams.map((param) => (
                <Chip key={param} className="border-line-strong bg-white/5 text-slate-300">
                  ?{param}
                </Chip>
              ))}
            </IoRow>
          )}
          {endpoint.headerParams?.length > 0 && (
            <IoRow label="Header parameters" hint="* = required header">
              {endpoint.headerParams.map((param) => paramChip(param, ''))}
            </IoRow>
          )}
          {endpoint.cookieParams?.length > 0 && (
            <IoRow label="Cookie parameters" hint="* = required cookie">
              {endpoint.cookieParams.map((param) => paramChip(param, ''))}
            </IoRow>
          )}
          {endpoint.consumes?.length > 0 && (
            <IoRow label="Consumes" hint="Request media types">
              {endpoint.consumes.map((mediaType) => (
                <Chip key={mediaType} className="border-emerald-500/40 bg-emerald-500/10 text-emerald-200">
                  {mediaType}
                </Chip>
              ))}
            </IoRow>
          )}
          {(endpoint.requestBodyType || bodyFields.length > 0) && (
            <IoRow label="Request body" hint="JSON type expected">
              {endpoint.requestBodyType && (
                <Chip className="border-emerald-500/40 bg-emerald-500/10 text-emerald-200">
                  {endpoint.requestBodyType}
                </Chip>
              )}
              {bodyFields.length > 0 && <FieldList fields={bodyFields} />}
            </IoRow>
          )}
          {endpoint.produces?.length > 0 && (
            <IoRow label="Produces" hint="Response media types">
              {endpoint.produces.map((mediaType) => (
                <Chip key={mediaType} className="border-violet-500/40 bg-violet-500/10 text-violet-200">
                  {mediaType}
                </Chip>
              ))}
            </IoRow>
          )}
          {(endpoint.responseType || responseFields.length > 0) && (
            <IoRow label="Response" hint="Type returned">
              <ArrowRight size={13} className="text-slate-400" aria-hidden="true" />
              {endpoint.responseType && (
                <Chip className="border-violet-500/40 bg-violet-500/10 text-violet-200">
                  {endpoint.responseType}
                </Chip>
              )}
              {responseFields.length > 0 && <FieldList fields={responseFields} />}
            </IoRow>
          )}
        </div>
      )}
    </div>
  )
}
