#!/usr/bin/env python3
"""Measures a running Docker Compose stack and prints Markdown.

  testing/load/benchmark.py submit | scale | crash

Needs API_RATE_LIMIT_PER_MINUTE set high in .env. All times come from PostgreSQL's clock. The scale and crash
scenarios insert their backlog with SQL, so that only execution is measured.
"""
import json, subprocess, sys, time, urllib.request, uuid

BASE = "http://localhost:8080"
SLOTS = 16  # WORKER_CONCURRENCY


def sh(*args):
    return subprocess.run(args, check=True, capture_output=True, text=True).stdout.strip()


def sql(statement):
    out = sh("docker", "compose", "exec", "-T", "postgres", "psql", "-U", "pointsman", "-qAt", "-F", "|", "-v", "ON_ERROR_STOP=1", "-c", statement)
    return [line.split("|") for line in out.splitlines()]


def api(method, path, body=None, token=None):
    request = urllib.request.Request(BASE + "/api/v1" + path, method=method, data=json.dumps(body).encode() if body else None,
                                     headers={"Content-Type": "application/json", **({"Authorization": f"Bearer {token}"} if token else {})})
    return json.load(urllib.request.urlopen(request))


def tenant():
    r = api("POST", "/auth/register", {"email": f"bench-{uuid.uuid4()}@example.com", "password": "benchmark-password", "displayName": "Benchmark", "organizationName": "Benchmark"})
    return r["accessToken"], r["user"]["organizationId"]


def queue(token, paused=False):
    return api("POST", "/queues", {"name": str(uuid.uuid4()), "maxDepth": 1000000, "paused": paused}, token)["id"]


def workers(count):
    sh("docker", "compose", "up", "-d", "--no-recreate", "--wait", "--scale", f"worker={count}", "worker")
    ready = "SELECT count(*) FROM workers WHERE status = 'ONLINE' AND (SELECT count(*) FROM jsonb_object_keys(partitions)) = 4"
    while int(sql(ready)[0][0]) != count:
        time.sleep(1)
    time.sleep(6)  # one more heartbeat, so that the published partitions are the final ones


def backlog(org, queue_id, count, task, config, timeout_ms=60000):
    sql(f"""INSERT INTO jobs (id, organization_id, name, task_type, queue_id, payload, status, priority, max_attempts, retry_limit,
                              initial_delay_ms, multiplier, max_delay_ms, dead_letter, timeout_ms, correlation_id)
            SELECT gen_random_uuid(), '{org}', 'bench', '{task}', '{queue_id}', '{{"config": {json.dumps(config)}}}', 'PENDING',
                   (ARRAY['HIGH','NORMAL','LOW'])[1 + n % 3], 4, 4, 1000, 2, 60000, true, {timeout_ms}, 'bench'
            FROM generate_series(1, {count}) n; ANALYZE jobs;""")


def release(queue_id):
    sql(f"UPDATE jobs SET available_at = now() WHERE queue_id = '{queue_id}'")
    sql(f"UPDATE queues SET paused = false WHERE id = '{queue_id}'")


def drained(queue_id, limit=180):
    end = time.time() + limit
    while time.time() < end:
        if sql(f"SELECT count(*) FROM jobs WHERE queue_id = '{queue_id}' AND status IN ('PENDING','QUEUED','RUNNING','RETRYING')")[0][0] == "0":
            return
        time.sleep(0.5)
    raise SystemExit("The backlog was not finished in time")


def figures(queue_id):
    """jobs, jobs per second, busy share of one worker's slots, execution p50/p95 in ms"""
    return [float(v) for v in sql(f"""
        SELECT count(*), count(*) / extract(epoch FROM max(finished_at) - min(started_at)),
               sum(extract(epoch FROM finished_at - started_at)) / extract(epoch FROM max(finished_at) - min(started_at)) / {SLOTS},
               1000 * percentile_cont(0.5) WITHIN GROUP (ORDER BY extract(epoch FROM finished_at - started_at)),
               1000 * percentile_cont(0.95) WITHIN GROUP (ORDER BY extract(epoch FROM finished_at - started_at))
        FROM jobs WHERE queue_id = '{queue_id}' AND status = 'SUCCEEDED'""")[0]]


