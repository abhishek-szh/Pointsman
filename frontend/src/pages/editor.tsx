import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { addEdge, Background, Controls, ReactFlow, useEdgesState, useNodesState, type Connection, type ReactFlowInstance } from '@xyflow/react'
import { useEffect, useState } from 'react'
import { useBlocker, useNavigate, useParams } from 'react-router-dom'
import { api, ApiError } from '../api'
import { edgeStyle, nodeTypes } from '../components/canvas'
import { useSession } from '../components/session'
import { JsonField, TaskConfig, TaskTypeField } from '../components/task-config'
import { useToast } from '../components/toast'
import { Button, Confirm, Dialog, ErrorNote, Field, Loaded, PageHeader, PrioritySelect, Status } from '../components/ui'
import { arrange, flowEdge, nextKey, toFlow, toGraph, type FlowNode, type NodeData } from '../graph'
import type { Json, NodeType, Problem, Queue, RetryPolicy, Workflow } from '../types'
import { Runs } from './workflows'

export default function EditorPage() {
  const { id } = useParams()
  const query = useQuery({ queryKey: ['workflow', id], queryFn: () => api.get<Workflow>(`/workflows/${id}`), enabled: !!id, refetchInterval: false, refetchOnWindowFocus: false })
  if (!id) return <Editor />
  return <Loaded query={query}>{(workflow) => <Editor key={workflow.id} workflow={workflow} />}</Loaded>
}

const DEFAULTS: Record<NodeType, { prefix: string; label: string; config: Json }> = {
  TASK: { prefix: 'task', label: 'Task', config: {} },
  CONDITION: { prefix: 'condition', label: 'Condition', config: { operator: 'EQ' } },
  DELAY: { prefix: 'delay', label: 'Delay', config: { delaySeconds: 60 } },
}

