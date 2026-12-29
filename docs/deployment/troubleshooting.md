# Troubleshooting

Start with the job's page: attempts, error and log are there. With its correlation id you find all related log lines:

```bash
docker compose logs --no-log-prefix | grep '"correlationId":"<id>"'
```

| Symptom | Likely cause | What to do |
|---|---|---|
| Jobs stay *Waiting* | No online worker offers the task type; queue or workflow paused; queue limit reached | Compare Workers and Queues with the job |
| Jobs stay *Queued* | Kafka is down, or messages were lost | Check `flowforge_outbox_size`; they are dispatched again after `QUEUED_TIMEOUT` |
| `LEASE_EXPIRED` | Worker crashed, was killed for memory, or lost the database for longer than its lease | Check the worker's exit reason |
| `WORKER_SHUTDOWN` | The job outlived the shutdown grace during a deployment | Raise `WORKER_SHUTDOWN_GRACE` and the container's stop timeout |
| A worker is online but gets nothing | More workers than partitions | Raise `KAFKA_PARTITIONS` on a fresh topic, or run fewer, larger workers |
| Service exits with `Could not resolve placeholder 'JWT_SECRET'` | No `.env` | `./scripts/init-env.sh` |
| `password authentication failed` after recreating `.env` | The database volume still has the old password | Restore the old `.env`. If the data is disposable, `docker compose down -v` deletes it |
| Signed out right after signing in, over plain HTTP | `COOKIE_SECURE=true` without HTTPS | Use HTTPS, or `false` for local use |
| Dashboard says *Reconnecting* | A proxy buffers or cuts long responses | Allow long reads and disable buffering for `/api/v1/events`. Until then it refreshes every 15 seconds |
| Slow API while many jobs run | PostgreSQL is busy | Look at "Database connections in use" in Grafana and at `pg_stat_statements` |

Messages that could not be read end up here:

```bash
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 --topic flowforge.messages.dlt --from-beginning --property print.headers=true
```
