import '@xyflow/react/dist/base.css'
import { Handle, Position, type NodeProps, type NodeTypes } from '@xyflow/react'
import type { FlowNode } from '../graph'
import { Status } from './ui'

const describe = (data: FlowNode['data']) => {
  if (data.type === 'DELAY') return `Wait ${data.config.delaySeconds ?? '?'} s`
  if (data.type === 'CONDITION') return data.config.source ? `${data.config.source} ${data.config.operator ?? ''} ${data.config.operator === 'EXISTS' ? '' : JSON.stringify(data.config.value ?? '')}` : 'Not configured'
  return data.taskType || 'Choose a task type'
}

function Step({ data, selected }: NodeProps<FlowNode>) {
  const shape = data.type === 'CONDITION' ? 'rounded-none border-dashed' : data.type === 'DELAY' ? 'rounded-full' : 'rounded-md'
  return (
    <div className={`w-52 border-2 bg-white px-4 py-2.5 text-left ${shape} ${data.problem ? 'border-danger' : 'border-ink'} ${selected ? 'outline-accent outline-3 outline-offset-2' : ''} ${data.status === 'SKIPPED' ? 'opacity-50' : ''}`}>
      <Handle type="target" position={Position.Left} className="!bg-ink !size-3.5 !rounded-full" />
      <div className="truncate font-medium">{data.name}</div>
      <div className="text-muted truncate text-sm">{describe(data)}</div>
      {data.status && <div className="mt-1 text-sm"><Status value={data.status} /></div>}
      {data.type === 'CONDITION' ? (
        <>
          <Handle id="true" type="source" position={Position.Right} className="!bg-ink !size-3.5 !rounded-full" style={{ top: '30%' }} />
          <Handle id="false" type="source" position={Position.Right} className="!bg-panel !border-ink !size-3.5 !rounded-full !border-2" style={{ top: '75%' }} />
        </>
      ) : <Handle type="source" position={Position.Right} className="!bg-ink !size-3.5 !rounded-full" />}
    </div>
  )
}

export const nodeTypes: NodeTypes = { step: Step }
export const edgeStyle = { style: { stroke: 'var(--color-track)', strokeWidth: 3 }, labelStyle: { fontSize: 13, fill: 'var(--color-ink)' }, labelBgStyle: { fill: 'var(--color-panel)' } }
