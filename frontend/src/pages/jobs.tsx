import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState, type ReactNode } from 'react'
import { Link, useNavigate, useParams, useSearchParams } from 'react-router-dom'
import { api } from '../api'
import { useSession } from '../components/session'
import { TaskConfig, TaskTypeField, useTaskTypes } from '../components/task-config'
import { useToast } from '../components/toast'
import { Button, Confirm, Dialog, Empty, ErrorNote, Facts, Field, JsonBlock, Loaded, PageHeader, Pager, PrioritySelect, Status, Table, type Column } from '../components/ui'
import { durationBetween, formatDate, formatRelative, humanize } from '../format'
import type { Job, JobStatus, JobView, Json, LogLine, Page, Priority, Queue, RetryPolicy } from '../types'

const STATUSES: JobStatus[] = ['PENDING', 'QUEUED', 'RUNNING', 'RETRYING', 'SUCCEEDED', 'FAILED', 'TIMED_OUT', 'DEAD_LETTERED', 'CANCELLED']

export const jobColumns: Column<Job>[] = [
  { header: 'Job', cell: (j) => <><Link className="link font-medium" to={`/jobs/${j.id}`}>{j.name}</Link><div className="text-muted text-sm">{j.taskType ?? humanize(j.kind)}</div></> },
  { header: 'Status', cell: (j) => <Status value={j.status} /> },
  { header: 'Priority', cell: (j) => humanize(j.priority) },
  { header: 'Queue', cell: (j) => j.queueName },
  { header: 'Attempts', numeric: true, cell: (j) => `${j.attempt} of ${j.maxAttempts}` },
  { header: 'Created', cell: (j) => <span title={formatDate(j.createdAt)}>{formatRelative(j.createdAt)}</span> },
  { header: 'Duration', numeric: true, cell: (j) => (j.status === 'RUNNING' || j.finishedAt ? durationBetween(j.startedAt, j.finishedAt) : '') },
]

export function Jobs() {
  const [params, setParams] = useSearchParams()
  const [submitting, setSubmitting] = useState(false)
  const { can } = useSession()
  const types = useTaskTypes()
  const queues = useQuery({ queryKey: ['queues'], queryFn: () => api.get<Queue[]>('/queues') })
  // The filter lives in the address, so a view can be bookmarked and shared.
  const filter = (name: string, value: string) => setParams((p) => { p.delete('page'); value ? p.set(name, value) : p.delete(name); return p }, { replace: true })
  const query = useQuery({ queryKey: ['jobs', params.toString()], queryFn: () => api.get<Page<Job>>(`/jobs?${params}`), placeholderData: keepPreviousData })
  const several = params.getAll('status').length > 1
  return (
    <>
      <PageHeader title="Jobs">{can('DEVELOPER') && <Button variant="primary" onClick={() => setSubmitting(true)}>Submit job</Button>}</PageHeader>
      <form role="search" className="mb-4 grid grid-cols-2 gap-3 md:grid-cols-5" onSubmit={(e) => { e.preventDefault(); filter('search', String(new FormData(e.currentTarget).get('search')).trim()) }}>
        <div className="max-md:col-span-2"><Field label="Name, job id or correlation id"><input name="search" type="search" defaultValue={params.get('search') ?? ''} onBlur={(e) => e.target.value.trim() !== (params.get('search') ?? '') && filter('search', e.target.value.trim())} /></Field></div>
        <Field label="Status">
          <select value={several ? 'several' : params.get('status') ?? ''} onChange={(e) => filter('status', e.target.value)}>
            <option value="">All</option>{several && <option value="several" disabled>{params.getAll('status').map(humanize).join(', ')}</option>}
            {STATUSES.map((s) => <option key={s} value={s}>{humanize(s)}</option>)}
          </select>
        </Field>
        <Field label="Task type"><select value={params.get('taskType') ?? ''} onChange={(e) => filter('taskType', e.target.value)}><option value="">All</option>{types.data?.map((t) => <option key={t}>{t}</option>)}</select></Field>
        <Field label="Priority"><select value={params.get('priority') ?? ''} onChange={(e) => filter('priority', e.target.value)}><option value="">All</option><option value="HIGH">High</option><option value="NORMAL">Normal</option><option value="LOW">Low</option></select></Field>
        <Field label="Queue"><select value={params.get('queueId') ?? ''} onChange={(e) => filter('queueId', e.target.value)}><option value="">All</option>{queues.data?.map((q) => <option key={q.id} value={q.id}>{q.name}</option>)}</select></Field>
      </form>
      <Loaded query={query}>
        {(jobs) => (
          <>
            <Table caption="Jobs" rows={jobs.items} rowKey={(j) => j.id} columns={jobColumns}
              empty={params.size > 0 ? <Empty title="No jobs match these filters"><button type="button" className="link" onClick={() => setParams({})}>Clear filters</button></Empty> : <Empty title="No jobs yet">Submit one here, or run a workflow.</Empty>} />
            <Pager {...jobs} onPage={(page) => setParams((p) => { p.set('page', String(page)); return p })} />
          </>
        )}
      </Loaded>
      {submitting && <SubmitDialog queues={queues.data ?? []} onClose={() => setSubmitting(false)} />}
    </>
  )
}

