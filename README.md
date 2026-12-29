# Pointsman

Pointsman runs workflows and jobs on a fleet of workers. Jobs survive worker crashes, broker outages and duplicate messages, because every state change happens in PostgreSQL and everything else can be rebuilt from there.

![Overview: jobs by state on a track diagram, success rate, latency and throughput](docs/screenshots/overview.png)

| Workflow editor | Failed job |
|---|---|
| ![Visual workflow editor](docs/screenshots/workflow-editor.png) | ![Attempts, log and error of a dead-lettered job](docs/screenshots/job-detail.png) |

More screens are in [docs/screenshots](docs/screenshots). All of them were taken from a running system by the [browser test](testing/e2e/dashboard.cjs).

## Start it

You need Docker with Compose, about 4 GB of free memory and port 8080.

```bash
./scripts/init-env.sh
```

```bash
docker compose up -d --build --wait
```

Open http://localhost:8080, create an account, and build a workflow or submit a job. The API documentation is at http://localhost:8080/api/docs.

Add Prometheus, Grafana and Jaeger with `docker compose --profile observability up -d`. More workers: `docker compose up -d --scale worker=4`.

## What it does

- **Workflows** as graphs of tasks, conditions and delays, with parallel branches, validation and immutable published versions.
- **Jobs** started now, later or by cron with time zones, with priorities, timeouts and idempotency keys.
- **Workers** that register themselves, announce what they can run, and hold leases on their jobs.
- **Recovery**: exponential backoff, retry limits, dead letters with replay, lease expiry, cancellation, graceful shutdown.
- **Limits** per queue: concurrency, rate and depth.
- **Organizations** with roles, isolated data and an audit log.
- **Live dashboard**, Prometheus metrics, JSON logs, and traces that follow a job across services.

## How it works

```mermaid
flowchart LR
  web[web: nginx + dashboard] --> cp[control-plane]
  cp --> pg[(PostgreSQL)]
  cp --> redis[(Redis)]
  sched[scheduler x N] --> pg
  worker[worker x N] --> pg
  sched -->|outbox| kafka{{Kafka}} --> worker
  kafka --> sched
  kafka --> cp
```

The dispatcher locks a queue, takes the most urgent due jobs, chooses the least loaded suitable worker and stores a message in an outbox, all in one transaction. The message only says "job X is ready". The worker claims the job in the database, so a duplicate or outdated message finds nothing to claim.

Execution is **at-least-once**: a worker can die after doing the work and before recording it. Side effects are **effectively-once** only where a handler uses the idempotency key. [Consistency guarantees](docs/architecture/consistency.md) spells this out.

## Layout

```
backend/
  common/             domain model, DAG planner, job lifecycle, outbox, migrations
  control-plane/      REST API, authentication, live updates
  scheduler-service/  schedules, dispatcher, outbox relay, run orchestration, recovery
  worker-service/     job execution and task handlers
  integration-tests/  starts the real jars and breaks things
frontend/             React dashboard
infrastructure/       Dockerfiles, nginx, Kubernetes, monitoring
testing/              browser test, load tests
docs/                 architecture, decisions, API, deployment, benchmarks
```

## Develop

Java 21, Maven 3.9, Node 22 and Docker.

```bash
mvn -f backend verify
```

```bash
npm --prefix frontend ci && npm --prefix frontend test && npm --prefix frontend run build
```

`mvn test` runs only the unit tests and needs no Docker. For the dashboard with hot reload, start the stack and run `npm run dev` in `frontend`.

To add a task type, implement [`TaskHandler`](backend/worker-service/src/main/java/io/pointsman/worker/TaskHandler.java) as a Spring bean in the worker. Workers announce it on their next start.

## Documentation

- [Architecture](docs/architecture/overview.md), [consistency guarantees](docs/architecture/consistency.md), [decisions](docs/adr)
- [API](docs/api/README.md)
- [Deployment](docs/deployment/README.md), [troubleshooting](docs/deployment/troubleshooting.md), [security](docs/security.md)
- [Benchmarks](docs/benchmarks/README.md), [test report](docs/test-report.md)
- [Known limitations](docs/limitations.md), [release notes](CHANGELOG.md)

Pointsman is a portfolio project. It has not run in production; [limitations](docs/limitations.md) lists what is missing for that.
