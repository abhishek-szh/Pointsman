# Changelog

## 1.0.0 (2026-12-29)

First release.

- Workflows with tasks, conditions, delays, parallel branches and immutable versions; visual editor
- Immediate, delayed and cron-based jobs with priorities, timeouts, retries, dead letters and replay
- Workers with capability registration, leases, cancellation and graceful shutdown
- Recovery from worker, scheduler, Kafka, Redis and database failures
- Queue limits for concurrency, rate and depth
- Organizations, four roles, rotating refresh tokens, audit log
- Live dashboard, Prometheus metrics, alerts, Grafana dashboard, OpenTelemetry traces
- Docker Compose stack, Kubernetes manifests, CI and release workflows

Not recommended for production yet: see [known limitations](docs/limitations.md). What was and was not verified is in the [test report](docs/test-report.md).
