import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link } from 'react-router-dom'
import { api, ApiError } from '../api'
import { useSession } from '../components/session'
import { useToast } from '../components/toast'
import { Button, Confirm, Dialog, Empty, ErrorNote, Facts, Field, Loaded, PageHeader, Pager, Table } from '../components/ui'
import { formatDate, humanize } from '../format'
import type { AuditEntry, Member, Organization, Page, Role } from '../types'

const ROLES: { value: Role; label: string; about: string }[] = [
  { value: 'VIEWER', label: 'Viewer', about: 'sees everything except the audit log' },
  { value: 'DEVELOPER', label: 'Developer', about: 'also edits workflows and runs jobs' },
  { value: 'ORGANIZATION_ADMIN', label: 'Administrator', about: 'also manages members, queues and settings' },
]
const RoleOptions = () => ROLES.map((r) => <option key={r.value} value={r.value}>{r.label}</option>)

export function Settings() {
  const { user, can } = useSession()
  const queries = useQueryClient()
  const toast = useToast()
  const [creating, setCreating] = useState(false)
  const query = useQuery({ queryKey: ['organizations'], queryFn: () => api.get<Organization[]>('/organizations') })
  const refresh = () => queries.invalidateQueries({ queryKey: ['organizations'] })
  const rename = useMutation({ mutationFn: (name: string) => api.put<Organization>('/organization', { name }), onSuccess: (o) => { void refresh(); toast({ kind: 'success', text: `Saved ${o.name}` }) } })
  const create = useMutation({ mutationFn: (name: string) => api.post<Organization>('/organizations', { name }), onSuccess: (o) => { setCreating(false); void refresh(); toast({ kind: 'success', text: `Created ${o.name}. Switch to it at the bottom of the menu.` }) } })
  return (
    <>
      <PageHeader title="Organization settings"><Button onClick={() => { create.reset(); setCreating(true) }}>New organization</Button></PageHeader>
      <Loaded query={query}>{(organizations) => {
        const current = organizations.find((o) => o.id === user.organizationId)
        return current ? (
          <div className="grid max-w-xl gap-8">
            <form className="grid gap-4" onSubmit={(e) => { e.preventDefault(); rename.mutate(String(new FormData(e.currentTarget).get('name'))) }}>
              <Field label="Name" hint={can('ORGANIZATION_ADMIN') ? undefined : 'Only administrators can change this.'}><input key={current.name} name="name" required maxLength={120} defaultValue={current.name} disabled={!can('ORGANIZATION_ADMIN')} /></Field>
              <ErrorNote error={rename.error} />
              {can('ORGANIZATION_ADMIN') && <div><Button type="submit" variant="primary" busy={rename.isPending}>Save name</Button></div>}
            </form>
            <Facts items={[['Identifier', current.slug], ['Organization id', current.id], ['Created', formatDate(current.createdAt)], ['Your role', humanize(current.role)]]} />
            <p className="text-muted">Limits are set per <Link className="link" to="/queues">queue</Link>, retries per <Link className="link" to="/failures">retry policy</Link>.</p>
          </div>
        ) : null
      }}</Loaded>
      {creating && (
        <Dialog title="New organization" onClose={() => setCreating(false)}>
          <form className="grid gap-4" onSubmit={(e) => { e.preventDefault(); create.mutate(String(new FormData(e.currentTarget).get('name'))) }}>
            <Field label="Name" hint="Workflows, jobs and members are separate for each organization."><input name="name" required maxLength={120} /></Field>
            <ErrorNote error={create.error} />
            <div className="flex justify-end"><Button type="submit" variant="primary" busy={create.isPending}>Create organization</Button></div>
          </form>
        </Dialog>
      )}
    </>
  )
}

