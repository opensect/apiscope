import { BookOpen, Bot, Crosshair, FlaskConical, Network, RotateCcw, Settings, Workflow } from 'lucide-react'

/**
 * App navigation. Desktop: a labelled sidebar. Narrow screens: a top brand
 * bar plus a bottom tab bar with icon + label, so the five views are
 * always one tap away. The active view is marked with aria-current and a
 * filled violet style — not colour alone.
 */
const NAV_ITEMS = [
  {
    id: 'chat',
    label: 'AI Chat',
    shortLabel: 'AI Chat',
    desc: 'Ask questions about your API',
    icon: Bot,
  },
  {
    id: 'explorer',
    label: 'API Explorer',
    shortLabel: 'Explorer',
    desc: 'Browse & try endpoints',
    icon: BookOpen,
  },
  {
    id: 'testing',
    label: 'API Testing',
    shortLabel: 'Testing',
    desc: 'Send requests, LLM mock data',
    icon: FlaskConical,
  },
  {
    id: 'graph',
    label: 'Graph',
    shortLabel: 'Graph',
    desc: 'Services, beans, tables & traffic',
    icon: Network,
  },
  {
    id: 'flow',
    label: 'Flow Tracer',
    shortLabel: 'Flow',
    desc: 'Watch a request execute',
    icon: Workflow,
  },
]

function Brand({ compact = false }) {
  return (
    <div className="flex items-center gap-3">
      <div
        className="flex h-10 w-10 shrink-0 items-center justify-center rounded-xl bg-gradient-to-br from-violet-500 to-purple-800 shadow-sm shadow-violet-950/60"
        aria-hidden="true"
      >
        <Crosshair size={20} className="text-white" />
      </div>
      <div className="min-w-0">
        <p className="truncate text-base font-bold tracking-tight text-white">APIScope</p>
        {!compact && (
          <p className="text-xs font-medium tracking-wide text-violet-300 uppercase">
            AI API Assistant
          </p>
        )}
      </div>
    </div>
  )
}

export function Sidebar({ tab, onTab, onNewChat, onOpenSettings }) {
  return (
    <aside className="hidden h-full w-72 shrink-0 flex-col border-r border-line bg-ink-850 md:flex">
      <div className="border-b border-line px-5 py-5">
        <Brand />
        <p className="mt-3 text-sm leading-relaxed text-slate-300">
          Understand and test the REST API of the app this page is embedded in.
        </p>
      </div>

      <nav aria-label="APIScope views" className="flex-1 px-3 py-4">
        <p className="px-2 pb-2 text-xs font-semibold tracking-widest text-slate-400 uppercase">
          Views
        </p>
        <ul className="space-y-1.5">
          {NAV_ITEMS.map(({ id, label, desc, icon: Icon }) => {
            const active = tab === id
            return (
              <li key={id}>
                <button
                  type="button"
                  onClick={() => onTab(id)}
                  aria-current={active ? 'page' : undefined}
                  className={`flex w-full items-center gap-3 rounded-xl border px-3 py-3 text-left transition-colors ${
                    active
                      ? 'border-violet-500/50 bg-violet-600/20 text-white'
                      : 'border-transparent text-slate-300 hover:bg-white/5 hover:text-white'
                  }`}
                >
                  <span
                    className={`flex h-9 w-9 shrink-0 items-center justify-center rounded-lg ${
                      active ? 'bg-violet-600 text-white' : 'bg-white/5 text-slate-300'
                    }`}
                  >
                    <Icon size={17} aria-hidden="true" />
                  </span>
                  <span className="min-w-0 flex-1">
                    <span className="block text-sm font-semibold">{label}</span>
                    <span className="mt-0.5 block text-xs text-slate-400">{desc}</span>
                  </span>
                  {active && (
                    <span className="shrink-0 rounded-full bg-violet-600 px-2 py-0.5 text-xs font-semibold text-white">
                      Open
                    </span>
                  )}
                </button>
              </li>
            )
          })}
        </ul>
      </nav>

      <div className="space-y-3 border-t border-line px-3 py-4">
        <button
          type="button"
          onClick={onNewChat}
          className="flex w-full items-center gap-3 rounded-xl border border-transparent px-3 py-2.5 text-left text-slate-300 transition-colors hover:bg-white/5 hover:text-white"
        >
          <span className="flex h-9 w-9 shrink-0 items-center justify-center rounded-lg bg-white/5">
            <RotateCcw size={16} aria-hidden="true" />
          </span>
          <span>
            <span className="block text-sm font-semibold">New Chat</span>
            <span className="mt-0.5 block text-xs text-slate-400">
              Clear the AI conversation
            </span>
          </span>
        </button>
        <button
          type="button"
          onClick={onOpenSettings}
          className="flex w-full items-center gap-3 rounded-xl border border-transparent px-3 py-2.5 text-left text-slate-300 transition-colors hover:bg-white/5 hover:text-white"
        >
          <span className="flex h-9 w-9 shrink-0 items-center justify-center rounded-lg bg-white/5">
            <Settings size={16} aria-hidden="true" />
          </span>
          <span>
            <span className="block text-sm font-semibold">LLM Settings</span>
            <span className="mt-0.5 block text-xs text-slate-400">
              Provider, model, API key &amp; usage
            </span>
          </span>
        </button>
      </div>
    </aside>
  )
}

export function MobileTopBar({ onNewChat, onOpenSettings }) {
  return (
    <header className="flex shrink-0 items-center gap-3 border-b border-line bg-ink-850 px-4 py-3 md:hidden">
      <Brand compact />
      <button
        type="button"
        onClick={onOpenSettings}
        aria-label="Open LLM settings"
        className="ml-auto inline-flex items-center gap-2 rounded-lg border border-line-strong bg-ink-800 px-3 py-2 text-sm font-semibold text-slate-200 transition-colors hover:border-violet-500/50 hover:text-white"
      >
        <Settings size={15} aria-hidden="true" />
        Settings
      </button>
      <button
        type="button"
        onClick={onNewChat}
        className="inline-flex items-center gap-2 rounded-lg border border-line-strong bg-ink-800 px-3 py-2 text-sm font-semibold text-slate-200 transition-colors hover:border-violet-500/50 hover:text-white"
      >
        <RotateCcw size={15} aria-hidden="true" />
        New Chat
      </button>
    </header>
  )
}

export function MobileTabBar({ tab, onTab }) {
  return (
    <nav
      aria-label="APIScope views"
      className="shrink-0 border-t border-line bg-ink-850 pb-[env(safe-area-inset-bottom)] md:hidden"
    >
      <ul className="grid grid-cols-5">
        {NAV_ITEMS.map(({ id, label, shortLabel, icon: Icon }) => {
          const active = tab === id
          return (
            <li key={id}>
              <button
                type="button"
                onClick={() => onTab(id)}
                aria-current={active ? 'page' : undefined}
                aria-label={label}
                className={`flex w-full flex-col items-center gap-1 px-2 py-2.5 text-xs font-semibold transition-colors ${
                  active
                    ? 'bg-violet-600/20 text-white shadow-[inset_0_2px_0_0_#8b5cf6]'
                    : 'text-slate-300 hover:bg-white/5 hover:text-white'
                }`}
              >
                <Icon size={19} aria-hidden="true" />
                {shortLabel}
              </button>
            </li>
          )
        })}
      </ul>
    </nav>
  )
}
