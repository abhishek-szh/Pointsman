export type Role = 'SUPER_ADMIN' | 'ORGANIZATION_ADMIN' | 'DEVELOPER' | 'VIEWER'
export type Priority = 'HIGH' | 'NORMAL' | 'LOW'
export type JobStatus =
  | 'PENDING' | 'QUEUED' | 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'RETRYING' | 'CANCELLED' | 'TIMED_OUT' | 'DEAD_LETTERED'
export type RunStatus = 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'CANCELLED'
export type Json = Record<string, unknown>

export interface User { id: string; email: string; displayName: string; role: Role; organizationId: string; organizationName: string }
export interface Page<T> { items: T[]; page: number; size: number; total: number }

export interface Overview {
  statusCounts: Partial<Record<JobStatus, number>>
  total: number
  waiting: number
  succeeded: number
  failed: number
  successRate: number | null
  avgExecutionSeconds: number | null
  avgQueueSeconds: number | null
  workers: { online: number; draining: number; capacity: number; active: number }
  throughput: { time: string; succeeded: number; failed: number }[]
}

export type NodeType = 'TASK' | 'CONDITION' | 'DELAY'
export interface GraphNode {
  key: string; name: string; type: NodeType; taskType: string | null; config: Json; priority: Priority; timeoutMs: number
  queueId: string | null; retryPolicyId: string | null; x: number; y: number
}
export interface GraphEdge { source: string; target: string; branch: boolean | null }
export interface Graph { nodes: GraphNode[]; edges: GraphEdge[] }
export interface Problem { code: string; nodeKey: string | null; message: string }
export type WorkflowStatus = 'DRAFT' | 'ACTIVE' | 'PAUSED' | 'INACTIVE'
export interface Workflow {
  id: string; name: string; description: string | null; status: WorkflowStatus; revision: number; version: number
  versionStatus: 'DRAFT' | 'PUBLISHED'; activeVersion: number | null; graph: Graph; problems: Problem[]; updatedAt: string
}
export interface WorkflowSummary {
  id: string; name: string; description: string | null; status: WorkflowStatus; latestVersion: number; activeVersion: number | null
  nodeCount: number; lastRunStatus: RunStatus | null; lastRunAt: string | null; updatedAt: string
}
export interface RunSummary {
  id: string; workflowId: string; workflowName: string; version: number; status: RunStatus; triggerType: 'MANUAL' | 'SCHEDULE'
  startedAt: string; finishedAt: string | null
}
export interface RunView {
  run: RunSummary; input: Json; correlationId: string; graph: Graph
  jobs: { id: string; nodeKey: string; status: JobStatus; attempt: number; errorMessage: string | null }[]
}

export interface Job {
  id: string; name: string; kind: NodeType; taskType: string | null; status: JobStatus; priority: Priority; queueName: string
  attempt: number; maxAttempts: number; runId: string | null; errorCode: string | null; errorMessage: string | null
  availableAt: string; createdAt: string; startedAt: string | null; finishedAt: string | null
}
export interface Execution {
  id: string; attempt: number; status: JobStatus; workerId: string; workerName: string; startedAt: string; finishedAt: string | null
  errorCode: string | null; errorMessage: string | null
}
export interface JobView {
  job: Job; payload: { config: Json; input: Json; upstream: Json }; result: unknown; correlationId: string; idempotencyKey: string | null
  timeoutMs: number; cancelRequested: boolean; executions: Execution[]
}
export interface LogLine { id: number; attempt: number; level: 'INFO' | 'WARN' | 'ERROR'; message: string; createdAt: string }

export interface Worker {
  id: string; name: string; status: 'ONLINE' | 'DRAINING' | 'OFFLINE'; taskTypes: string[]; maxConcurrency: number; activeCount: number
  completed: number; registeredAt: string; lastHeartbeatAt: string
}
export interface Queue {
  id: string; name: string; maxDepth: number; maxConcurrency: number | null; rateLimitPerMinute: number | null; paused: boolean
  waiting: number; queued: number; running: number; oldestWaitingSeconds: number | null
}
export interface RetryPolicy {
  id: string; name: string; maxAttempts: number; initialDelayMs: number; multiplier: number; maxDelayMs: number; deadLetter: boolean
}
export interface Schedule {
  id: string; name: string; workflowId: string | null; workflowName: string | null; taskType: string | null; payload: Json
  priority: Priority; cron: string | null; timezone: string; enabled: boolean; nextFireAt: string | null; lastFireAt: string | null
  lastError: string | null
}
export interface Member { userId: string; email: string; displayName: string; role: Role; enabled: boolean; joinedAt: string }
export interface Organization { id: string; name: string; slug: string; role: Role; createdAt: string }
export interface AuditEntry {
  id: string; userEmail: string | null; action: string; resourceType: string; resourceId: string; details: Json; createdAt: string
}
