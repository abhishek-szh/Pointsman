# 6. Dispatcher chooses the worker, Kafka partitions carry the choice

**Status:** accepted

**Context.** With plain consumer groups the broker decides who gets a job, ignoring free capacity and supported task types.

**Decision.** Workers publish the partitions they are assigned with each heartbeat. The dispatcher picks the live worker with the lowest load that supports the task type and has room, and publishes to one of *its* partitions. At most `prefetch-factor x capacity` jobs are in flight per worker; the rest wait in PostgreSQL where priorities still apply.

If partitions moved in the meantime, whoever receives the message runs the job when it can, and hands it back otherwise.

**Consequences.** Placement is accurate without one topic per worker. The number of partitions (12) limits the number of workers that can receive jobs of one priority; raise `KAFKA_PARTITIONS` before exceeding it.
