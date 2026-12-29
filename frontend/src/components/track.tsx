import { Link } from 'react-router-dom'
import { formatNumber } from '../format'
import type { JobStatus, Overview } from '../types'

interface Station { label: string; statuses: JobStatus[]; lamp: string }

const MAIN: Station[] = [
  { label: 'Waiting', statuses: ['PENDING'], lamp: 'bg-panel' },
  { label: 'Queued', statuses: ['QUEUED'], lamp: 'bg-panel' },
  { label: 'Running', statuses: ['RUNNING'], lamp: 'bg-lamp-blue' },
  { label: 'Succeeded', statuses: ['SUCCEEDED'], lamp: 'bg-lamp-green' },
]
const SIDING: Station[] = [
  { label: 'Retrying', statuses: ['RETRYING'], lamp: 'bg-lamp-amber' },
  { label: 'Failed', statuses: ['FAILED', 'TIMED_OUT', 'DEAD_LETTERED'], lamp: 'bg-lamp-red' },
]

/**
 * All jobs of the organization, drawn as the line they travel: the main track from waiting to succeeded, and below it
 * the siding where attempts fail, return for a retry or end.
 */
export function TrackDiagram({ counts }: { counts: Overview['statusCounts'] }) {
  return (
    <section aria-label="Jobs by state" className="panel px-5 pt-6 pb-5 sm:px-8">
      <div className="relative">
        {/* Main line and siding with its two points. Heights match the fixed line heights of the stations. */}
        <svg aria-hidden viewBox="0 0 400 122" preserveAspectRatio="none" overflow="visible" className="text-track absolute top-[9px] left-0 hidden h-[120px] w-full sm:block">
          <path d="M2 0H304M176 0L156 122H104M276 0L296 122H304" fill="none" stroke="currentColor" strokeWidth="4" vectorEffect="non-scaling-stroke" strokeLinejoin="round" />
        </svg>
        <ol className="relative grid grid-cols-2 gap-y-6 sm:grid-cols-4">{MAIN.map((s) => <Stop key={s.label} station={s} counts={counts} />)}</ol>
        <ol className="relative mt-6 grid grid-cols-2 sm:mt-8 sm:grid-cols-4">
          <li aria-hidden className="hidden sm:block" />
          <Stop station={SIDING[0]!} counts={counts} />
          <li aria-hidden className="hidden sm:block" />
          <Stop station={SIDING[1]!} counts={counts} />
        </ol>
      </div>
    </section>
  )
}

function Stop({ station, counts }: { station: Station; counts: Overview['statusCounts'] }) {
  const count = station.statuses.reduce((sum, s) => sum + (counts[s] ?? 0), 0)
  return (
    <li className="relative">
      <Link to={`/jobs?${station.statuses.map((s) => `status=${s}`).join('&')}`} className="group block rounded-sm">
        <span aria-hidden className={`border-ink block size-[18px] rounded-full border-[3px] ${count > 0 ? station.lamp : 'bg-panel'}`} />
        <span className="figure mt-2 block text-4xl leading-none">{formatNumber(count)}</span>
        <span className="text-muted group-hover:text-ink mt-1 block leading-[22px] group-hover:underline">{station.label}</span>
      </Link>
    </li>
  )
}
