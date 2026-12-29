# Deployment

## Docker Compose

`scripts/init-env.sh` writes `.env` with random secrets. `docker compose up -d --build --wait` builds and starts everything. Only the web port is reachable from outside; databases and monitoring listen on 127.0.0.1.

Behind HTTPS set `COOKIE_SECURE=true`. To create a platform administrator, set `BOOTSTRAP_ADMIN_EMAIL` and `BOOTSTRAP_ADMIN_PASSWORD` (12 characters or more) before the first start, and remove the password afterwards.

| Address | Service (profile `observability`) |
|---|---|
| http://localhost:3000 | Grafana, user `admin`, password from `.env` |
| http://localhost:9090 | Prometheus and alerts |
| http://localhost:16686 | Jaeger; set `TRACING_ENABLED=true` first |

## Kubernetes

1. Push the four images to a registry your cluster can read, and set `newName` and `newTag` in `infrastructure/kubernetes/kustomization.yaml`.
2. Create the secret file. It is ignored by git.

   ```bash
   cp infrastructure/kubernetes/secret.example.yaml infrastructure/kubernetes/secret.yaml
   ```

   Replace every `CHANGE_ME`, for example with `openssl rand -hex 32`.
3. Set your host name and TLS secret in `web.yaml`.
4. Apply and wait.

   ```bash
   kubectl apply -k infrastructure/kubernetes
   ```

   ```bash
   kubectl -n flowforge rollout status deployment --timeout=5m
   ```

Autoscaling needs the metrics server; the network policies need a network plugin that enforces them. If your ingress controller terminates connections, all clients share its address. The login limit then counts per email address only; configure nginx's `real_ip` module with the controller's address range to restore the client address.

The included PostgreSQL, Redis and Kafka are single instances for evaluation. For real use, connect managed or operator-run ones through `config.yaml` and set `KAFKA_REPLICATION_FACTOR=3`.

## Settings

| Variable | Default | Service | Meaning |
|---|---|---|---|
| `WORKER_CONCURRENCY` | 16 | worker | jobs at once |
| `WORKER_TASK_TYPES` | all | worker | comma-separated types to offer |
| `WORKER_LEASE`, `WORKER_HEARTBEAT` | 30s, 5s | worker | lost workers are noticed after one lease; lease must be at least 3 heartbeats |
| `WORKER_SHUTDOWN_GRACE` | 25s | worker | time to finish jobs on shutdown; keep the container's stop timeout above it |
| `DISPATCH_PREFETCH_FACTOR` | 2.0 | scheduler | higher: more throughput; lower: stricter priorities |
| `WORKER_TIMEOUT` | 20s | scheduler | silence after which a worker is listed as offline |
| `QUEUED_TIMEOUT` | 60s | scheduler | a dispatched job nobody claimed is dispatched again |
| `KAFKA_PARTITIONS` | 12 | all | upper limit for the number of workers; set before the first start |
| `API_RATE_LIMIT_PER_MINUTE` | 600 | control plane | per user |
| `DB_POOL_SIZE` | 15 | all | connections per process; the sum must stay below PostgreSQL's `max_connections` |
| `TRACING_SAMPLE_RATE` | 0.1 | all | share of traces recorded |
| `LOG_FORMAT` | ecs | all | `ecs`, `logstash` or empty for plain text |

## Upgrades

Every service applies pending Flyway migrations at startup; a database lock lets one do it while the others wait. Migrations must be backward compatible for one release, because old and new pods run side by side during a rollout. Back up PostgreSQL first. Nothing else holds state worth saving.
