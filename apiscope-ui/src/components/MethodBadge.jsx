import { methodColor } from '../constants/methodColors'

export default function MethodBadge({ method, size = 'sm' }) {
  const color = methodColor(method)
  const padding = size === 'lg' ? 'px-3 py-1 text-sm' : 'px-2.5 py-1 text-xs'
  return (
    <span
      className={`${color.bg} ${color.text} ${padding} shrink-0 rounded-md font-mono font-bold tracking-wide uppercase`}
    >
      {method}
    </span>
  )
}
