# Known limitations

Missing before production use:

- **No high availability for the data stores** in the included setups. PostgreSQL is a single point of failure by design and needs failover.
- **No retention.** Finished jobs, logs, audit events and expired refresh tokens stay forever. The jobs table needs partitioning or clean-up before it reaches many millions of rows; counting them for the overview gets slow first.
- **No email verification, password reset or second factor.** See [security](security.md).
- **No long soak test**, and no independent security review.

Design limits:

- One queue is dispatched by one scheduler at a time. Very high rates need several queues.
- At most `KAFKA_PARTITIONS` workers (default 12) receive jobs of one priority.
- Detecting a crashed worker takes one lease, 30 seconds by default. Shorter leases recover faster but forgive shorter database hiccups.
- An interrupted attempt counts towards the retry limit.
- Missed cron times are caught up once, not once per occurrence. The finest interval is a minute.
- Queue depth limits are approximate: each API instance can exceed one by up to a tenth of the remaining room.
- Tasks get results of direct predecessors only, and configurations have no templates.
- Workflows have no loops, sub-workflows or signals.
- Workers use the database directly and must run in the same trust zone.
- The Kubernetes autoscaler looks at CPU, which says little about tasks that mostly wait.
