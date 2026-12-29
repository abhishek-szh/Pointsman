import { keepPreviousData, useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { Link } from 'react-router-dom'
import { api } from '../api'
import { Throughput } from '../components/throughput'
import { TrackDiagram } from '../components/track'
import { Loaded, PageHeader } from '../components/ui'
import { formatDuration, formatNumber } from '../format'
import type { Overview as Data } from '../types'

const WINDOWS = { HOUR: { label: 'Last hour', unit: 'minute' }, DAY: { label: 'Last 24 hours', unit: '30 minutes' }, WEEK: { label: 'Last 7 days', unit: '6 hours' } }

export default function Overview() {
  const [window, setWindow] = useState<keyof typeof WINDOWS>('HOUR')
  const query = useQuery({ queryKey: ['overview', window], queryFn: () => api.get<Data>(`/dashboard/overview?window=${window}`), placeholderData: keepPreviousData })
  return (
    <>
      <PageHeader title="Overview" />
      <Loaded query={query}>
        {(data) => (
          <div className="grid gap-6">
            <TrackDiagram counts={data.statusCounts} />
            <p className="text-muted -mt-3">
              {formatNumber(data.total)} jobs in total, {formatNumber(data.waiting)} of them in queues. {data.total === 0 && <>Start with a <Link className="link" to="/workflows/new">workflow</Link> or <Link className="link" to="/jobs">submit a single job</Link>.</>}
            </p>
            <div className="flex flex-wrap items-center justify-between gap-3">
              <h2>Performance</h2>
              <div role="group" aria-label="Period" className="border-track flex rounded-md border bg-white p-0.5">
                {(Object.keys(WINDOWS) as (keyof typeof WINDOWS)[]).map((w) => (
                  <button key={w} type="button" aria-pressed={w === window} onClick={() => setWindow(w)}
                    className={`rounded px-3 py-1.5 ${w === window ? 'bg-ink text-white' : 'hover:bg-plate'}`}>{WINDOWS[w].label}</button>
                ))}
              </div>
            </div>
            <dl className="grid grid-cols-2 gap-x-8 gap-y-5 md:grid-cols-4">
              <Figure label="Success rate" value={data.successRate === null ? 'None yet' : `${(data.successRate * 100).toFixed(data.successRate === 1 ? 0 : 1)}%`} note={`${formatNumber(data.succeeded)} succeeded, ${formatNumber(data.failed)} failed`} />
              <Figure label="Average execution time" value={formatDuration(data.avgExecutionSeconds)} note="successful jobs" />
              <Figure label="Average time in queue" value={formatDuration(data.avgQueueSeconds)} note="from due to started" />
              <Figure label="Workers online" value={formatNumber(data.workers.online)} note={`${data.workers.active} of ${data.workers.capacity} slots busy`} />
            </dl>
            <Throughput points={data.throughput} unit={WINDOWS[window].unit} long={window !== 'HOUR'} />
          </div>
        )}
      </Loaded>
    </>
  )
}

function Figure({ label, value, note }: { label: string; value: string; note: string }) {
  return (
    <div className="flex flex-col">
      <dt className="text-muted order-1">{label}</dt>
      <dd className="figure order-2 text-3xl">{value}</dd>
      <dd className="text-muted order-3 text-sm">{note}</dd>
    </div>
  )
}