function Editor({ workflow }: { workflow?: Workflow }) {
  const { can } = useSession()
  const editable = can('DEVELOPER')
  const queries = useQueryClient()
  const navigate = useNavigate()
  const toast = useToast()
  const initial = toFlow(workflow?.graph ?? { nodes: [], edges: [] })
  const [nodes, setNodes, onNodesChange] = useNodesState<FlowNode>(initial.nodes)
  const [edges, setEdges, onEdgesChange] = useEdgesState(initial.edges)
  const [name, setName] = useState(workflow?.name ?? '')
  const [description, setDescription] = useState(workflow?.description ?? '')
  const [selected, setSelected] = useState<string>()
  const [problems, setProblems] = useState<Problem[]>(workflow?.problems ?? [])
  const [running, setRunning] = useState(false)
  const [canvas, setCanvas] = useState<ReactFlowInstance<FlowNode>>()

  const content = JSON.stringify({ name, description, graph: toGraph(nodes, edges) })
  const [saved, setSaved] = useState(content)
  const dirty = content !== saved
  const leaving = useBlocker(({ currentLocation, nextLocation }) => dirty && currentLocation.pathname !== nextLocation.pathname)
  useLeaveWarning(dirty)

  const accept = (w: Workflow) => {
    queries.setQueryData(['workflow', w.id], w)
    void queries.invalidateQueries({ queryKey: ['workflows'] })
    setProblems(w.problems)
  }
  const showProblems = (error: Error) => { if (error instanceof ApiError && error.problems.length) setProblems(error.problems) }

  const save = useMutation({
    mutationFn: async () => {
      const body = { ...JSON.parse(content), revision: workflow?.revision }
      const result = workflow ? await api.put<Workflow>(`/workflows/${workflow.id}`, body) : await api.post<Workflow>('/workflows', body)
      return { result, content }
    },
    onSuccess: ({ result, content }) => {
      setSaved(content)
      accept(result)
      toast({ kind: 'success', text: `Saved ${result.name}` })
    },
    onError: showProblems,
  })
  const change = useMutation({
    mutationFn: async (action: 'activate' | 'pause' | 'resume' | 'deactivate') => {
      if (dirty) await save.mutateAsync()
      return api.post<Workflow>(`/workflows/${workflow!.id}/${action}`)
    },
    onSuccess: accept,
    onError: showProblems,
  })
  const cancelRuns = useMutation({
    mutationFn: () => api.post<{ cancelledRuns: number }>(`/workflows/${workflow!.id}/cancel`),
    onSuccess: ({ cancelledRuns }) => { void queries.invalidateQueries({ queryKey: ['runs'] }); toast({ kind: 'success', text: cancelledRuns === 0 ? 'No run was active' : `Cancelled ${cancelledRuns} runs` }) },
    onError: (e) => toast({ kind: 'error', text: e.message }),
  })
  const validate = useMutation({
    mutationFn: () => api.post<{ valid: boolean; problems: Problem[] }>('/workflows/validate', toGraph(nodes, edges)),
    onSuccess: (r) => { setProblems(r.problems); if (r.valid) toast({ kind: 'success', text: 'The workflow is valid' }) },
  })
  // A new workflow gets its own address once the saved state has settled, so the leave warning stays quiet.
  const createdId = !workflow && !dirty ? save.data?.result.id : undefined
  useEffect(() => { if (createdId) navigate(`/workflows/${createdId}`, { replace: true }) }, [createdId, navigate])

  const add = (type: NodeType) => {
    const key = nextKey(DEFAULTS[type].prefix, nodes.map((n) => n.id))
    const right = Math.max(0, ...nodes.map((n) => n.position.x + 280))
    const data: NodeData = { name: key.replace('-', ' ').replace(/^./, (c) => c.toUpperCase()), type, taskType: type === 'TASK' ? '' : null, config: DEFAULTS[type].config, priority: 'NORMAL', timeoutMs: 60_000, queueId: null, retryPolicyId: null }
    setNodes((all) => [...all.map((n) => ({ ...n, selected: false })), { id: key, type: 'step', position: { x: right, y: 80 }, data, selected: true }])
    setSelected(key)
  }
  const connect = (c: Connection) => setEdges((all) => addEdge(flowEdge(c.source, c.target, c.sourceHandle ? c.sourceHandle === 'true' : null), all))
  const update = (key: string, patch: Partial<NodeData>) => setNodes((all) => all.map((n) => (n.id === key ? { ...n, data: { ...n.data, ...patch } } : n)))
  const remove = (key: string) => {
    setNodes((all) => all.filter((n) => n.id !== key))
    setEdges((all) => all.filter((e) => e.source !== key && e.target !== key))
  }

  const current = nodes.find((n) => n.id === selected)
  const shown = nodes.map((n) => ({ ...n, data: { ...n.data, problem: problems.find((p) => p.nodeKey === n.id)?.message } }))
  const status = workflow?.status
  const busy = save.isPending || change.isPending
  return (
    <>
      <PageHeader title={workflow ? workflow.name : 'New workflow'} intro={workflow && (
        <span className="flex flex-wrap gap-x-5"><Status value={workflow.status} />
          <span>{workflow.versionStatus === 'DRAFT' ? `Editing draft ${workflow.version}` : `Version ${workflow.version}; saving a change starts version ${workflow.version + 1}`}{workflow.activeVersion && workflow.activeVersion !== workflow.version ? `, version ${workflow.activeVersion} is active` : ''}</span>
        </span>)}>
        {editable && <>
          <Button busy={validate.isPending} onClick={() => validate.mutate()}>Check</Button>
          <Button variant={dirty ? 'primary' : 'secondary'} busy={busy} disabled={!name.trim() || !dirty} onClick={() => save.mutate()}>Save</Button>
          {workflow && (workflow.versionStatus === 'DRAFT' || dirty || status === 'INACTIVE') && <Button busy={busy} onClick={() => change.mutate('activate')}>{dirty ? 'Save and activate' : 'Activate'}</Button>}
          {status === 'ACTIVE' && <><Button busy={busy} onClick={() => change.mutate('pause')}>Pause</Button><Button variant={dirty ? 'secondary' : 'primary'} onClick={() => setRunning(true)}>Run</Button></>}
          {status === 'PAUSED' && <Button busy={busy} onClick={() => change.mutate('resume')}>Resume</Button>}
        </>}
      </PageHeader>
      <div className="mb-4 grid gap-3 empty:hidden">
        <ErrorNote error={save.error ?? change.error ?? validate.error} />
        {problems.length > 0 && (
          <div className="border-lamp-amber rounded-md border-2 bg-white px-4 py-3">
            <p className="font-medium">To fix before activation</p>
            <ul className="mt-1 list-disc pl-5">
              {problems.map((p, i) => <li key={i}>{p.nodeKey ? <button type="button" className="link" onClick={() => setSelected(p.nodeKey!)}>{nodes.find((n) => n.id === p.nodeKey)?.data.name ?? p.nodeKey}</button> : null}{p.nodeKey ? ': ' : ''}{p.message}</li>)}
            </ul>
          </div>
        )}
      </div>
      <div className="mb-4 grid gap-4 sm:grid-cols-2">
        <Field label="Name"><input value={name} maxLength={120} disabled={!editable} onChange={(e) => setName(e.target.value)} /></Field>
        <Field label="Description"><input value={description} maxLength={1000} disabled={!editable} onChange={(e) => setDescription(e.target.value)} /></Field>
      </div>
      <div className="panel overflow-hidden lg:grid lg:h-[36rem] lg:grid-cols-[1fr_21rem]">
        <div className="flex h-[26rem] flex-col lg:h-auto">
          {editable && (
            <div className="border-line flex flex-wrap items-center gap-2 border-b p-2">
              {(Object.keys(DEFAULTS) as NodeType[]).map((t) => <Button key={t} onClick={() => add(t)}>Add {DEFAULTS[t].label.toLowerCase()}</Button>)}
              <Button disabled={nodes.length < 2} onClick={() => { setNodes(arrange(nodes, edges)); requestAnimationFrame(() => void canvas?.fitView({ maxZoom: 1 })) }}>Arrange</Button>
              <span className="text-muted text-sm max-sm:hidden">Drag from dot to dot to connect.</span>
            </div>
          )}
          <div className="min-h-0 flex-1">
            <ReactFlow nodes={shown} edges={edges} onInit={setCanvas} elevateEdgesOnSelect={false} nodeTypes={nodeTypes} defaultEdgeOptions={edgeStyle} onNodesChange={onNodesChange} onEdgesChange={onEdgesChange}
              onConnect={connect} isValidConnection={(c) => c.source !== c.target} onNodeClick={(_, n) => setSelected(n.id)} onPaneClick={() => setSelected(undefined)}
              nodesDraggable={editable} nodesConnectable={editable} deleteKeyCode={editable ? ['Backspace', 'Delete'] : null} fitView fitViewOptions={{ maxZoom: 1 }}>
              <Background color="var(--color-line)" /><Controls showInteractive={false} />
            </ReactFlow>
          </div>
        </div>
        <aside aria-label="Step settings" className="border-line overflow-y-auto p-4 max-lg:border-t lg:border-l">
          {current ? (
            <fieldset key={current.id} disabled={!editable} className="grid gap-4">
              <NodeForm node={current} others={nodes.filter((n) => n.id !== current.id)} problem={problems.find((p) => p.nodeKey === current.id)?.message}
                onChange={(patch) => update(current.id, patch)}
                incoming={edges.filter((e) => e.target === current.id).map((e) => e.id)}
                onConnect={(source, branch) => setEdges((all) => addEdge(flowEdge(source, current.id, branch), all))}
                onDisconnect={(edgeId) => setEdges((all) => all.filter((e) => e.id !== edgeId))} />
              {editable && <Button onClick={() => { remove(current.id); setSelected(undefined) }}>Remove step</Button>}
            </fieldset>
          ) : <p className="text-muted">{nodes.length === 0 ? 'Add a step to begin.' : 'Select a step to change its settings.'}</p>}
        </aside>
      </div>
      {workflow && (
        <>
          <div className="mt-10 mb-3 flex flex-wrap items-center justify-between gap-3">
            <h2>Runs</h2>
            {editable && <div className="flex gap-2">
              <Button busy={cancelRuns.isPending} onClick={() => cancelRuns.mutate()}>Cancel active runs</Button>
              {(status === 'ACTIVE' || status === 'PAUSED') && <Button busy={busy} onClick={() => change.mutate('deactivate')}>Deactivate</Button>}
            </div>}
          </div>
          <Runs workflowId={workflow.id} />
        </>
      )}
      {leaving.state === 'blocked' && (
        <Confirm title="Leave without saving?" action="Discard changes" keep="Keep editing" busy={false} error={null} onConfirm={leaving.proceed} onClose={leaving.reset}>
          Your changes to {name || 'this workflow'} have not been saved.
        </Confirm>
      )}
      {running && workflow && <RunDialog workflow={workflow} onClose={() => setRunning(false)} />}
    </>
  )
}