export function Members() {
  const { user, can } = useSession()
  const admin = can('ORGANIZATION_ADMIN')
  const queries = useQueryClient()
  const toast = useToast()
  const [adding, setAdding] = useState(false)
  const [removing, setRemoving] = useState<Member>()
  const query = useQuery({ queryKey: ['members'], queryFn: () => api.get<Member[]>('/organization/members') })
  const refresh = () => queries.invalidateQueries({ queryKey: ['members'] })
  const add = useMutation({ mutationFn: (body: object) => api.post<Member>('/organization/members', body), onSuccess: (m) => { setAdding(false); void refresh(); toast({ kind: 'success', text: `Added ${m.displayName}` }) } })
  const change = useMutation({ mutationFn: ({ id, role }: { id: string; role: string }) => api.put(`/organization/members/${id}`, { role }), onSettled: refresh })
  const remove = useMutation({ mutationFn: (m: Member) => api.delete(`/organization/members/${m.userId}`), onSuccess: () => { setRemoving(undefined); void refresh() } })
  const lock = useMutation({ mutationFn: (m: Member) => api.put(`/users/${m.userId}/enabled`, { enabled: !m.enabled }), onSettled: refresh })
  const fields = add.error instanceof ApiError ? add.error.fields : {}
  return (
    <>
      <PageHeader title="Members" intro="A changed role signs the person out, so it takes effect at once.">{admin && <Button variant="primary" onClick={() => { add.reset(); setAdding(true) }}>Add member</Button>}</PageHeader>
      <div className="mb-4 empty:hidden"><ErrorNote error={change.error ?? lock.error} /></div>
      <Loaded query={query}>{(members) => (
        <Table caption="Members" rows={members} rowKey={(m) => m.userId} empty={null} columns={[
          { header: 'Name', cell: (m) => <><span className="font-medium">{m.displayName}</span>{m.userId === user.id && ' (you)'}<div className="text-muted text-sm break-all">{m.email}</div></> },
          { header: 'Role', cell: (m) => admin && m.userId !== user.id
            ? <select aria-label={`Role of ${m.displayName}`} className="control w-auto" value={m.role} disabled={change.isPending} onChange={(e) => change.mutate({ id: m.userId, role: e.target.value })}><RoleOptions /></select>
            : ROLES.find((r) => r.value === m.role)?.label },
          { header: 'Joined', cell: (m) => formatDate(m.joinedAt) },
          ...(admin ? [{ header: 'Actions', hideLabel: true, cell: (m: Member) => m.userId !== user.id && (
            <div className="flex justify-end gap-3">
              {can('SUPER_ADMIN') && <button type="button" className="link" disabled={lock.isPending} onClick={() => lock.mutate(m)}>{m.enabled ? 'Lock account' : 'Unlock account'}</button>}
              <button type="button" className="link" onClick={() => { remove.reset(); setRemoving(m) }}>Remove</button>
            </div>) }] : []),
        ]} />
      )}</Loaded>
      {adding && (
        <Dialog title="Add member" onClose={() => setAdding(false)}>
          <form className="grid gap-4" onSubmit={(e) => { e.preventDefault(); add.mutate(Object.fromEntries(new FormData(e.currentTarget))) }}>
            <Field label="Email" hint="The person must have registered already." error={fields.email}><input name="email" type="email" required /></Field>
            <Field label="Role" hint={ROLES.map((r) => `${r.label} ${r.about}.`).join(' ')}><select name="role" defaultValue="DEVELOPER"><RoleOptions /></select></Field>
            <ErrorNote error={add.error} />
            <div className="flex justify-end"><Button type="submit" variant="primary" busy={add.isPending}>Add member</Button></div>
          </form>
        </Dialog>
      )}
      {removing && <Confirm title={`Remove ${removing.displayName}?`} action="Remove member" keep="Keep member" busy={remove.isPending} error={remove.error} onConfirm={() => remove.mutate(removing)} onClose={() => setRemoving(undefined)}>They lose access at once. Their workflows and jobs stay.</Confirm>}
    </>
  )
}

export function Audit() {
  const [page, setPage] = useState(0)
  const [action, setAction] = useState('')
  const query = useQuery({ queryKey: ['audit', action, page], queryFn: () => api.get<Page<AuditEntry>>(`/audit-events?page=${page}&action=${action}`), placeholderData: keepPreviousData })
  return (
    <>
      <PageHeader title="Audit log" />
      <div className="mb-4 max-w-xs">
        <Field label="Show">
          <select value={action} onChange={(e) => { setAction(e.target.value); setPage(0) }}>
            <option value="">Everything</option>
            {[['WORKFLOW', 'Workflows'], ['RUN', 'Runs'], ['JOB', 'Jobs, including recoveries'], ['SCHEDULE', 'Schedules'], ['QUEUE', 'Queues'], ['RETRY_POLICY', 'Retry policies'], ['MEMBER', 'Members'], ['LOG', 'Sign-ins and sign-outs']].map(([v, l]) => <option key={v} value={v}>{l}</option>)}
          </select>
        </Field>
      </div>
      <Loaded query={query}>{(entries) => (
        <>
          <Table caption="Audit log" rows={entries.items} rowKey={(e) => e.id} empty={<Empty title="Nothing recorded" />} columns={[
            { header: 'Time', cell: (e) => <span className="whitespace-nowrap tabular-nums">{formatDate(e.createdAt)}</span> },
            { header: 'Who', cell: (e) => <span className="[overflow-wrap:anywhere]">{e.userEmail ?? 'FlowForge'}</span> },
            { header: 'What', cell: (e) => humanize(e.action) },
            { header: 'Which', cell: (e) => <AuditTarget entry={e} /> },
            { header: 'Details', cell: (e) => <span className="text-sm break-words">{Object.entries(e.details).map(([k, v]) => `${k}: ${String(v)}`).join(', ')}</span> },
          ]} />
          <Pager {...entries} onPage={setPage} />
        </>
      )}</Loaded>
    </>
  )
}

function AuditTarget({ entry }: { entry: AuditEntry }) {
  const path = { workflow: 'workflows', workflow_run: 'runs', job: 'jobs' }[entry.resourceType]
  const text = `${humanize(entry.resourceType.toUpperCase())} ${entry.resourceId.slice(0, 8)}`
  return path ? <Link className="link" to={`/${path}/${entry.resourceId}`}>{text}</Link> : <span title={entry.resourceId}>{text}</span>
}
