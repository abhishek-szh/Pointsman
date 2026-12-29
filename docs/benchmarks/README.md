# Benchmarks

Measured on 29 December 2026 with [`testing/load/benchmark.py`](../../testing/load/benchmark.py) and k6. These are results from one small machine, not promises.

**Environment:** cloud VM with 4 vCPUs (Intel Xeon 2.60 GHz) and 15 GB of memory. PostgreSQL 17, Kafka (one broker), Redis, one API instance, two schedulers, all workers *and the load generator* shared these 4 CPUs in Docker. 16 slots per worker, tracing off, `fsync` on. Each scenario ran once, so expect noise.

## What the numbers say

- The platform lost and duplicated nothing: 10,000 of 10,000 submitted jobs succeeded, and killing a worker cost time but no work.
- Tasks that take a while scale with workers: 147 jobs per second with one worker, 250 with two, 332 with four. At four, the shared CPUs are the limit and only 61 % of the slots are busy.
- Tasks that take no time measure the platform's own overhead. That tops out near 300 jobs per second on this machine, no matter how many workers there are.
- Under overload, HIGH jobs still start within a second (p95 0.76 s) while LOW jobs wait half a minute. That is what priorities are for.

## 10000 jobs through the API, 2 workers

| Submission | Value |
|---|---|
| Accepted per second (50 clients) | 321 |
| Response time median / p95 / p99 | 142 / 285 / 369 ms |
| Refused or failed | 0 |
| Succeeded | 10000 |
| Finished per second while submitting | 211 |
| Execution time median / p95 (empty task) | 7.4 / 25.9 ms |

| Priority | Jobs | Queue latency median | p95 | max |
|---|---|---|---|---|
| HIGH | 3349 | 0.42 s | 0.76 s | 1.21 s |
| NORMAL | 3334 | 8.73 s | 13.89 s | 14.61 s |
| LOW | 3317 | 26.85 s | 36.70 s | 37.49 s |

| Statement | Calls | Mean | Share of database time |
|---|---|---|---|
| `INSERT INTO jobs (id, organization_id, run_id, node_key, kind, name, task_type, queue_id, ` | 10000 | 1.891 ms | 34.5 % |
| `UPDATE jobs SET status = 'SUCCEEDED', result = CAST($1 AS jsonb), finished_at = now(), err` | 10000 | 0.651 ms | 11.9 % |
| `INSERT INTO job_executions (id, job_id, organization_id, attempt, worker_id, status, lease` | 10000 | 0.648 ms | 11.8 % |
| `UPDATE jobs SET status = 'RUNNING', attempt = attempt + 1, assigned_worker_id = $1, starte` | 10000 | 0.553 ms | 10.1 % |
| `UPDATE jobs SET status = 'QUEUED', dispatch_id = $1, assigned_worker_id = $2, queued_at = ` | 10000 | 0.551 ms | 10.1 % |
| `UPDATE job_executions SET status = $1, finished_at = now(), error_code = $2, error_message` | 10000 | 0.239 ms | 4.4 % |

The API accepted jobs faster than they could be executed here, which is why a backlog formed.

## Increasing worker counts

The backlog is inserted first and released at once, so only dispatch and execution are measured.

| Workers | Task | Jobs | Jobs per second | Slot utilization | Execution median / p95 |
|---|---|---|---|---|---|
| 1 | empty | 5000 | 292 | 4 % | 2 / 5 ms |
| 1 | 100 ms wait | 1500 | 147 | 95 % | 103 / 108 ms |
| 2 | empty | 5000 | 305 | 4 % | 3 / 11 ms |
| 2 | 100 ms wait | 3000 | 250 | 84 % | 107 / 119 ms |
| 4 | empty | 5000 | 316 | 5 % | 8 / 24 ms |
| 4 | 100 ms wait | 6000 | 332 | 61 % | 114 / 137 ms |

## Worker crash

| One of three workers killed with SIGKILL | |
|---|---|
| Jobs | 3000 |
| Final states | SUCCEEDED 3000 |
| Attempts interrupted | 16 |
| First interrupted job running again | 31.1 s after the kill |
| Last interrupted job finished | 31.7 s after the kill |
| Ledger entries | 3000 |
| Repeated attempts that found their booking and did not repeat it | 16 |

The delay is the lease: 30 seconds by default, plus up to 2 seconds until recovery looks, plus the retry backoff. With a 4-second lease, the integration test finishes everything 8.3 seconds after the kill.

## What the first run uncovered

The first measurement was much worse. `pg_stat_statements` pointed at two causes, both fixed since:

| | Before | After |
|---|---|---|
| Mean time to insert a job | 8.6 to 32 ms | 1.1 to 1.9 ms |
| Checking the queue depth, mean | 5.9 ms on every submission | one count per tenth of the free room |

1. The dispatcher locked the queue row with `FOR UPDATE`. Inserting a job checks a foreign key to that row, which needs a lock that conflicts, so submission and dispatch took turns. `FOR NO KEY UPDATE` does not conflict.
2. Every submission counted the waiting jobs, which takes longer the more are waiting.

The first run accepted 140 jobs per second, the run right after the fixes 144, and the next one 321. The services had just been restarted before the first two, so much of the last step is JVM warm-up; do not read it as the effect of the fixes. The table above shows the warm run.

## Run it yourself

Set `API_RATE_LIMIT_PER_MINUTE=1000000` in `.env`, restart the control plane, then:

```bash
testing/load/benchmark.py submit
```

```bash
testing/load/benchmark.py scale
```

```bash
testing/load/benchmark.py crash
```

The scripts change the number of workers; `docker compose up -d` restores it. `crash` kills one worker container. Not measured: more than one machine, longer than a few minutes, networks with real latency.
