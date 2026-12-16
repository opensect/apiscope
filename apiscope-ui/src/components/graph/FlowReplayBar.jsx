import { Pause, Play } from 'lucide-react'
import { SecondaryButton } from '../Notice'

/**
 * Replay scrubber for a finished trace: play/pause playback, drag to
 * highlight the chain up to a step, or jump back to showing all steps.
 */
export default function FlowReplayBar({
  totalSteps,
  shownCount,
  playing,
  disabled,
  onPlayPause,
  onScrub,
  onShowAll,
  inputId,
}) {
  return (
    <div className="flex flex-wrap items-center gap-3 rounded-xl border border-line bg-ink-850 px-4 py-3">
      <span className="text-xs font-semibold tracking-widest text-slate-400 uppercase">Replay</span>
      <SecondaryButton onClick={onPlayPause} disabled={disabled}>
        {playing ? (
          <>
            <Pause size={14} aria-hidden="true" /> Pause
          </>
        ) : (
          <>
            <Play size={14} aria-hidden="true" /> Play
          </>
        )}
      </SecondaryButton>
      <label htmlFor={inputId} className="sr-only">
        Replay up to step
      </label>
      <input
        id={inputId}
        type="range"
        min={0}
        max={totalSteps}
        step={1}
        value={shownCount}
        disabled={disabled}
        onChange={(event) => onScrub(Number(event.target.value))}
        className="min-w-40 flex-1 accent-violet-500"
      />
      <span className="font-mono text-sm text-slate-300">
        step {shownCount} of {totalSteps}
      </span>
      {shownCount < totalSteps && (
        <SecondaryButton onClick={onShowAll}>Show all</SecondaryButton>
      )}
    </div>
  )
}
