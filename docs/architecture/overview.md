# Architecture

## System

```mermaid
flowchart LR
  browser([Browser]) -->|HTTPS| web[web: nginx edge + dashboard]
  client([API client]) --> web
  web -->|/api| cp[control-plane]
  cp --> pg[(PostgreSQL)]
  cp --> redis[(Redis)]
  sched[scheduler-service x N] --> pg
  worker[worker-service x N] --> pg
  sched -->|outbox relay| kafka{{Kafka}}
  kafka -->|jobs.high/normal/low/retry| worker
  kafka -->|jobs.completed/failed| sched
  kafka -->|completed/failed/worker.events| cp
  cp -->|server-sent events| web
```

Which logical component lives where, and why, is explained in [ADR 1](../adr/0001-three-deployables.md).

| Logical component | Code |
|---|---|
| API gateway | `infrastructure/docker/nginx.conf.template` |
| Authentication and authorization | `control-plane` `auth`, `security` |
| Workflow management | `control-plane` `workflow` |
| Definition engine | `common` `workflow` (`GraphValidator`, `ExecutionPlanner`, `RunEngine`) |
| Scheduler | `scheduler-service` `ScheduleTrigger` |
| Queue management | `control-plane` `queue`, `scheduler-service` `Dispatcher` |
| Worker registration | `worker-service` `WorkerRegistry` |
| Execution engine | `worker-service` `JobRunner`, `common` `ExecutionStore` |
| Retry and recovery | `common` `RetrySettings`, `scheduler-service` `Recovery` |
| Notifications | `control-plane` `events` |
| Monitoring | `control-plane` `dashboard`, `infrastructure/monitoring` |

## Life of a job

```mermaid
sequenceDiagram
  participant C as Client
  participant CP as control-plane
  participant DB as PostgreSQL
  participant S as scheduler
  participant K as Kafka
  participant W as worker
  C->>CP: POST /api/v1/jobs
  CP->>DB: insert job PENDING
  S->>DB: lock queue, pick due jobs, choose worker
  S->>DB: job QUEUED + outbox row (one transaction)
  S->>K: relay outbox to the worker's partition
  K->>W: JobMessage(jobId, dispatchId)
  W->>DB: claim: RUNNING + execution with lease
  W->>K: commit offset
  loop heartbeat
    W->>DB: renew lease, learn about cancellation
  end
  W->>DB: result + job status + outbox row (one transaction)
  S->>K: relay outbox
  K->>S: JobEvent, advance the workflow run
  K->>CP: JobEvent, push to dashboards
```

## Job states

```mermaid
stateDiagram-v2
  [*] --> PENDING
  PENDING --> QUEUED: dispatched
  QUEUED --> RUNNING: claimed
  QUEUED --> PENDING: handed back or lost
  RUNNING --> SUCCEEDED
  RUNNING --> RETRYING: attempts left
  RETRYING --> QUEUED: backoff elapsed
  RUNNING --> DEAD_LETTERED: attempts exhausted
  RUNNING --> FAILED: policy without dead letter
  RUNNING --> TIMED_OUT: policy without dead letter
  RUNNING --> CANCELLED
  PENDING --> CANCELLED
  QUEUED --> CANCELLED
  RETRYING --> CANCELLED
  DEAD_LETTERED --> PENDING: replay
  FAILED --> PENDING: replay
  TIMED_OUT --> PENDING: replay
```

Delay and condition nodes go from `PENDING` straight to `SUCCEEDED` (or `FAILED`), because the platform evaluates them itself.

## Data model

A **job** is one logical unit of work and keeps its id across retries. A **job execution** is one attempt by one worker. A **workflow run** (not in the original entity list, but needed) groups the jobs of one execution of a workflow version.

```mermaid
erDiagram
  organizations ||--o{ organization_members : has
  users ||--o{ organization_members : joins
  users ||--o{ refresh_tokens : holds
  organizations ||--o{ workflows : owns
  organizations ||--o{ queues : owns
  organizations ||--o{ retry_policies : owns
  organizations ||--o{ schedules : owns
  organizations ||--o{ audit_events : records
  workflows ||--o{ workflow_versions : has
  workflow_versions ||--o{ workflow_nodes : contains
  workflow_versions ||--o{ workflow_edges : contains
  workflow_versions ||--o{ workflow_runs : "is run as"
  workflow_runs ||--o{ jobs : creates
  queues ||--o{ jobs : holds
  jobs ||--o{ job_executions : "is attempted by"
  jobs ||--o{ execution_logs : writes
  workers ||--o{ job_executions : performs
  workflows ||--o{ schedules : "is triggered by"
```

`outbox_events` and `ledger_entries` stand alone. The schema is in `backend/common/src/main/resources/db/migration`.
