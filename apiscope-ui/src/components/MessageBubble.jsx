import ReactMarkdown from 'react-markdown'
import {
  AlertCircle, AlertTriangle, BookOpen, Bot, Code2, FlaskConical, RotateCcw, User,
} from 'lucide-react'
import CopyButton from './CopyButton'
import MethodBadge from './MethodBadge'

function MarkdownCode({ children, className, node: _node, ...props }) {
  const code = String(children)
  // Fenced blocks carry a language class and/or a trailing newline.
  // Inline code that merely contains a soft newline must stay a <code>
  // (a <div> inside the surrounding <p> would be invalid HTML).
  const isInline = !/language-/.test(className ?? '') && !code.endsWith('\n')
  if (isInline) {
    return (
      <code
        className="rounded-md border border-line bg-ink-950 px-1.5 py-0.5 font-mono text-[13px] whitespace-pre-wrap text-violet-200"
        {...props}
      >
        {children}
      </code>
    )
  }
  const language = /language-(\w+)/.exec(className ?? '')?.[1]
  return (
    <div className="my-3 overflow-hidden rounded-xl border border-line">
      <div className="flex items-center justify-between border-b border-line bg-ink-950 px-3 py-1.5">
        <span className="inline-flex items-center gap-2 font-mono text-xs tracking-wide text-slate-400 uppercase">
          <Code2 size={13} aria-hidden="true" />
          {language ?? 'code'}
        </span>
        <CopyButton text={code.replace(/\n$/, '')} />
      </div>
      <pre className="overflow-x-auto bg-ink-950 p-4">
        <code className="font-mono text-[13px] leading-relaxed text-emerald-200" {...props}>
          {children}
        </code>
      </pre>
    </div>
  )
}

/** Flattens markdown children to plain text (for Assumption detection). */
function flattenText(node) {
  if (node == null || typeof node === 'boolean') return ''
  if (typeof node === 'string' || typeof node === 'number') return String(node)
  if (Array.isArray(node)) return node.map(flattenText).join('')
  if (typeof node === 'object' && node.props) return flattenText(node.props.children)
  return ''
}

const isAssumption = (children) =>
  /^\s*assumption\s*:/i.test(flattenText(children))

/** Amber callout for "Assumption: ..." lines — distinct, still sanitized. */
function AssumptionCallout({ children }) {
  return (
    <div className="my-2 flex items-start gap-2 rounded-lg border border-amber-500/40 bg-amber-500/10 px-3 py-2 text-amber-100">
      <AlertTriangle size={15} className="mt-0.5 shrink-0 text-amber-300" aria-hidden="true" />
      <span className="leading-relaxed">{children}</span>
    </div>
  )
}

