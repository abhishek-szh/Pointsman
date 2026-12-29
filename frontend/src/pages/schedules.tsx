import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link } from 'react-router-dom'
import { api, ApiError } from '../api'
import { useSession } from '../components/session'
import { JsonField, TaskConfig, TaskTypeField } from '../components/task-config'
import { Button, Checkbox, Confirm, Dialog, Empty, ErrorNote, Field, Loaded, PageHeader, PrioritySelect, Status, Table } from '../components/ui'
import { formatDate, formatRelative } from '../format'
import type { Json, Priority, Schedule, WorkflowSummary } from '../types'

const ZONES = Intl.supportedValuesOf('timeZone')
const LOCAL = Intl.DateTimeFormat().resolvedOptions().timeZone

const request = (s: Schedule, enabled: boolean) => ({
  name: s.name, workflowId: s.workflowId, taskType: s.taskType, payload: s.payload, priority: s.priority, cron: s.cron, timezone: s.timezone,
  runAt: s.cron ? null : s.nextFireAt, enabled,
})

export function Schedules() {
  const { can } = useSession()
  const editable = can('DEVELOPER')
  const queries = useQueryClient()
  const [editing, setEditing] = useState<Schedule | 'new'>()
  const [deleting, setDeleting] = useState<Schedule>()
  const query = useQuery({ queryKey: ['schedules'], queryFn: () => api.get<Schedule[]>('/schedules'), refetchInterval: 5000 })
  const refresh = () => queries.invalidateQueries({ queryKey: ['schedules'] })
  const toggle = useMutation({ mutationFn: (s: Schedule) => api.put(`/schedules/${s.id}`, request(s, !s.enabled)), onSuccess: refresh })
  const remove = useMutation({ mutationFn: (s: Schedule) => api.delete(`/schedules/${s.id}`), onSuccess: () => { setDeleting(undefined); void refresh() } })
  return (
    <>
      <PageHeader title="Schedules">{editable && <Button variant="primary" onClick={() => setEditing('new')}>New schedule</Button>}</PageHeader>
      <ErrorNote error={toggle.error} />
      <Loaded query={query}>{(schedules) => (
        <Table caption="Schedules" rows={schedules} rowKey={(s) => s.id} empty={<Empty title="No schedules yet">Run a workflow or a single task at fixed times, or once later.</Empty>} columns={[
          { header: 'Name', cell: (s) => <span className="font-medium">{s.name}</span> },
          { header: 'Status', cell: (s) => <Status value={s.enabled ? 'ACTIVE' : s.cron ? 'PAUSED' : s.lastFireAt ? 'SUCCEEDED' : 'PAUSED'} /> },
          { header: 'Starts', cell: (s) => (s.workflowId ? <Link className="link" to={`/workflows/${s.workflowId}`}>{s.workflowName}</Link> : s.taskType) },
          { header: 'When', cell: (s) => (s.cron ? <><code>{s.cron}</code><div className="text-muted text-sm">{s.timezone}</div></> : 'Once') },
          { header: 'Next', cell: (s) => (s.enabled && s.nextFireAt ? <span title={formatDate(s.nextFireAt)}>{formatRelative(s.nextFireAt)}</span> : '') },
          { header: 'Last', cell: (s) => <>{s.lastFireAt ? <span title={formatDate(s.lastFireAt)}>{formatRelative(s.lastFireAt)}</span> : 'Never'}{s.lastError && <div className="text-danger max-w-[36ch] text-sm">{s.lastError}</div>}</> },
          ...(editable ? [{ header: 'Actions', hideLabel: true, cell: (s: Schedule) => (
            <div className="flex justify-end gap-3">
              {(s.cron || s.nextFireAt) && <button type="button" className="link" disabled={toggle.isPending} onClick={() => toggle.mutate(s)}>{s.enabled ? 'Pause' : 'Resume'}</button>}
              <button type="button" className="link" onClick={() => setEditing(s)}>Edit</button>
              <button type="button" className="link" onClick={() => { remove.reset(); setDeleting(s) }}>Delete</button>
            </div>) }] : []),
        ]} />
      )}</Loaded>
      {editing && <ScheduleDialog schedule={editing === 'new' ? undefined : editing} onClose={() => setEditing(undefined)} onSaved={() => { setEditing(undefined); void refresh() }} />}
      {deleting && <Confirm title={`Delete ${deleting.name}?`} action="Delete schedule" keep="Keep schedule" busy={remove.isPending} error={remove.error} onConfirm={() => remove.mutate(deleting)} onClose={() => setDeleting(undefined)}>Jobs it has already started are not affected.</Confirm>}
    </>
  )
}

