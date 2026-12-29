import { describe, expect, it } from 'vitest'
import { formatDuration, formatRelative, humanize } from './format'
import { arrange, flowEdge, nextKey, toFlow, toGraph, type FlowNode } from './graph'
import { parseEvents } from './sse'
import type { Graph } from './types'

describe('parseEvents', () => {
  it('keeps incomplete events until the rest arrives', () => {
    const first = parseEvents(':connected\n\nevent:update\ndata:{"jobs"')
    expect(first).toEqual({ events: [], rest: 'event:update\ndata:{"jobs"' })
    expect(parseEvents(first.rest + ':1}\n\n')).toEqual({ events: [{ name: 'update', data: '{"jobs":1}' }], rest: '' })
  })
})

describe('format', () => {
  it('chooses sensible units', () => {
    expect(formatDuration(0.0421)).toBe('42 ms')
    expect(formatDuration(3.14)).toBe('3.1 s')
    expect(formatDuration(59.96)).toBe('60 s')
    expect(formatDuration(3725)).toBe('1 h 2 min')
    expect(formatDuration(null)).toBe('None yet')
    expect(formatRelative('2026-01-01T00:00:00Z', Date.parse('2026-01-01T02:30:00Z'))).toContain('2')
    expect(humanize('DEAD_LETTERED')).toBe('Dead lettered')
  })
})

describe('graph', () => {
  const graph: Graph = {
    nodes: [
      { key: 'a', name: 'A', type: 'CONDITION', taskType: null, config: { source: 'input.x' }, priority: 'HIGH', timeoutMs: 1000, queueId: 'q', retryPolicyId: null, x: 1, y: 2 },
      { key: 'b', name: 'B', type: 'TASK', taskType: 'echo', config: {}, priority: 'NORMAL', timeoutMs: 60000, queueId: null, retryPolicyId: 'r', x: 3, y: 4 },
    ],
    edges: [{ source: 'a', target: 'b', branch: false }, { source: 'a', target: 'b', branch: true }],
  }

  it('survives the round trip through the editor', () => {
    const { nodes, edges } = toFlow(graph)
    expect(toGraph(nodes, edges)).toEqual(graph)
    expect(new Set(edges.map((e) => e.id)).size).toBe(2)
  })

  it('arranges steps in columns, joins behind their longest branch', () => {
    const nodes = ['a', 'b', 'c', 'd'].map((id) => ({ id, position: { x: 0, y: 0 } }) as FlowNode)
    const edges = [flowEdge('a', 'b', null), flowEdge('b', 'c', null), flowEdge('c', 'd', null), flowEdge('a', 'd', null)]
    expect(arrange(nodes, edges).map((n) => n.position.x / 290)).toEqual([0, 1, 2, 3])
    const parallel = arrange(nodes.slice(0, 3), [flowEdge('a', 'b', null), flowEdge('a', 'c', null)])
    expect(parallel[1]!.position.x).toBe(parallel[2]!.position.x)
    expect(parallel[1]!.position.y).not.toBe(parallel[2]!.position.y)
    expect(() => arrange(nodes, [flowEdge('a', 'b', null), flowEdge('b', 'a', null)])).not.toThrow()
  })

  it('finds a free key', () => {
    expect(nextKey('task', ['task-1', 'task-3'])).toBe('task-2')
  })
})