const MARKDOWN_COMPONENTS = {
  code: MarkdownCode,
  p: ({ children }) =>
    isAssumption(children) ? (
      <AssumptionCallout>{children}</AssumptionCallout>
    ) : (
      <p className="mb-2 leading-relaxed last:mb-0">{children}</p>
    ),
  ul: ({ children }) => <ul className="mb-2 space-y-1.5">{children}</ul>,
  li: ({ children }) =>
    isAssumption(children) ? (
      <li className="list-none">
        <AssumptionCallout>{children}</AssumptionCallout>
      </li>
    ) : (
      <li className="flex items-start gap-2">
        <span className="mt-0.5 shrink-0 text-violet-300" aria-hidden="true">▸</span>
        <span>{children}</span>
      </li>
    ),
  ol: ({ children }) => <ol className="mb-2 list-decimal space-y-1 pl-5">{children}</ol>,
  strong: ({ children }) => <strong className="font-semibold text-white">{children}</strong>,
  // LLM output is untrusted: only http(s) links become links, always with
  // noopener noreferrer. javascript:/data:/etc. render as plain text.
  a: ({ children, href }) => {
    if (!/^https?:\/\//i.test(href ?? '')) return <span>{children}</span>
    return (
      <a
        href={href}
        target="_blank"
        rel="noopener noreferrer"
        className="font-medium text-violet-300 underline decoration-violet-500/50 underline-offset-2 hover:text-violet-200"
      >
        {children}
      </a>
    )
  },
  // Never load external images from LLM output (CSP + privacy): alt text only.
  img: ({ alt }) => (
    <span className="text-slate-300 italic">[image{alt ? `: ${alt}` : ''}]</span>
  ),
  h1: ({ children }) => <h3 className="mt-3 mb-2 text-base font-bold text-white first:mt-0">{children}</h3>,
  h2: ({ children }) => <h3 className="mt-3 mb-2 text-[15px] font-bold text-white first:mt-0">{children}</h3>,
  h3: ({ children }) => <h4 className="mt-2 mb-1.5 text-sm font-bold text-slate-100 first:mt-0">{children}</h4>,
  blockquote: ({ children }) => (
    <blockquote className="my-2 border-l-2 border-violet-500/60 pl-3 text-slate-300 italic">
      {children}
    </blockquote>
  ),
  table: ({ children }) => (
    <div className="my-3 overflow-x-auto rounded-xl border border-line">
      <table className="w-full text-left text-sm">{children}</table>
    </div>
  ),
  th: ({ children }) => (
    <th className="border-b border-line bg-ink-950 px-3 py-2 font-semibold text-slate-100">{children}</th>
  ),
  td: ({ children }) => <td className="border-b border-line px-3 py-2 align-top">{children}</td>,
}

/**
 * One chat message. A failed assistant answer keeps any text that already
 * streamed, then shows an error box with the reason and a Retry button
 * that resends the original question. Assistant answers show their source
 * endpoints as chips (shown whether or not the text cites them): the chip
 * opens API Explorer filtered to that endpoint, the flask action opens it
 * prefilled in API Testing. No chips when sources is empty.
 */
export default function MessageBubble({ msg, onRetry, retryDisabled, onSourceSelect, onSourceTest }) {
  const isUser = msg.role === 'user'
  const time = msg.timestamp
    ? new Date(msg.timestamp).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })
    : ''

  return (
    <div className={`flex gap-3 ${isUser ? 'flex-row-reverse' : 'flex-row'}`}>
      <div
        className={`flex h-9 w-9 shrink-0 items-center justify-center rounded-full border ${
          isUser
            ? 'border-violet-500/50 bg-gradient-to-br from-violet-500 to-purple-800'
            : 'border-line-strong bg-ink-750'
        }`}
        aria-hidden="true"
      >
        {isUser ? (
          <User size={16} className="text-white" />
        ) : (
          <Bot size={16} className="text-violet-300" />
        )}
      </div>

      <div className={`flex max-w-[85%] min-w-0 flex-col gap-1 sm:max-w-[80%] ${isUser ? 'items-end' : 'items-start'}`}>
        <p className="flex items-center gap-2 px-1 text-xs">
          <span className="font-semibold text-slate-300">{isUser ? 'You' : 'APIScope AI'}</span>
          {time && <span className="text-slate-400">{time}</span>}
        </p>

        {msg.content && (
          <div
            className={`rounded-2xl px-4 py-3 text-[15px] leading-relaxed break-words ${
              isUser
                ? 'rounded-tr-sm bg-gradient-to-br from-violet-600 to-purple-800 text-white shadow-sm shadow-violet-950/50'
                : 'rounded-tl-sm border border-line bg-ink-800 text-slate-100'
            }`}
          >
            {isUser ? (
              <p className="whitespace-pre-wrap">{msg.content}</p>
            ) : (
              <ReactMarkdown components={MARKDOWN_COMPONENTS}>{msg.content}</ReactMarkdown>
            )}
          </div>
        )}

        {!isUser && msg.sources?.length > 0 && (
          <div className="w-full rounded-2xl rounded-tl-sm border border-line bg-ink-850 px-4 py-3">
            <p className="flex items-center gap-2 text-xs font-semibold tracking-widest text-slate-300 uppercase">
              <BookOpen size={13} aria-hidden="true" />
              Sources — endpoints this answer is based on
            </p>
            <ul className="mt-2 flex flex-col gap-1.5">
              {msg.sources.map((source, index) => (
                <li
                  key={`${source.serviceName ?? ''}-${source.method}-${source.path}-${index}`}
                  className="flex flex-wrap items-center gap-2"
                >
                  <button
                    type="button"
                    onClick={() => onSourceSelect?.(source)}
                    title="Open in API Explorer, filtered to this endpoint"
                    className="inline-flex min-w-0 items-center gap-2 rounded-lg border border-line-strong bg-ink-800 px-2.5 py-1.5 text-left transition-colors hover:border-violet-500/50 hover:bg-violet-600/10"
                  >
                    <MethodBadge method={source.method} />
                    {source.serviceName && (
                      <span className="shrink-0 rounded-md border border-sky-500/40 bg-sky-500/10 px-1.5 py-0.5 text-xs font-semibold text-sky-200">
                        {source.serviceName}
                      </span>
                    )}
                    <code className="truncate font-mono text-[13px] text-slate-100">
                      {source.path}
                    </code>
                  </button>
                  <button
                    type="button"
                    onClick={() => onSourceTest?.(source)}
                    title="Open in API Testing, prefilled with this endpoint"
                    className="inline-flex shrink-0 items-center gap-1.5 rounded-lg border border-line-strong bg-ink-800 px-2.5 py-1.5 text-xs font-semibold text-slate-200 transition-colors hover:border-violet-500/50 hover:text-white"
                  >
                    <FlaskConical size={13} aria-hidden="true" />
                    Test it
                  </button>
                </li>
              ))}
            </ul>
          </div>
        )}

        {msg.error && (
          <div
            role="alert"
            className="w-full rounded-2xl rounded-tl-sm border border-red-500/40 bg-red-500/10 px-4 py-3"
          >
            <p className="flex items-center gap-2 text-sm font-semibold text-red-200">
              <AlertCircle size={16} aria-hidden="true" />
              {msg.error.title}
            </p>
            <p className="mt-1.5 text-sm leading-relaxed text-slate-200">{msg.error.message}</p>
            <button
              type="button"
              onClick={() => onRetry?.(msg.id)}
              disabled={retryDisabled}
              className="mt-3 inline-flex items-center gap-2 rounded-lg bg-violet-600 px-3.5 py-2 text-sm font-semibold text-white transition-colors hover:bg-violet-500 disabled:cursor-not-allowed disabled:opacity-50"
            >
              <RotateCcw size={14} aria-hidden="true" />
              Retry this question
            </button>
          </div>
        )}
      </div>
    </div>
  )
}
