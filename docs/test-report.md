# Test report for 1.0.0

29 December 2026, Java 21, Docker 29. Infrastructure is never mocked: PostgreSQL, Kafka and Redis run in containers.

| Suite | Tests | Result |
|---|---|---|
| Backend unit tests | 69 | passed |
| Job lifecycle and run engine on PostgreSQL | 15 | passed |
| REST API on PostgreSQL and Redis | 28 | passed |
| Whole platform as separate processes | 27 | passed, see below |
| Frontend unit tests | 5 | passed |
| Browser test of the running stack | 1 script, all pages, desktop and phone | passed |

In the last complete run 26 of the 27 platform tests passed. The failure was a race inside one test: it expired a lease by hand, and the worker's heartbeat renewed it before recovery looked. The test was corrected, and its class then passed completely with that test repeated five times. The product code did not change in between.

## Failure scenarios

`FailureIT` starts the shipped jars and breaks one thing at a time.

| Scenario | How | Verified |
|---|---|---|
| Worker crash | `SIGKILL` while tasks run whose effect has already happened | Interrupted jobs run again elsewhere; every ledger entry exists once; recovery is audited; worker shown as offline |
| Job that keeps losing its worker | Lease expired repeatedly | Ends dead-lettered at the retry limit |
| Orderly shutdown | `SIGTERM` | Running jobs finish in their first attempt |
| Scheduler crash | `SIGKILL` during dispatch | The others carry on, no job runs twice |
| Kafka unreachable | Broker frozen for 8 seconds | Jobs are accepted meanwhile and run afterwards |
| Redis unreachable | Frozen | API and jobs keep working |
| PostgreSQL unreachable | Frozen for 8 seconds, twice the lease | All jobs succeed, with one accepted result each |
| Duplicate and malformed messages | Sent to every partition | One execution; malformed ones are set aside; partitions keep moving |

Freezing a container leaves its connections open without an answer, so these tests also cover network timeouts.

## Deployment checks

| Check | Result |
|---|---|
| `docker compose up --wait` from empty volumes | All services healthy |
| Images run as non-root; worker with read-only file system and no capabilities | Healthy |
| kubeconform, strict | 23 of 23 resources valid |
| Applied to a Kubernetes 1.32 API server | All 23 accepted; all 7 pod templates pass the *restricted* pod security level |
| Prometheus | 5 targets up, 6 alert rules loaded |
| One trace across API, scheduler and worker | Seen in Jaeger |
| Search of all logs for passwords, tokens and secrets | Nothing found |
| `npm audit` of runtime dependencies | No known vulnerabilities |

## Not verified

- **Pods on a real Kubernetes cluster.** The test environment cannot run nested containers. Probes, volumes, autoscaling and network policies have never been exercised.
- **The GitHub Actions workflows.** Their commands were run by hand; the workflows themselves run for the first time after the repository is pushed.
- Grafana panels were loaded, not reviewed one by one.
- Backend dependencies and images were not scanned for vulnerabilities.
- Behaviour over days, on several machines, or with replicated Kafka and PostgreSQL.
