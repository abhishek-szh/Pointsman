# 1. Three deployables instead of eleven services

**Status:** accepted

**Context.** The product has eleven logical components (gateway, auth, workflow management, definition engine, scheduler, queue management, worker registration, execution, retry/recovery, notifications, monitoring). One process each would mean eleven pipelines and distributed transactions between components that change the same rows.

**Decision.** Split by *scaling and failure characteristics*:

| Deployable | Logical components | Scales with |
|---|---|---|
| `control-plane` | auth, workflow management, queue management, notifications, monitoring API | API traffic |
| `scheduler-service` | schedules, dispatch, outbox relay, run orchestration, retry/recovery | number of due jobs; mainly run twice for availability |
| `worker-service` | registration, execution | job volume |

The API gateway is the nginx edge in the `web` image: one public origin, request size limits and routing. Authentication stays in the control plane, because only it can check sessions. `common` holds the domain model (state machine, DAG planner, job lifecycle, outbox, migrations).

**Consequences.** All three share one database schema and must be released together. In return, a job transition and its outbox message are one local transaction. Workers hold database credentials, so they belong to the trusted zone; running third-party code in a worker would need a separate protocol.
