import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link } from 'react-router-dom'
import { api, ApiError } from '../api'
import { useSession } from '../components/session'
import { useToast } from '../components/toast'
import { Button, Checkbox, Confirm, Dialog, Empty, ErrorNote, Field, Loaded, PageHeader, Pager, Status, Table } from '../components/ui'
import { formatDate, formatDuration, formatRelative, humanize } from '../format'
import type { Job, Page, RetryPolicy } from '../types'

const useJobs = (statuses: string[], page: number) => useQuery({
  queryKey: ['jobs', statuses, page],
  queryFn: () => api.get<Page<Job>>(`/jobs?${statuses.map((s) => `status=${s}`).join('&')}&page=${page}&size=25`),
  placeholderData: keepPreviousData,
})
const reason = (j: Job) => <><div>{humanize(j.errorCode ?? '')}</div><div className="text-muted max-w-[50ch] text-sm break-words">{j.errorMessage}</div></>
const link = (j: Job) => <><Link className="link font-medium" to={`/jobs/${j.id}`}>{j.name}</Link><div className="text-muted text-sm">{j.taskType ?? humanize(j.kind)}</div></>

export function Failures() {
  const [retryPage, setRetryPage] = useState(0)
  const [failedPage, setFailedPage] = useState(0)
  const retrying = useJobs(['RETRYING'], retryPage)
  const failed = useJobs(['FAILED', 'TIMED_OUT'], failedPage)
  return (
    <>
      <PageHeader title="Failures and retries" intro={<>Jobs that used up their attempts are under <Link className="link" to="/dead-letters">Dead letters</Link>, unless their policy says otherwise.</>} />
      <div className="grid gap-10">
        <section>
          <h2 className="mb-3">Waiting for the next attempt</h2>
          <Loaded query={retrying}>{(jobs) => <>
            <Table caption="Jobs waiting for a retry" rows={jobs.items} rowKey={(j) => j.id} empty={<Empty title="No job is waiting for a retry" />} columns={[
              { header: 'Job', cell: link }, { header: 'Last problem', cell: reason },
              { header: 'Attempts', numeric: true, cell: (j) => `${j.attempt} of ${j.maxAttempts}` },
              { header: 'Next attempt', cell: (j) => <span title={formatDate(j.availableAt)}>{new Date(j.availableAt) > new Date() ? formatRelative(j.availableAt) : 'As soon as a worker is free'}</span> },
            ]} /><Pager {...jobs} onPage={setRetryPage} /></>}</Loaded>
        </section>
        <section>
          <h2 className="mb-3">Failed without dead letter</h2>
          <Loaded query={failed}>{(jobs) => <>
            <Table caption="Failed jobs" rows={jobs.items} rowKey={(j) => j.id} empty={<Empty title="No failed jobs" />} columns={[
              { header: 'Job', cell: link }, { header: 'Status', cell: (j) => <Status value={j.status} /> }, { header: 'Problem', cell: reason },
              { header: 'Failed', cell: (j) => j.finishedAt && formatRelative(j.finishedAt) },
            ]} /><Pager {...jobs} onPage={setFailedPage} /></>}</Loaded>
        </section>
        <Policies />
      </div>
    </>
  )
}

export function DeadLetters() {
  const [page, setPage] = useState(0)
  const [selected, setSelected] = useState<Set<string>>(new Set())
  const { can } = useSession()
  const queries = useQueryClient()
  const toast = useToast()
  const query = useJobs(['DEAD_LETTERED'], page)
  const replay = useMutation({
    mutationFn: async (ids: string[]) => {
      const results = await Promise.allSettled(ids.map((id) => api.post(`/jobs/${id}/replay`)))
      return { failed: ids.filter((_, i) => results[i]!.status === 'rejected'), total: ids.length, error: results.find((r) => r.status === 'rejected')?.reason as Error | undefined }
    },
    onSuccess: ({ failed, total, error }) => {
      setSelected(new Set(failed)) // what did not work stays selected
      void queries.invalidateQueries()
      if (failed.length < total) toast({ kind: 'success', text: `${total - failed.length} ${total - failed.length === 1 ? 'job is' : 'jobs are'} waiting to run again` })
      if (failed.length > 0) toast({ kind: 'error', text: `${failed.length} could not be run again: ${error?.message}` })
    },
  })
  const toggle = (ids: string[], on: boolean) => setSelected((old) => { const next = new Set(old); ids.forEach((id) => (on ? next.add(id) : next.delete(id))); return next })
  return (
    <>
      <PageHeader title="Dead letters" intro="Jobs that failed permanently or used up their attempts. Fix the cause, then run them again; their workflow continues from there." >
        {can('DEVELOPER') && <Button variant="primary" disabled={selected.size === 0} busy={replay.isPending} onClick={() => replay.mutate([...selected])}>{selected.size === 0 ? 'Run again' : `Run ${selected.size} again`}</Button>}
      </PageHeader>
      <Loaded query={query}>
        {(jobs) => {
          const ids = jobs.items.map((j) => j.id)
          return (
            <>
              {can('DEVELOPER') && ids.length > 0 && (
                <label className="mb-3 flex w-fit items-center gap-2"><input type="checkbox" className="accent-accent size-4" checked={ids.every((id) => selected.has(id))} onChange={(e) => toggle(ids, e.target.checked)} /> Select all on this page</label>
              )}
              <Table caption="Dead-lettered jobs" rows={jobs.items} rowKey={(j) => j.id} empty={<Empty title="No dead letters">Every job either succeeded or is still being worked on.</Empty>} columns={[
                ...(can('DEVELOPER') ? [{ header: 'Select', hideLabel: true, cell: (j: Job) => <input type="checkbox" className="accent-accent size-4" aria-label={`Select ${j.name}`} checked={selected.has(j.id)} onChange={(e) => toggle([j.id], e.target.checked)} /> }] : []),
                { header: 'Job', cell: link }, { header: 'Problem', cell: reason },
                { header: 'Attempts', numeric: true, cell: (j) => j.attempt }, { header: 'Queue', cell: (j) => j.queueName },
                { header: 'Failed', cell: (j) => j.finishedAt && <span title={formatDate(j.finishedAt)}>{formatRelative(j.finishedAt)}</span> },
              ]} />
              <Pager {...jobs} onPage={setPage} />
            </>
          )
        }}
      </Loaded>
    </>
  )
}

