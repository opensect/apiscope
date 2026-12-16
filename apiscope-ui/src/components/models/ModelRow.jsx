import { Binary, Bot, CheckCircle2 } from 'lucide-react'
import CopyButton from '../CopyButton'

/**
 * One available model: display name, exact config id with copy button,
 * chat/embedding capability badges, token limits, description, and a
 * "configured" marker when this app already uses it. Values come from
 * the backend payload only — nothing provider-specific is hardcoded.
 */

function formatLimit(value) {
  return value == null ? null : value.toLocaleString()
}

function Badge({ icon: Icon, children, tone = 'neutral' }) {
  const tones = {
    neutral: 'border-line-strong bg-ink-800 text-slate-200',
    ok: 'border-emerald-500/40 bg-emerald-500/10 text-emerald-200',
  }
  return (
    <span
      className={`inline-flex items-center gap-1 rounded-full border px-2 py-0.5 text-xs font-medium ${tones[tone]}`}
    >
      <Icon size={12} aria-hidden="true" />
      {children}
    </span>
  )
}

export default function ModelRow({ model }) {
  const inputLimit = formatLimit(model.inputTokenLimit)
  const outputLimit = formatLimit(model.outputTokenLimit)
  const limits = [
    inputLimit ? `input ${inputLimit} tokens` : null,
    outputLimit ? `output ${outputLimit} tokens` : null,
  ]
    .filter(Boolean)
    .join(' · ')

  return (
    <li className="rounded-xl border border-line bg-ink-850 px-4 py-3">
      <div className="flex flex-wrap items-center gap-2">
        <span className="font-semibold text-slate-100">{model.displayName}</span>
        {model.chat && <Badge icon={Bot}>Chat</Badge>}
        {model.embedding && <Badge icon={Binary}>Embedding</Badge>}
        {model.configuredChat && (
          <Badge icon={CheckCircle2} tone="ok">
            Configured for chat
          </Badge>
        )}
        {model.configuredEmbedding && (
          <Badge icon={CheckCircle2} tone="ok">
            Configured for embeddings
          </Badge>
        )}
      </div>
      <div className="mt-1.5 flex flex-wrap items-center gap-1">
        <code className="rounded bg-ink-800 px-2 py-0.5 font-mono text-xs text-violet-200">
          {model.id}
        </code>
        <CopyButton text={model.id} label="Copy model id" />
        {limits && <span className="text-xs text-slate-400">{limits}</span>}
      </div>
      {model.description && (
        <p className="mt-1.5 text-sm leading-relaxed text-slate-300">
          {model.description}
        </p>
      )}
      {model.supportedMethods.length > 0 && (
        <p className="mt-1 text-xs text-slate-500">
          Supports: {model.supportedMethods.join(', ')}
        </p>
      )}
    </li>
  )
}
