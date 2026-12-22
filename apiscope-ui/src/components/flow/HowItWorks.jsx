import { ListOrdered, MousePointerClick, Workflow } from 'lucide-react'

/** Three-step explainer shown before the first trace. */
export default function HowItWorks() {
  const steps = [
    {
      icon: MousePointerClick,
      title: '1. Pick an endpoint',
      text: 'Choose one of the endpoints scanned from your app above.',
    },
    {
      icon: ListOrdered,
      title: '2. Fill in the request',
      text: 'Add path/query parameter values and a JSON body if the endpoint needs one.',
    },
    {
      icon: Workflow,
      title: '3. Send & Trace',
      text: 'Watch each controller, service and repository method fire live, with its inputs, outputs, SQL and timing.',
    },
  ]
  return (
    <section
      aria-label="How Flow Tracer works"
      className="rounded-xl border border-line bg-ink-850 p-5"
    >
      <h2 className="text-base font-semibold text-white">How Flow Tracer works</h2>
      <div className="mt-4 grid gap-4 sm:grid-cols-3">
        {steps.map(({ icon: Icon, title, text }) => (
          <div key={title} className="rounded-xl border border-line bg-ink-900 p-4">
            <span className="flex h-9 w-9 items-center justify-center rounded-lg border border-violet-500/30 bg-violet-600/15">
              <Icon size={17} className="text-violet-300" aria-hidden="true" />
            </span>
            <h3 className="mt-3 text-sm font-semibold text-white">{title}</h3>
            <p className="mt-1 text-sm leading-relaxed text-slate-300">{text}</p>
          </div>
        ))}
      </div>
      <p className="mt-4 text-sm leading-relaxed text-amber-200">
        Tracing sends a real request to your app, so POST, PUT, PATCH and DELETE
        traces can create, change or delete data — exactly like a normal API call.
      </p>
    </section>
  )
}