function Policies() {
  const { can } = useSession()
  const [editing, setEditing] = useState<RetryPolicy | 'new'>()
  const [deleting, setDeleting] = useState<RetryPolicy>()
  const queries = useQueryClient()
  const query = useQuery({ queryKey: ['retry-policies'], queryFn: () => api.get<RetryPolicy[]>('/retry-policies') })
  const done = () => { void queries.invalidateQueries({ queryKey: ['retry-policies'] }); setEditing(undefined); setDeleting(undefined) }
  const save = useMutation({ mutationFn: (body: object) => (editing === 'new' ? api.post('/retry-policies', body) : api.put(`/retry-policies/${(editing as RetryPolicy).id}`, body)), onSuccess: done })
  const remove = useMutation({ mutationFn: (p: RetryPolicy) => api.delete(`/retry-policies/${p.id}`), onSuccess: done })
  const current = editing === 'new' ? undefined : editing
  const fields = save.error instanceof ApiError ? save.error.fields : {}
  return (
    <section>
      <div className="mb-3 flex items-center justify-between"><h2>Retry policies</h2>{can('DEVELOPER') && <Button onClick={() => { save.reset(); setEditing('new') }}>New policy</Button>}</div>
      <Loaded query={query}>{(policies) => (
        <Table caption="Retry policies" rows={policies} rowKey={(p) => p.id} empty={null} columns={[
          { header: 'Name', cell: (p) => p.name },
          { header: 'Attempts', numeric: true, cell: (p) => p.maxAttempts },
          { header: 'First delay', numeric: true, cell: (p) => formatDuration(p.initialDelayMs / 1000) },
          { header: 'Grows by', numeric: true, cell: (p) => `${p.multiplier} times` },
          { header: 'Longest delay', numeric: true, cell: (p) => formatDuration(p.maxDelayMs / 1000) },
          { header: 'Afterwards', cell: (p) => (p.deadLetter ? 'Dead letter' : 'Failed') },
          ...(can('DEVELOPER') ? [{ header: 'Actions', hideLabel: true, cell: (p: RetryPolicy) => (
            <div className="flex justify-end gap-3"><button type="button" className="link" onClick={() => { save.reset(); setEditing(p) }}>Edit</button>{p.name !== 'default' && <button type="button" className="link" onClick={() => { remove.reset(); setDeleting(p) }}>Delete</button>}</div>) }] : []),
        ]} />
      )}</Loaded>
      {editing && (
        <Dialog title={current ? `Edit ${current.name}` : 'New retry policy'} onClose={() => setEditing(undefined)}>
          <form className="grid gap-4" onSubmit={(e) => {
            e.preventDefault()
            const f = new FormData(e.currentTarget)
            save.mutate({ name: f.get('name'), maxAttempts: Number(f.get('maxAttempts')), initialDelayMs: Math.round(Number(f.get('initial')) * 1000), multiplier: Number(f.get('multiplier')), maxDelayMs: Math.round(Number(f.get('max')) * 1000), deadLetter: f.has('deadLetter') })
          }}>
            <Field label="Name" error={fields.name}><input name="name" required maxLength={80} defaultValue={current?.name} readOnly={current?.name === 'default'} /></Field>
            <div className="grid gap-4 sm:grid-cols-2">
              <Field label="Attempts in total" error={fields.maxAttempts}><input name="maxAttempts" type="number" min={1} max={50} required defaultValue={current?.maxAttempts ?? 4} /></Field>
              <Field label="First delay in seconds" error={fields.initialDelayMs}><input name="initial" type="number" min={0} step="any" required defaultValue={(current?.initialDelayMs ?? 1000) / 1000} /></Field>
              <Field label="Multiply the delay by" error={fields.multiplier}><input name="multiplier" type="number" min={1} step="any" required defaultValue={current?.multiplier ?? 2} /></Field>
              <Field label="Longest delay in seconds" error={fields.maxDelayMs}><input name="max" type="number" min={0} step="any" required defaultValue={(current?.maxDelayMs ?? 60000) / 1000} /></Field>
            </div>
            <Checkbox name="deadLetter" label="Collect under Dead letters after the last attempt" defaultChecked={current?.deadLetter ?? true} />
            {current && <p className="text-muted">Applies to jobs created from now on.</p>}
            <ErrorNote error={save.error} />
            <div className="flex justify-end"><Button type="submit" variant="primary" busy={save.isPending}>Save policy</Button></div>
          </form>
        </Dialog>
      )}
      {deleting && <Confirm title={`Delete ${deleting.name}?`} action="Delete policy" keep="Keep policy" busy={remove.isPending} error={remove.error} onConfirm={() => remove.mutate(deleting)} onClose={() => setDeleting(undefined)}>Jobs that already use it keep their settings.</Confirm>}
    </section>
  )
}