function SubmitDialog({ queues, onClose }: { queues: Queue[]; onClose: () => void }) {
  const navigate = useNavigate()
  const queries = useQueryClient()
  const [taskType, setTaskType] = useState('')
  const [payload, setPayload] = useState<Json>({})
  const [priority, setPriority] = useState<Priority>('NORMAL')
  const [key] = useState(() => crypto.randomUUID()) // submitting twice creates one job
  const policies = useQuery({ queryKey: ['retry-policies'], queryFn: () => api.get<RetryPolicy[]>('/retry-policies') })
  const submit = useMutation({
    mutationFn: (form: FormData) => {
      const text = (name: string) => String(form.get(name) ?? '') || null
      const runAt = text('runAt')
      return api.post<{ id: string }>('/jobs', {
        name: text('name'), taskType, payload, priority, queueId: text('queueId'), retryPolicyId: text('retryPolicyId'),
        timeoutMs: Math.round(Number(form.get('timeout')) * 1000), runAt: runAt && new Date(runAt).toISOString(),
      }, { 'Idempotency-Key': key })
    },
    onSuccess: ({ id }) => { void queries.invalidateQueries({ queryKey: ['jobs'] }); navigate(`/jobs/${id}`) },
  })
  return (
    <Dialog title="Submit job" onClose={onClose}>
      <form className="grid gap-4" onSubmit={(e) => { e.preventDefault(); submit.mutate(new FormData(e.currentTarget)) }}>
        <TaskTypeField value={taskType} onChange={(t) => { setTaskType(t); setPayload({}) }} />
        <TaskConfig key={taskType} taskType={taskType} value={payload} onChange={setPayload} />
        <Field label="Name" hint="Optional. Defaults to the task type."><input name="name" maxLength={120} /></Field>
        <div className="grid gap-4 sm:grid-cols-2">
          <Field label="Priority"><PrioritySelect value={priority} onChange={setPriority} /></Field>
          <Field label="Timeout in seconds"><input name="timeout" type="number" min={0.1} max={86400} step="any" defaultValue={60} required /></Field>
          <Field label="Queue"><select name="queueId"><option value="">default</option>{queues.filter((q) => q.name !== 'default').map((q) => <option key={q.id} value={q.id}>{q.name}</option>)}</select></Field>
          <Field label="Retry policy"><select name="retryPolicyId"><option value="">default</option>{policies.data?.filter((p) => p.name !== 'default').map((p) => <option key={p.id} value={p.id}>{p.name}</option>)}</select></Field>
        </div>
        <Field label="Start at" hint="Your local time. Leave empty to start now."><input name="runAt" type="datetime-local" /></Field>
        <ErrorNote error={submit.error} />
        <div className="flex justify-end"><Button type="submit" variant="primary" busy={submit.isPending}>Submit job</Button></div>
      </form>
    </Dialog>
  )
}

export const isReplayable = (job: Job) => job.kind === 'TASK' && ['FAILED', 'TIMED_OUT', 'DEAD_LETTERED'].includes(job.status)

