import { KeyRound } from 'lucide-react'
import { isSecretName } from '../../utils/secretName'

/** Marks a secret-looking field's value as a placeholder, not a real secret. */
export function SecretBadge() {
  return (
    <span
      className="inline-flex shrink-0 items-center gap-1 rounded-md border border-amber-500/40 bg-amber-500/10 px-1.5 py-0.5 text-xs font-semibold text-amber-200"
      title="This looks like a secret field — any generated value is only a placeholder, replace it with a real test value"
    >
      <KeyRound size={11} aria-hidden="true" /> placeholder
    </span>
  )
}

/** One labelled group of editable parameter inputs (path or query). */
export default function ParamFields({
  title, hint, names, values, onChange, prefix, required, requiredNames, uid, disabled = false,
}) {
  if (!names?.length) return null
  return (
    <fieldset>
      <legend className="text-xs font-semibold tracking-widest text-slate-300 uppercase">
        {title}
        {required && (
          <span className="ml-2 tracking-normal text-red-300 normal-case">* required</span>
        )}
      </legend>
      {hint && <p className="mt-1 text-xs text-slate-400">{hint}</p>}
      <div className="mt-2 grid gap-3 sm:grid-cols-2">
        {names.map((name) => (
          <div key={name}>
            <label
              htmlFor={`${uid}-${prefix}-${name}`}
              className="mb-1 flex items-center gap-2 font-mono text-sm text-slate-300"
            >
              {prefix === 'path' ? `{${name}}` : prefix === 'query' ? `?${name}` : name}
              {requiredNames?.includes(name) && (
                <span className="text-red-300" aria-label="required">*</span>
              )}
              {isSecretName(name) && <SecretBadge />}
            </label>
            <input
              id={`${uid}-${prefix}-${name}`}
              type={isSecretName(name) ? 'password' : 'text'}
              autoComplete="off"
              disabled={disabled}
              value={values[name] ?? ''}
              onChange={(event) => onChange(name, event.target.value)}
              placeholder={name}
              className="w-full rounded-lg border border-line-strong bg-ink-800 px-3 py-2 font-mono text-sm text-slate-100 placeholder:text-slate-400 focus:border-violet-500/60 disabled:opacity-60"
            />
          </div>
        ))}
      </div>
    </fieldset>
  )
}