/** The value a datetime-local input expects: local time without a zone. */
const localInput = (iso: string | null | undefined) => (iso ? new Date(new Date(iso).getTime() - new Date(iso).getTimezoneOffset() * 60_000).toISOString().slice(0, 16) : '')

function ScheduleDialog({ schedule, onClose, onSaved }: { schedule?: Schedule; onClose: () => void; onSaved: () => void }) {
  const [target, setTarget] = useState(schedule?.taskType ? 'task' : 'workflow')
  const [when, setWhen] = useState(schedule && !schedule.cron ? 'once' : 'cron')
  const [taskType, setTaskType] = useState(schedule?.taskType ?? '')
  const [payload, setPayload] = useState<Json>(schedule?.payload ?? {})
  const [priority, setPriority] = useState<Priority>(schedule?.priority ?? 'NORMAL')
  const workflows = useQuery({ queryKey: ['workflows'], queryFn: () => api.get<WorkflowSummary[]>('/workflows') })
  const save = useMutation({
    mutationFn: (f: FormData) => {
      const body = {
        name: f.get('name'), workflowId: target === 'workflow' ? f.get('workflowId') : null, taskType: target === 'task' ? taskType : null, payload, priority,
        cron: when === 'cron' ? f.get('cron') : null, timezone: f.get('timezone') ?? 'UTC', runAt: when === 'once' ? new Date(String(f.get('runAt'))).toISOString() : null, enabled: f.has('enabled'),
      }
      return schedule ? api.put(`/schedules/${schedule.id}`, body) : api.post('/schedules', body)
    },
    onSuccess: onSaved,
  })
  const fields = save.error instanceof ApiError ? save.error.fields : {}
  const choice = (name: string, value: string, set: (v: string) => void, options: [string, string][]) => (
    <div className="flex gap-5">{options.map(([v, label]) => <label key={v} className="flex items-center gap-2"><input type="radio" className="accent-accent size-4" name={name} checked={value === v} onChange={() => set(v)} /> {label}</label>)}</div>
  )
  return (
    <Dialog title={schedule ? `Edit ${schedule.name}` : 'New schedule'} onClose={onClose}>
      <form className="grid gap-4" onSubmit={(e) => { e.preventDefault(); save.mutate(new FormData(e.currentTarget)) }}>
        <Field label="Name" error={fields.name}><input name="name" required maxLength={120} defaultValue={schedule?.name} /></Field>
        <fieldset className="grid gap-4"><legend className="mb-1 font-medium">Start</legend>
          {choice('target', target, (t) => { setTarget(t); setPayload({}) }, [['workflow', 'A workflow'], ['task', 'A single task']])}
          {target === 'workflow' ? <>
            <Field label="Workflow"><select name="workflowId" required defaultValue={schedule?.workflowId ?? ''} key={workflows.data?.length}><option value="">Choose…</option>{workflows.data?.map((w) => <option key={w.id} value={w.id}>{w.name}{w.status === 'ACTIVE' ? '' : ' (not active)'}</option>)}</select></Field>
            <JsonField label="Input" value={payload} onChange={(v) => setPayload((v ?? {}) as Json)} objectOnly />
          </> : <>
            <TaskTypeField value={taskType} onChange={(t) => { setTaskType(t); setPayload({}) }} />
            <TaskConfig key={taskType} taskType={taskType} value={payload} onChange={setPayload} />
            <Field label="Priority"><PrioritySelect value={priority} onChange={setPriority} /></Field>
          </>}
        </fieldset>
        <fieldset className="grid gap-4"><legend className="mb-1 font-medium">When</legend>
          {choice('when', when, setWhen, [['cron', 'Repeatedly'], ['once', 'Once']])}
          {when === 'cron' ? (
            <div className="grid gap-4 sm:grid-cols-2">
              <Field label="Cron expression" hint="Minute, hour, day, month, weekday. 0 9 * * MON-FRI is 9:00 on weekdays." error={fields.cron}><input name="cron" required defaultValue={schedule?.cron ?? '0 9 * * *'} /></Field>
              <Field label="Time zone"><select name="timezone" defaultValue={schedule?.timezone ?? LOCAL}>{[...new Set(['UTC', LOCAL, schedule?.timezone ?? 'UTC', ...ZONES])].map((z) => <option key={z}>{z}</option>)}</select></Field>
            </div>
          ) : <Field label="Start at" hint={`Your local time (${LOCAL}).`}><input name="runAt" type="datetime-local" required defaultValue={localInput(schedule?.nextFireAt)} /></Field>}
        </fieldset>
        <Checkbox name="enabled" label="Enabled" defaultChecked={schedule?.enabled ?? true} />
        <ErrorNote error={save.error} />
        <div className="flex justify-end"><Button type="submit" variant="primary" busy={save.isPending}>Save schedule</Button></div>
      </form>
    </Dialog>
  )
}
