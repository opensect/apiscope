import { useId } from 'react'
import { AlertTriangle, FileUp, KeyRound, Plus, X } from 'lucide-react'
import MethodBadge from '../MethodBadge'
import EndpointBadges from '../EndpointBadges'
import { Notice } from '../Notice'
import { BODY_METHODS } from '../../api/tryItApi'
import ParamFields, { SecretBadge } from './ParamFields'
import { isSecretName } from '../../utils/secretName'

const inputClass =
  'w-full rounded-lg border border-line-strong bg-ink-800 px-3 py-2 font-mono text-sm text-slate-100 placeholder:text-slate-400 focus:border-violet-500/60'
const labelClass = 'text-xs font-semibold tracking-widest text-slate-300 uppercase'

/**
 * Every input of the selected endpoint, all editable: path params,
 * required/optional query params, header rows (add/remove), and the JSON
 * body pre-filled with the field structure when the backend provides it.
 */
export default function RequestForm({
  endpoint, pathParams, setPathParam, queryParams, setQueryParam,
  cookieParams, setCookieParam,
  headerRows, updateHeaderRow, addHeaderRow, removeHeaderRow, body, setBody,
  disabled = false,
}) {
  const uid = useId()
  const needsBody = BODY_METHODS.has(endpoint.httpMethod)
  const bodyFields = Array.isArray(endpoint.requestBodyFields)
    ? endpoint.requestBodyFields
    : []

  const bodyInvalidJson = (() => {
    if (!needsBody || !body.trim()) return false
    try {
      JSON.parse(body)
      return false
    } catch {
      return true
    }
  })()
  const bodyHasSecretKeys = needsBody && isSecretName(body)
  const isMultipart = (endpoint.consumes ?? []).some((mediaType) =>
    mediaType.toLowerCase().includes('multipart/form-data'),
  )

  return (
    <fieldset disabled={disabled} className="flex min-w-0 flex-col gap-5 border-0 p-0 m-0">
      <legend className="sr-only">Test request inputs</legend>
      <div>
        <p className="flex flex-wrap items-center gap-2.5">
          <MethodBadge method={endpoint.httpMethod} size="lg" />
          <code className="font-mono text-[15px] break-all text-white">{endpoint.path}</code>
          <EndpointBadges endpoint={endpoint} showService />
        </p>
        {endpoint.description && (
          <p className="mt-2 text-sm leading-relaxed text-slate-300">{endpoint.description}</p>
        )}
        <p className="mt-1.5 font-mono text-xs text-slate-400">
          {endpoint.controllerName}
          {endpoint.methodName ? `.${endpoint.methodName}()` : ''}
          {endpoint.responseType ? ` → returns ${endpoint.responseType}` : ''}
        </p>
      </div>

      <ParamFields
        title="Path parameters"
        hint="Values that go into the URL itself."
        names={endpoint.pathParams}
        values={pathParams}
        onChange={setPathParam}
        prefix="path"
        uid={uid}
      />
      <ParamFields
        title="Query parameters"
        names={endpoint.requiredQueryParams}
        values={queryParams}
        onChange={setQueryParam}
        prefix="query"
        required
        uid={uid}
      />
      <ParamFields
        title="Cookie parameters"
        hint="Sent together as one Cookie header."
        names={(endpoint.cookieParams ?? []).map((param) => param.name)}
        requiredNames={(endpoint.cookieParams ?? [])
          .filter((param) => param.required)
          .map((param) => param.name)}
        values={cookieParams}
        onChange={setCookieParam}
        prefix="cookie"
        uid={uid}
      />
      <ParamFields
        title="Optional query parameters"
        names={endpoint.optionalQueryParams}
        values={queryParams}
        onChange={setQueryParam}
        prefix="query"
        uid={uid}
      />

      <fieldset>
        <legend className={labelClass}>Headers</legend>
        <p className="mt-1 text-xs text-slate-400">
          Sent with the request. Your bearer token (above) is added as
          Authorization unless you set that header here yourself.
        </p>
        <div className="mt-2 flex flex-col gap-2">
          {headerRows.map((row) => (
            <div key={row.id} className="flex flex-wrap items-center gap-2">
              <label htmlFor={`${uid}-header-name-${row.id}`} className="sr-only">
                Header name
              </label>
              <input
                id={`${uid}-header-name-${row.id}`}
                value={row.name}
                onChange={(event) => updateHeaderRow(row.id, { name: event.target.value })}
                placeholder="Header-Name"
                className={`${inputClass} min-w-40 flex-1 sm:max-w-56`}
              />
              <label htmlFor={`${uid}-header-value-${row.id}`} className="sr-only">
                Value for header {row.name || '(unnamed)'}
              </label>
              <input
                id={`${uid}-header-value-${row.id}`}
                type={isSecretName(row.name) ? 'password' : 'text'}
                autoComplete="off"
                value={row.value}
                onChange={(event) => updateHeaderRow(row.id, { value: event.target.value })}
                placeholder="value"
                className={`${inputClass} min-w-40 flex-1`}
              />
              {(endpoint.headerParams ?? []).some(
                (param) =>
                  param.required &&
                  param.name.toLowerCase() === row.name.trim().toLowerCase(),
              ) && (
                <span className="shrink-0 text-xs font-semibold text-red-300">
                  * required header
                </span>
              )}
              {isSecretName(row.name) && <SecretBadge />}
              <button
                type="button"
                onClick={() => removeHeaderRow(row.id)}
                aria-label={`Remove header ${row.name || '(unnamed)'}`}
                className="shrink-0 rounded-lg p-2 text-slate-300 transition-colors hover:bg-white/10 hover:text-red-300"
              >
                <X size={15} aria-hidden="true" />
              </button>
            </div>
          ))}
        </div>
        <button
          type="button"
          onClick={addHeaderRow}
          className="mt-2 inline-flex items-center gap-1.5 rounded-lg border border-line-strong bg-ink-800 px-3 py-1.5 text-sm font-semibold text-slate-200 transition-colors hover:border-violet-500/50 hover:text-white"
        >
          <Plus size={14} aria-hidden="true" /> Add header
        </button>
      </fieldset>

      {isMultipart && (
        <Notice tone="warning" icon={FileUp} title="File upload is not supported in the tester yet">
          <p>
            This endpoint consumes{' '}
            <code className="font-mono">multipart/form-data</code>. The tester
            sends JSON/text bodies only, so a request sent from here goes{' '}
            <strong>without any file</strong> and will likely be rejected. Use
            a tool like curl or Postman for file uploads; the other fields on
            this form still work.
          </p>
        </Notice>
      )}

      {needsBody && (
        <div>
          <label htmlFor={`${uid}-body`} className={labelClass}>
            Request body (JSON)
            {endpoint.requestBodyType && (
              <span className="ml-2 font-mono tracking-normal text-slate-300 normal-case">
                {endpoint.requestBodyType}
              </span>
            )}
          </label>
          {bodyFields.length > 0 ? (
            <p className="mt-1 text-xs text-slate-400">
              Fields:{' '}
              {bodyFields
                .map(
                  (f) =>
                    `${f.name}${f.type ? ` (${f.type})` : ''}` +
                    `${f.required ? ' — required' : ''}` +
                    `${f.constraints?.length ? ` [${f.constraints.join(', ')}]` : ''}`,
                )
                .join(', ')}
            </p>
          ) : (
            endpoint.requestBodyType && (
              <p className="mt-1 text-xs text-slate-400">
                Field structure is not known for {endpoint.requestBodyType} — write
                the JSON yourself, or generate mock data.
              </p>
            )
          )}
          <textarea
            id={`${uid}-body`}
            value={body}
            onChange={(event) => setBody(event.target.value)}
            rows={9}
            spellCheck={false}
            placeholder={'{\n  \n}'}
            className="mt-2 w-full resize-y rounded-lg border border-line-strong bg-ink-950 px-3 py-2.5 font-mono text-sm text-emerald-200 placeholder:text-slate-400 focus:border-violet-500/60"
          />
          {bodyInvalidJson && (
            <p role="status" className="mt-2 flex items-center gap-2 text-xs font-medium text-amber-200">
              <AlertTriangle size={13} aria-hidden="true" />
              This does not look like valid JSON — it will be sent exactly as written.
            </p>
          )}
          {bodyHasSecretKeys && (
            <p className="mt-2 flex items-center gap-2 text-xs font-medium text-amber-200">
              <KeyRound size={13} aria-hidden="true" />
              Secret-looking fields (password/token/key) hold placeholders only —
              replace them with real test values before sending.
            </p>
          )}
        </div>
      )}
    </fieldset>
  )
}