export function JobDetail() {
  const { id } = useParams()
  const { can } = useSession()
  const queries = useQueryClient()
  const toast = useToast()
  const [confirming, setConfirming] = useState(false)
  const query = useQuery({ queryKey: ['job', id], queryFn: () => api.get<JobView>(`/jobs/${id}`) })
  const logs = useQuery({ queryKey: ['job', id, 'logs'], queryFn: () => api.get<LogLine[]>(`/jobs/${id}/logs`) })
  const action = useMutation({
    mutationFn: (name: 'cancel' | 'replay') => api.post(`/jobs/${id}/${name}`),
    onSuccess: (_, name) => { setConfirming(false); void queries.invalidateQueries(); toast({ kind: 'success', text: name === 'cancel' ? 'Cancelling the job' : 'The job is waiting to run again' }) },
  })
  return (
    <Loaded query={query}>
      {(view) => {
        const { job } = view
        const waiting = ['PENDING', 'QUEUED', 'RETRYING'].includes(job.status)
        return (
          <>
            <PageHeader title={job.name} intro={<span className="flex flex-wrap gap-x-5"><Status value={job.status} />{view.cancelRequested && job.status === 'RUNNING' && <span>Cancellation requested</span>}</span>}>
              {can('DEVELOPER') && isReplayable(job) && <Button variant="primary" busy={action.isPending} onClick={() => action.mutate('replay')}>Run again</Button>}
              {can('DEVELOPER') && (waiting || job.status === 'RUNNING') && !view.cancelRequested && <Button onClick={() => setConfirming(true)}>Cancel job</Button>}
            </PageHeader>
            {!confirming && <ErrorNote error={action.error} />}
            {job.errorMessage && (
              <div className="border-lamp-red mb-6 rounded-md border-2 bg-white px-4 py-3">
                <p className="font-medium">{humanize(job.errorCode ?? 'ERROR')}</p>
                <p className="break-words">{job.errorMessage}</p>
                {job.status === 'RETRYING' && <p className="text-muted mt-1">Next attempt {formatRelative(job.availableAt)}</p>}
              </div>
            )}
            <div className="grid items-start gap-6 lg:grid-cols-[1fr_24rem]">
              <div className="grid min-w-0 gap-6">
                <section>
                  <h2 className="mb-3">Attempts</h2>
                  <Table caption="Attempts" rows={view.executions} rowKey={(e) => e.id} empty={<Empty title="Not started yet">{waiting && new Date(job.availableAt) > new Date() ? `Planned for ${formatDate(job.availableAt)}` : 'Waiting for a worker with a free slot.'}</Empty>} columns={[
                    { header: 'Attempt', cell: (e) => e.attempt },
                    { header: 'Status', cell: (e) => <Status value={e.status} /> },
                    { header: 'Worker', cell: (e) => e.workerName },
                    { header: 'Started', cell: (e) => formatDate(e.startedAt) },
                    { header: 'Duration', numeric: true, cell: (e) => durationBetween(e.startedAt, e.finishedAt) },
                    { header: 'Problem', cell: (e) => <span className="break-words">{e.errorMessage ?? ''}</span> },
                  ]} />
                </section>
                <section>
                  <h2 className="mb-3">Log</h2>
                  <Loaded query={logs}>
                    {(lines) => lines.length === 0 ? <div className="panel"><Empty title="Nothing logged" /></div> : (
                      <ol className="panel divide-line max-h-96 divide-y overflow-auto text-sm">
                        {lines.map((l) => (
                          <li key={l.id} className="grid gap-x-4 px-4 py-2 sm:grid-cols-[11rem_4rem_1fr]">
                            <time className="text-muted tabular-nums" dateTime={l.createdAt}>{formatDate(l.createdAt)}</time>
                            <span className={l.level === 'ERROR' ? 'text-danger font-medium' : ''}>{humanize(l.level)}</span>
                            <span className="break-words">{l.message}</span>
                          </li>
                        ))}
                      </ol>
                    )}
                  </Loaded>
                </section>
              </div>
              <div className="grid min-w-0 gap-4">
                <Facts items={[
                  ['Task type', job.taskType ?? humanize(job.kind)], ['Priority', humanize(job.priority)], ['Queue', job.queueName],
                  ['Attempts', `${job.attempt} of ${job.maxAttempts}`], ['Timeout', `${view.timeoutMs / 1000} s`],
                  ['Created', formatDate(job.createdAt)], ['Finished', formatDate(job.finishedAt) || 'Not yet'],
                  ...(job.runId ? [['Run', <Link className="link" to={`/runs/${job.runId}`}>Open workflow run</Link>] as [string, ReactNode]] : []),
                  ['Job id', job.id], ['Correlation id', view.correlationId],
                ]} />
                <h3>Configuration</h3><JsonBlock value={view.payload.config ?? {}} />
                {Object.keys(view.payload.upstream ?? {}).length > 0 && <><h3>Results of earlier steps</h3><JsonBlock value={view.payload.upstream} /></>}
                {view.result !== null && <><h3>Result</h3><JsonBlock value={view.result} /></>}
              </div>
            </div>
            {confirming && (
              <Confirm title={`Cancel ${job.name}?`} action="Cancel job" keep="Keep job" busy={action.isPending} error={action.error} onConfirm={() => action.mutate('cancel')} onClose={() => setConfirming(false)}>
                {job.status === 'RUNNING' ? 'The worker is told to stop. Effects the task has already had are not undone.' : 'The job will not run.'} A cancelled job cannot be run again.
              </Confirm>
            )}
          </>
        )
      }}
    </Loaded>
  )
}
