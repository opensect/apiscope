import { useId, useState } from 'react'
import { AlertTriangle, CheckCircle2, ChevronDown, ChevronRight, Loader2, Play, XCircle } from 'lucide-react'
import { useTryIt } from '../hooks/useTryIt'
import { BODY_METHODS, tryItUrl } from '../api/tryItApi'
import { extractPathParams, missingRequired } from '../utils/pathParams'
import { isSecretName } from '../utils/secretName'
import { httpStatusLabel } from '../utils/errors'
import CopyButton from './CopyButton'

const inputClass =
  'rounded-lg border border-line-strong bg-ink-800 px-3 py-2 font-mono text-sm text-slate-100 placeholder:text-slate-400 focus:border-violet-500/60 disabled:opacity-60'
const labelClass = 'text-xs font-semibold tracking-widest text-slate-400 uppercase'

function ParamInputs({ title, hint, params, values, onChange, prefix, required }) {
  const uid = useId()
  if (params.length === 0) return null
  return (
    <fieldset className="border-b border-line px-4 py-3">
      <legend className="sr-only">{title}</legend>
      <p className={labelClass} aria-hidden="true">
        {title}
        {required && <span className="ml-2 tracking-normal text-red-300 normal-case">* required</span>}
      </p>
      {hint && <p className="mt-1 text-xs text-slate-400">{hint}</p>}
      <div className="mt-2.5 flex flex-wrap gap-3">
        {params.map((param) => (
          <div key={param} className="flex items-center gap-2">
            <label htmlFor={`${uid}-${prefix}-${param}`} className="font-mono text-sm text-slate-300">
              {prefix === 'path' ? `{${param}}` : `?${param}`}
            </label>
            <input
              id={`${uid}-${prefix}-${param}`}
              type={isSecretName(param) ? 'password' : 'text'}
              autoComplete="off"
              value={values[param] || ''}
              onChange={(event) => onChange(param, event.target.value)}
              placeholder={param}
              className={`${inputClass} w-36`}
            />
          </div>
        ))}
      </div>
    </fieldset>
  )
}

/**
 * "Try it out": sends a real request to this endpoint in the host app and
 * shows the response. Network failures and error statuses are explained in
 * plain English above the raw body.
 */