/** The browser's own prompt, for closing the tab or loading another site. */
function useLeaveWarning(dirty: boolean) {
  useEffect(() => {
    if (!dirty) return
    const warn = (e: BeforeUnloadEvent) => e.preventDefault()
    window.addEventListener('beforeunload', warn)
    return () => window.removeEventListener('beforeunload', warn)
  }, [dirty])
}

const OPERATORS = { EQ: 'equals', NE: 'does not equal', GT: 'is greater than', GTE: 'is at least', LT: 'is less than', LTE: 'is at most', CONTAINS: 'contains', EXISTS: 'exists' }

function NodeForm({ node, others, incoming, problem, onChange, onConnect, onDisconnect }: {
  node: FlowNode; others: FlowNode[]; incoming: string[]; problem?: string; onChange: (patch: Partial<NodeData>) => void
  onConnect: (source: string, branch: boolean | null) => void; onDisconnect: (edgeId: string) => void
}) {
  const { data } = node
  const queues = useQuery({ queryKey: ['queues'], queryFn: () => api.get<Queue[]>('/queues') })
  const policies = useQuery({ queryKey: ['retry-policies'], queryFn: () => api.get<RetryPolicy[]>('/retry-policies') })
  const configure = (patch: Json) => onChange({ config: { ...data.config, ...patch } })
  return (
    <>
      <h2>{DEFAULTS[data.type].label}</h2>
      {problem && <p className="text-danger">{problem}</p>}
      <Field label="Name" hint={`Other steps refer to it as ${node.id}`}><input value={data.name} maxLength={120} onChange={(e) => onChange({ name: e.target.value })} /></Field>
      {data.type === 'DELAY' && <Field label="Wait in seconds"><input type="number" min={1} value={String(data.config.delaySeconds ?? '')} onChange={(e) => configure({ delaySeconds: Number(e.target.value) })} /></Field>}
      {data.type === 'CONDITION' && <>
        <Field label="Value to test" hint="input.amount, or nodes.task-1.status for the result of an earlier step"><input value={String(data.config.source ?? '')} onChange={(e) => configure({ source: e.target.value.trim() })} /></Field>
        <Field label="Comparison">
          <select value={String(data.config.operator ?? 'EQ')} onChange={(e) => configure({ operator: e.target.value })}>{Object.entries(OPERATORS).map(([v, l]) => <option key={v} value={v}>{l}</option>)}</select>
        </Field>
        {data.config.operator !== 'EXISTS' && <JsonField label="Compare with" hint={'A number, true, or text in quotes such as "paid"'} value={data.config.value} onChange={(value) => configure({ value })} />}
        <p className="text-muted text-sm">The filled dot is the way for yes, the hollow one for no.</p>
      </>}
      {data.type === 'TASK' && <>
        <TaskTypeField value={data.taskType ?? ''} onChange={(taskType) => onChange({ taskType, config: {} })} />
        <TaskConfig key={data.taskType} taskType={data.taskType ?? ''} value={data.config} onChange={(config) => onChange({ config })} />
        <Field label="Priority"><PrioritySelect value={data.priority} onChange={(priority) => onChange({ priority })} /></Field>
        <Field label="Timeout in seconds"><input type="number" min={0.1} step="any" value={data.timeoutMs / 1000} onChange={(e) => onChange({ timeoutMs: Math.max(100, Math.round(Number(e.target.value) * 1000)) })} /></Field>
        <Field label="Queue">
          <select value={data.queueId ?? ''} onChange={(e) => onChange({ queueId: e.target.value || null })}>
            <option value="">default</option>{queues.data?.filter((q) => q.name !== 'default').map((q) => <option key={q.id} value={q.id}>{q.name}</option>)}
          </select>
        </Field>
        <Field label="Retry policy">
          <select value={data.retryPolicyId ?? ''} onChange={(e) => onChange({ retryPolicyId: e.target.value || null })}>
            <option value="">default</option>{policies.data?.filter((p) => p.name !== 'default').map((p) => <option key={p.id} value={p.id}>{p.name}</option>)}
          </select>
        </Field>
      </>}
      {/* The same connections as on the canvas, for keyboards and small screens. */}
      <fieldset className="grid gap-1">
        <legend className="mb-1 font-medium">Runs after</legend>
        {others.length === 0 && <p className="text-muted text-sm">There are no other steps yet.</p>}
        {others.flatMap((o) => (o.data.type === 'CONDITION' ? [true, false] : [null]).map((branch) => ({ o, branch }))).map(({ o, branch }) => (
          <label key={`${o.id}${branch}`} className="flex items-center gap-2">
            <input type="checkbox" className="accent-accent size-4" checked={incoming.includes(flowEdge(o.id, node.id, branch).id)}
              onChange={(e) => (e.target.checked ? onConnect(o.id, branch) : onDisconnect(flowEdge(o.id, node.id, branch).id))} />
            {o.data.name}{branch === null ? '' : branch ? ' (yes)' : ' (no)'}
          </label>
        ))}
      </fieldset>
    </>
  )
}

function RunDialog({ workflow, onClose }: { workflow: Workflow; onClose: () => void }) {
  const navigate = useNavigate()
  const [input, setInput] = useState<unknown>({})
  // One key per opened dialog: pressing twice, or again after a lost response, starts one run.
  const [key] = useState(() => crypto.randomUUID())
  const start = useMutation({
    mutationFn: () => api.post<{ id: string }>(`/workflows/${workflow.id}/runs`, { input: input ?? {} }, { 'Idempotency-Key': key }),
    onSuccess: ({ id }) => navigate(`/runs/${id}`),
  })
  return (
    <Dialog title={`Run version ${workflow.activeVersion}`} onClose={onClose}>
      <form className="grid gap-4" onSubmit={(e) => { e.preventDefault(); start.mutate() }}>
        <JsonField label="Input" hint="Available to conditions as input.<field> and to every task." value={input} onChange={setInput} objectOnly />
        <ErrorNote error={start.error} />
        <div className="flex justify-end"><Button type="submit" variant="primary" busy={start.isPending}>Run</Button></div>
      </form>
    </Dialog>
  )
}
