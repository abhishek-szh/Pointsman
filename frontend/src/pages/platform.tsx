import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link } from 'react-router-dom'
import { api, ApiError } from '../api'
import { useSession } from '../components/session'
import { Button, Checkbox, Confirm, Dialog, Empty, ErrorNote, Field, Loaded, PageHeader, Status, Table } from '../components/ui'
import { formatDate, formatDuration, formatNumber, formatRelative } from '../format'
import type { Queue, Worker } from '../types'

export function Workers() {
  const query = useQuery({ queryKey: ['workers'], queryFn: () => api.get<Worker[]>('/workers'), refetchInterval: 5000 })
  return (
    <>
      <PageHeader title="Workers" intro="All organizations share these workers. Those that went offline stay listed for a day." />
      <Loaded query={query}>{(workers) => (
        <Table caption="Workers" rows={workers} rowKey={(w) => w.id} empty={<Empty title="No workers">Jobs wait until a worker service is started. It registers itself.</Empty>} columns={[
          { header: 'Name', cell: (w) => <span title={w.id}>{w.name}</span> },
          { header: 'Status', cell: (w) => <Status value={w.status} /> },
          { header: 'Slots in use', cell: (w) => (w.status === 'OFFLINE' ? '' : (
            <div className="flex items-center gap-3"><Meter value={w.activeCount} max={w.maxConcurrency} label={`Slots of ${w.name}`} /><span className="tabular-nums">{w.activeCount} of {w.maxConcurrency}</span></div>)) },
          { header: 'Completed', numeric: true, cell: (w) => formatNumber(w.completed) },
          { header: 'Task types', cell: (w) => <span className="text-sm">{w.taskTypes.join(', ')}</span> },
          { header: 'Last heartbeat', cell: (w) => <span title={formatDate(w.lastHeartbeatAt)}>{formatRelative(w.lastHeartbeatAt)}</span> },
        ]} />
      )}</Loaded>
    </>
  )
}

function Meter({ value, max, label }: { value: number; max: number; label: string }) {
  return (
    <div role="meter" aria-label={label} aria-valuenow={value} aria-valuemin={0} aria-valuemax={max} className="bg-plate h-2 w-24 overflow-hidden rounded-full">
      <div className="bg-lamp-blue h-full" style={{ width: `${Math.min(100, (value / max) * 100)}%` }} />
    </div>
  )
}