def submit():
    count = 10000
    token, _ = tenant()
    queue_id = queue(token)
    sql("CREATE EXTENSION IF NOT EXISTS pg_stat_statements")
    sql("SELECT pg_stat_statements_reset()")
    online = sql("SELECT count(*) FROM workers WHERE status = 'ONLINE'")[0][0]
    out = subprocess.run(["docker", "run", "--rm", "--network", "host", "-v", f"{sys.path[0]}:/load:ro", "-e", f"JOBS={count}", "-e", f"TOKEN={token}",
                          "-e", f"QUEUE={queue_id}", "-e", f"BASE={BASE}", "grafana/k6:1.0.0", "run", "--quiet", "/load/submit.js"], capture_output=True, text=True)
    k6 = json.loads(out.stdout[out.stdout.index("{"):])
    drained(queue_id)
    n, rate, *_ , p50, p95 = figures(queue_id)
    print(f"### {count} jobs through the API, {online} workers\n")
    print("| Submission | Value |\n|---|---|")
    print(f"| Accepted per second (50 clients) | {k6['rate']:.0f} |\n| Response time median / p95 / p99 | {k6['med']:.0f} / {k6['p(95)']:.0f} / {k6['p(99)']:.0f} ms |\n| Refused or failed | {k6['failed']} |")
    print(f"| Succeeded | {n:.0f} |\n| Finished per second while submitting | {rate:.0f} |\n| Execution time median / p95 (empty task) | {p50:.1f} / {p95:.1f} ms |\n")
    print("| Priority | Jobs | Queue latency median | p95 | max |\n|---|---|---|---|---|")
    for row in sql(f"""SELECT priority, count(*), round(percentile_cont(0.5) WITHIN GROUP (ORDER BY w)::numeric, 2),
                              round(percentile_cont(0.95) WITHIN GROUP (ORDER BY w)::numeric, 2), round(max(w)::numeric, 2)
                       FROM (SELECT priority, extract(epoch FROM started_at - available_at) AS w FROM jobs WHERE queue_id = '{queue_id}') t
                       GROUP BY priority ORDER BY 3"""):
        print("| {} | {} | {} s | {} s | {} s |".format(*row))
    print("\n| Statement | Calls | Mean | Share of database time |\n|---|---|---|---|")
    for row in sql("""SELECT left(regexp_replace(query, '\\s+', ' ', 'g'), 90), calls, round(mean_exec_time::numeric, 3),
                             round((100 * total_exec_time / sum(total_exec_time) OVER ())::numeric, 1)
                      FROM pg_stat_statements ORDER BY total_exec_time DESC LIMIT 6"""):
        print("| `{}` | {} | {} ms | {} % |".format(*row))


def scale():
    token, org = tenant()
    print("| Workers | Task | Jobs | Jobs per second | Slot utilization | Execution median / p95 |\n|---|---|---|---|---|---|")
    for count in (1, 2, 4):
        workers(count)
        for task, config, jobs in (("echo", {}, 5000), ("sleep", {"durationMs": 100}, 1500 * count)):
            queue_id = queue(token, paused=True)
            backlog(org, queue_id, jobs, task, config)
            release(queue_id)
            drained(queue_id)
            n, rate, busy, p50, p95 = figures(queue_id)
            print(f"| {count} | {'empty' if task == 'echo' else '100 ms wait'} | {n:.0f} | {rate:.0f} | {100 * busy / count:.0f} % | {p50:.0f} / {p95:.0f} ms |", flush=True)


def crash():
    token, org = tenant()
    workers(3)
    queue_id = queue(token, paused=True)
    backlog(org, queue_id, 3000, "ledger.record", {"account": "bench", "amount": "1", "holdMs": 300})
    release(queue_id)
    time.sleep(6)
    victim = sh("docker", "compose", "ps", "-q", "worker").splitlines()[0]
    killed_at = sql("SELECT now()")[0][0]
    sh("docker", "kill", "--signal", "KILL", victim)
    drained(queue_id)
    lost, first, last = sql(f"""
        SELECT count(*), round(min(extract(epoch FROM r.started_at - '{killed_at}'))::numeric, 1), round(max(extract(epoch FROM r.finished_at - '{killed_at}'))::numeric, 1)
        FROM job_executions e JOIN jobs j ON j.id = e.job_id JOIN job_executions r ON r.job_id = e.job_id AND r.attempt = e.attempt + 1
        WHERE j.queue_id = '{queue_id}' AND e.error_code = 'LEASE_EXPIRED'""")[0]
    status = ", ".join(f"{s} {c}" for s, c in sql(f"SELECT status, count(*) FROM jobs WHERE queue_id = '{queue_id}' GROUP BY status"))
    entries, booked = sql(f"""SELECT count(l.*), count(*) FILTER (WHERE j.attempt > 1 AND j.result->>'booked' = 'false')
                              FROM jobs j LEFT JOIN ledger_entries l ON l.idempotency_key = j.id::text WHERE j.queue_id = '{queue_id}'""")[0]
    print("| One of three workers killed with SIGKILL | |\n|---|---|")
    print(f"| Jobs | 3000 |\n| Final states | {status} |\n| Attempts interrupted | {lost} |\n| First interrupted job running again | {first} s after the kill |")
    print(f"| Last interrupted job finished | {last} s after the kill |\n| Ledger entries | {entries} |\n| Repeated attempts that found their booking and did not repeat it | {booked} |")


{"submit": submit, "scale": scale, "crash": crash}[sys.argv[1]]()
