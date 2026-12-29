import type { Edge, Node } from '@xyflow/react'
import type { Graph, GraphNode, JobStatus } from './types'

export type NodeData = Omit<GraphNode, 'key' | 'x' | 'y'> & { status?: JobStatus | 'SKIPPED'; problem?: string }
export type FlowNode = Node<NodeData & Record<string, unknown>, 'step'>

const branchLabel = { true: 'yes', false: 'no' } as const

export function toFlow(graph: Graph): { nodes: FlowNode[]; edges: Edge[] } {
  return {
    nodes: graph.nodes.map(({ key, x, y, ...data }) => ({ id: key, type: 'step', position: { x, y }, data })),
    edges: graph.edges.map((e) => flowEdge(e.source, e.target, e.branch)),
  }
}

export const flowEdge = (source: string, target: string, branch: boolean | null): Edge => ({
  id: `${source}>${target}:${branch}`,
  source,
  target,
  sourceHandle: branch === null ? null : String(branch),
  label: branch === null ? undefined : branchLabel[`${branch}`],
})

export function toGraph(nodes: FlowNode[], edges: Edge[]): Graph {
  return {
    nodes: nodes.map((n) => ({
      key: n.id, name: n.data.name, type: n.data.type, taskType: n.data.taskType, config: n.data.config, priority: n.data.priority,
      timeoutMs: n.data.timeoutMs, queueId: n.data.queueId, retryPolicyId: n.data.retryPolicyId, x: n.position.x, y: n.position.y,
    })),
    edges: edges.map((e) => ({ source: e.source, target: e.target, branch: e.sourceHandle ? e.sourceHandle === 'true' : null })),
  }
}

export function nextKey(prefix: string, taken: string[]): string {
  for (let i = 1; ; i++) if (!taken.includes(`${prefix}-${i}`)) return `${prefix}-${i}`
}

/** Lays steps out in columns by the longest way from the start, so that connections run left to right. */
export function arrange(nodes: FlowNode[], edges: Edge[]): FlowNode[] {
  const column = new Map(nodes.map((n) => [n.id, 0]))
  // As many rounds as there are steps reach every step; a cycle, which cannot be saved anyway, does not loop forever.
  for (let round = 0; round < nodes.length; round++) {
    for (const e of edges) column.set(e.target, Math.max(column.get(e.target) ?? 0, Math.min((column.get(e.source) ?? 0) + 1, nodes.length)))
  }
  const columns = Map.groupBy(nodes, (n) => column.get(n.id) ?? 0)
  return nodes.map((n) => {
    const x = column.get(n.id) ?? 0
    const members = columns.get(x) ?? []
    // Every other column sits lower, so that a connection skipping a column does not hide behind its step.
    return { ...n, position: { x: x * 290, y: (members.indexOf(n) - (members.length - 1) / 2) * 130 + (x % 2) * 90 } }
  })
}