export function Queues() {
  const { can } = useSession()
  const admin = can('ORGANIZATION_ADMIN')
  const queries = useQueryClient()
  const [editing, setEditing] = useState<Queue | 'new'>()
  const [deleting, setDeleting] = useState<Queue>()
  const query = useQuery({ queryKey: ['queues'], queryFn: () => api.get<Queue[]>('/queues'), refetchInterval: 5000 })
  const done = () => { void queries.invalidateQueries({ queryKey: ['queues'] }); setEditing(undefined); setDeleting(undefined) }
  const save = useMutation({ mutationFn: ({ id, ...body }: Partial<Queue>) => (id ? api.put(`/queues/${id}`, body) : api.post('/queues', body)), onSuccess: done })
  const remove = useMutation({ mutationFn: (q: Queue) => api.delete(`/queues/${q.id}`), onSuccess: done })
  const current = editing === 'new' ? undefined : editing
  const fields = save.error instanceof ApiError ? save.error.fields : {}
  const optional = (v: FormDataEntryValue | null) => (v ? Number(v) : null)
  return (
    <>
      <PageHeader title="Queues" intro="Queues limit how much runs at once and how fast. They take turns, so a long one does not hold up the others.">
        {admin && <Button variant="primary" onClick={() => { save.reset(); setEditing('new') }}>New queue</Button>}
      </PageHeader>
      {!editing && <ErrorNote error={save.error} />}
      <Loaded query={query}>{(queues) => (
        <Table caption="Queues" rows={queues} rowKey={(q) => q.id} empty={null} columns={[
          { header: 'Name', cell: (q) => <Link className="link font-medium" to={`/jobs?queueId=${q.id}`}>{q.name}</Link> },
          { header: 'Status', cell: (q) => <Status value={q.paused ? 'PAUSED' : 'ACTIVE'} /> },
          { header: 'Waiting', numeric: true, cell: (q) => formatNumber(q.waiting) },
          { header: 'With a worker', numeric: true, cell: (q) => formatNumber(q.queued) },
          { header: 'Running', numeric: true, cell: (q) => formatNumber(q.running) },
          { header: 'Longest wait', numeric: true, cell: (q) => (q.oldestWaitingSeconds === null ? '' : formatDuration(q.oldestWaitingSeconds)) },
          { header: 'Limits', cell: (q) => <span className="text-sm">{[q.maxConcurrency && `${formatNumber(q.maxConcurrency)} at once`, q.rateLimitPerMinute && `${formatNumber(q.rateLimitPerMinute)} per minute`, `${formatNumber(q.maxDepth)} waiting`].filter(Boolean).join(', ')}</span> },
          ...(admin ? [{ header: 'Actions', hideLabel: true, cell: (q: Queue) => (
            <div className="flex justify-end gap-3">
              <button type="button" className="link" disabled={save.isPending} onClick={() => save.mutate({ id: q.id, name: q.name, maxDepth: q.maxDepth, maxConcurrency: q.maxConcurrency, rateLimitPerMinute: q.rateLimitPerMinute, paused: !q.paused })}>{q.paused ? 'Resume' : 'Pause'}</button>
              <button type="button" className="link" onClick={() => { save.reset(); setEditing(q) }}>Edit</button>
              {q.name !== 'default' && <button type="button" className="link" onClick={() => { remove.reset(); setDeleting(q) }}>Delete</button>}
            </div>) }] : []),
        ]} />
      )}</Loaded>
      {editing && (
        <Dialog title={current ? `Edit ${current.name}` : 'New queue'} onClose={() => setEditing(undefined)}>
          <form className="grid gap-4" onSubmit={(e) => {
            e.preventDefault()
            const f = new FormData(e.currentTarget)
            save.mutate({ id: current?.id, name: String(f.get('name')), maxDepth: Number(f.get('maxDepth')), maxConcurrency: optional(f.get('maxConcurrency')), rateLimitPerMinute: optional(f.get('rateLimit')), paused: f.has('paused') })
          }}>
            <Field label="Name" error={fields.name}><input name="name" required maxLength={80} defaultValue={current?.name} readOnly={current?.name === 'default'} /></Field>
            <Field label="Jobs running at once" hint="Empty for no limit." error={fields.maxConcurrency}><input name="maxConcurrency" type="number" min={1} defaultValue={current?.maxConcurrency ?? ''} /></Field>
            <Field label="Jobs started per minute" hint="Empty for no limit." error={fields.rateLimitPerMinute}><input name="rateLimit" type="number" min={1} defaultValue={current?.rateLimitPerMinute ?? ''} /></Field>
            <Field label="Jobs allowed to wait" hint="Submissions beyond that are refused." error={fields.maxDepth}><input name="maxDepth" type="number" min={1} max={10000000} required defaultValue={current?.maxDepth ?? 100000} /></Field>
            <Checkbox name="paused" label="Paused" defaultChecked={current?.paused} />
            <ErrorNote error={save.error} />
            <div className="flex justify-end"><Button type="submit" variant="primary" busy={save.isPending}>Save queue</Button></div>
          </form>
        </Dialog>
      )}
      {deleting && <Confirm title={`Delete ${deleting.name}?`} action="Delete queue" keep="Keep queue" busy={remove.isPending} error={remove.error} onConfirm={() => remove.mutate(deleting)} onClose={() => setDeleting(undefined)}>Only queues that never held a job and are not used by any workflow can be deleted. Pause the others.</Confirm>}
    </>
  )
}
