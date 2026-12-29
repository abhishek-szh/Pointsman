import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Background, Controls, ReactFlow } from '@xyflow/react'
import { useMemo } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { api } from '../api'
import { edgeStyle, nodeTypes } from '../components/canvas'
import { useSession } from '../components/session'
import { Button, ErrorNote, Facts, JsonBlock, Loaded, PageHeader, Status, Table } from '../components/ui'
import { durationBetween, formatDate, humanize } from '../format'
import { toFlow, type FlowNode } from '../graph'
import type { RunView } from '../types'

export default function RunDetail() {
  const { id } = useParams()
  const query = useQuery({ queryKey: ['run', id], queryFn: () => api.get<RunView>(`/runs/${id}`) })
  return <Loaded query={query}>{(view) => <Run view={view} />}</Loaded>
}

function Run({ view }: { view: RunView }) {
  const { run, jobs } = view
  const { can } = useSession()
  const navigate = useNavigate()
  const queries = useQueryClient()
  const cancel = useMutation({ mutationFn: () => api.post(`/runs/${run.id}/cancel`), onSuccess: () => queries.invalidateQueries() })
  const { nodes, edges } = useMemo(() => {
    const flow = toFlow(view.graph)
    const byKey = new Map(view.jobs.map((j) => [j.nodeKey, j]))
    return {
      edges: flow.edges,
      nodes: flow.nodes.map((n): FlowNode => ({ ...n, data: { ...n.data, status: byKey.get(n.id)?.status ?? (view.run.status === 'SUCCEEDED' ? 'SKIPPED' : undefined) } })),
    }
  }, [view])
  return (
    <>
      <PageHeader title={`Run of ${run.workflowName}`} intro={<Status value={run.status} />}>
        {run.status === 'RUNNING' && can('DEVELOPER') && <Button busy={cancel.isPending} onClick={() => cancel.mutate()}>Cancel run</Button>}
      </PageHeader>
      <ErrorNote error={cancel.error} />
      <div className="panel mb-6 h-[26rem]">
        <ReactFlow nodes={nodes} edges={edges} nodeTypes={nodeTypes} defaultEdgeOptions={edgeStyle} fitView fitViewOptions={{ maxZoom: 1 }}
          nodesDraggable={false} nodesConnectable={false} edgesFocusable={false}
          onNodeClick={(_, node) => { const job = jobs.find((j) => j.nodeKey === node.id); if (job) navigate(`/jobs/${job.id}`) }}>
          <Background color="var(--color-line)" /><Controls showInteractive={false} />
        </ReactFlow>
      </div>
      <div className="grid gap-6 lg:grid-cols-[1fr_22rem]">
        <Table caption="Steps" rows={jobs} rowKey={(j) => j.id} empty={null} columns={[
          { header: 'Step', cell: (j) => <Link className="link" to={`/jobs/${j.id}`}>{j.nodeKey}</Link> },
          { header: 'Status', cell: (j) => <Status value={j.status} /> },
          { header: 'Attempts', numeric: true, cell: (j) => j.attempt },
          { header: 'Problem', cell: (j) => j.errorMessage ?? '' },
        ]} />
        <div className="grid content-start gap-4">
          <Facts items={[
            ['Started', formatDate(run.startedAt)], ['Duration', durationBetween(run.startedAt, run.finishedAt)], ['Trigger', humanize(run.triggerType)],
            ['Workflow', <Link className="link" to={`/workflows/${run.workflowId}`}>{run.workflowName}, version {run.version}</Link>], ['Correlation id', view.correlationId],
          ]} />
          <h3>Input</h3>
          <JsonBlock value={view.input} />
        </div>
      </div>
    </>
  )
}
