import { useQuery } from '@tanstack/react-query'
import { Link, useNavigate } from 'react-router-dom'
import { api } from '../api'
import { useSession } from '../components/session'
import { Button, Empty, Loaded, PageHeader, Pager, Status, Table } from '../components/ui'
import { durationBetween, formatRelative, humanize } from '../format'
import type { Page, RunSummary, WorkflowSummary } from '../types'
import { useState } from 'react'

export function Workflows() {
  const { can } = useSession()
  const navigate = useNavigate()
  const query = useQuery({ queryKey: ['workflows'], queryFn: () => api.get<WorkflowSummary[]>('/workflows') })
  const create = can('DEVELOPER') && <Button variant="primary" onClick={() => navigate('/workflows/new')}>New workflow</Button>
  return (
    <>
      <PageHeader title="Workflows">{create}</PageHeader>
      <Loaded query={query}>
        {(workflows) => (
          <Table caption="Workflows" rows={workflows} rowKey={(w) => w.id}
            empty={<Empty title="No workflows yet">A workflow connects tasks, conditions and delays into a graph that runs as one unit.</Empty>}
            columns={[
              { header: 'Name', cell: (w) => <><Link className="link font-medium" to={`/workflows/${w.id}`}>{w.name}</Link>{w.description && <div className="text-muted text-sm">{w.description}</div>}</> },
              { header: 'Status', cell: (w) => <Status value={w.status} /> },
              { header: 'Active version', cell: (w) => w.activeVersion === null ? 'None' : w.activeVersion === w.latestVersion ? w.activeVersion : `${w.activeVersion}, draft ${w.latestVersion} waiting` },
              { header: 'Steps', numeric: true, cell: (w) => w.nodeCount },
              { header: 'Last run', cell: (w) => (w.lastRunStatus && w.lastRunAt ? <><Status value={w.lastRunStatus} /> <span className="text-muted">{formatRelative(w.lastRunAt)}</span></> : 'Never') },
            ]} />
        )}
      </Loaded>
      <h2 className="mt-10 mb-3">Recent runs</h2>
      <Runs />
    </>
  )
}

export function Runs({ workflowId }: { workflowId?: string }) {
  const [page, setPage] = useState(0)
  const query = useQuery({
    queryKey: ['runs', workflowId, page],
    queryFn: () => api.get<Page<RunSummary>>(`/runs?size=10&page=${page}${workflowId ? `&workflowId=${workflowId}` : ''}`),
  })
  return (
    <Loaded query={query}>
      {(runs) => (
        <>
          <Table caption="Runs" rows={runs.items} rowKey={(r) => r.id} empty={<Empty title="No runs yet">Activate a workflow and run it, or give it a schedule.</Empty>}
            columns={[
              { header: 'Started', cell: (r) => <Link className="link" to={`/runs/${r.id}`}>{formatRelative(r.startedAt)}</Link> },
              ...(workflowId ? [] : [{ header: 'Workflow', cell: (r: RunSummary) => r.workflowName }]),
              { header: 'Status', cell: (r) => <Status value={r.status} /> },
              { header: 'Version', numeric: true, cell: (r) => r.version },
              { header: 'Trigger', cell: (r) => humanize(r.triggerType) },
              { header: 'Duration', numeric: true, cell: (r) => durationBetween(r.startedAt, r.finishedAt) },
            ]} />
          <Pager {...runs} onPage={setPage} />
        </>
      )}
    </Loaded>
  )
}