export default function TryItPanel({ endpoint, token }) {
  const {
    body, setBody, pathParams, setPathParam,
    queryParams, setQueryParam, response, loading, execute,
  } = useTryIt(endpoint, token)
  const [showOptional, setShowOptional] = useState(false)
  const bodyId = useId()

  const pathParamNames = extractPathParams(endpoint.path)
  const requiredParams = endpoint.requiredQueryParams ?? []
  const optionalParams = endpoint.optionalQueryParams ?? []
  const needsBody = BODY_METHODS.has(endpoint.httpMethod)

  const missing = missingRequired({
    path: endpoint.path,
    pathParams,
    requiredQueryParams: requiredParams,
    queryParams,
  })
  // Exact URL that will be called: encoded values, context prefix.
  const previewUrl = tryItUrl(endpoint.path, pathParams, queryParams)

  const bodyLooksInvalidJson = (() => {
    if (!needsBody || !body.trim()) return false
    try {
      JSON.parse(body)
      return false
    } catch {
      return true
    }
  })()

  return (
    <div className="mt-4 overflow-hidden rounded-xl border border-line bg-ink-900">
      <p className="border-b border-line px-4 py-2.5 text-xs text-slate-300">
        This sends a <strong className="text-slate-100">real request</strong> to your app
        {endpoint.httpMethod !== 'GET' &&
          ' — it can create, change or delete data, exactly like a normal API call.'}
        {token ? ' Your bearer token will be included.' : ''}
      </p>

      <ParamInputs
        title="Path parameters"
        hint="Values that go into the URL itself."
        params={pathParamNames}
        values={pathParams}
        onChange={setPathParam}
        prefix="path"
      />
      <ParamInputs
        title="Query parameters"
        params={requiredParams}
        values={queryParams}
        onChange={setQueryParam}
        prefix="query"
        required
      />

      {optionalParams.length > 0 && (
        <div className="border-b border-line px-4 py-3">
          <button
            type="button"
            onClick={() => setShowOptional((value) => !value)}
            aria-expanded={showOptional}
            className="inline-flex items-center gap-1.5 text-xs font-semibold tracking-widest text-slate-300 uppercase transition-colors hover:text-white"
          >
            {showOptional ? (
              <ChevronDown size={14} aria-hidden="true" />
            ) : (
              <ChevronRight size={14} aria-hidden="true" />
            )}
            Optional parameters
            <span className="font-normal tracking-normal text-slate-400 normal-case">
              ({optionalParams.join(', ')})
            </span>
          </button>
          {showOptional && (
            <div className="mt-2.5 flex flex-wrap gap-3">
              {optionalParams.map((param) => (
                <div key={param} className="flex items-center gap-2">
                  <label htmlFor={`${bodyId}-query-${param}`} className="font-mono text-sm text-slate-300">
                    ?{param}
                  </label>
                  <input
                    id={`${bodyId}-query-${param}`}
                    value={queryParams[param] || ''}
                    onChange={(event) => setQueryParam(param, event.target.value)}
                    placeholder={`${param} (optional)`}
                    className={`${inputClass} w-40`}
                  />
                </div>
              ))}
            </div>
          )}
        </div>
      )}

      {needsBody && (
        <div className="border-b border-line px-4 py-3">
          <label htmlFor={bodyId} className={labelClass}>
            Request body (JSON)
            {endpoint.requestBodyType && (
              <span className="ml-2 font-mono tracking-normal text-slate-300 normal-case">
                {endpoint.requestBodyType}
              </span>
            )}
          </label>
          <textarea
            id={bodyId}
            value={body}
            onChange={(event) => setBody(event.target.value)}
            rows={5}
            spellCheck={false}
            placeholder={'{\n  \n}'}
            className="mt-2 w-full resize-y rounded-lg border border-line-strong bg-ink-950 px-3 py-2.5 font-mono text-sm text-emerald-200 placeholder:text-slate-400 focus:border-violet-500/60"
          />
          {bodyLooksInvalidJson && (
            <p role="status" className="mt-2 flex items-center gap-2 text-xs font-medium text-amber-200">
              <AlertTriangle size={13} aria-hidden="true" />
              This does not look like valid JSON — it will be sent exactly as written.
            </p>
          )}
        </div>
      )}

      <div className="flex flex-wrap items-center gap-3 px-4 py-3">
        <code className="min-w-0 flex-1 truncate font-mono text-sm text-slate-300" title={previewUrl}>
          <span className="font-bold text-violet-300">{endpoint.httpMethod}</span> {previewUrl}
        </code>
        <button
          type="button"
          onClick={execute}
          disabled={loading || missing.length > 0}
          className="inline-flex shrink-0 items-center gap-2 rounded-lg bg-violet-600 px-4 py-2 text-sm font-semibold text-white shadow-sm shadow-violet-950/50 transition-colors hover:bg-violet-500 disabled:cursor-not-allowed disabled:opacity-60"
        >
          {loading ? (
            <>
              <Loader2 size={15} className="animate-spin" aria-hidden="true" /> Sending…
            </>
          ) : (
            <>
              <Play size={15} aria-hidden="true" /> Execute
            </>
          )}
        </button>
      </div>

      {missing.length > 0 && (
        <p role="status" className="border-t border-line px-4 py-2.5 text-sm font-medium text-amber-200">
          Fill in {missing.join(', ')} before executing — required
          parameters are never sent as their placeholder names.
        </p>
      )}

      {response && (
        <div className="border-t border-line bg-ink-950 px-4 py-3">
          <div className="mb-2 flex flex-wrap items-center gap-2">
            {response.ok ? (
              <CheckCircle2 size={16} className="text-emerald-300" aria-hidden="true" />
            ) : (
              <XCircle size={16} className="text-red-300" aria-hidden="true" />
            )}
            <p className="text-sm font-semibold text-slate-100">
              Response —{' '}
              <span className={response.ok ? 'text-emerald-300' : 'text-red-300'}>
                {httpStatusLabel(response.status)}
              </span>
            </p>
            <span className="ml-auto">
              <CopyButton text={response.body} label="Copy response" />
            </span>
          </div>
          {response.status === 0 ? (
            <p className="mb-2 text-sm text-red-200">
              No response arrived — the request never completed.
            </p>
          ) : !response.ok ? (
            <p className="mb-2 text-sm text-slate-300">
              The endpoint answered with an error status. The body below is exactly
              what it sent back.
            </p>
          ) : null}
          <pre className="scrollbar-thin max-h-72 overflow-auto font-mono text-[13px] leading-relaxed whitespace-pre-wrap text-slate-200">
            {response.body || '(empty response body)'}
          </pre>
        </div>
      )}
    </div>
  )
}
