# 2. PostgreSQL holds job state; Kafka and Redis only carry hints

**Status:** accepted

**Decision.** A Kafka message says "look at job X, hand-off Y". It never carries a payload and never proves that anything happened. Workers claim the job with a conditional update:

```sql
UPDATE jobs SET status = 'RUNNING' ... WHERE id = ? AND dispatch_id = ? AND status = 'QUEUED'
```

**Consequences.**
- Duplicate, reordered and stale messages fail the claim and are dropped.
- Losing a message costs time, not work: jobs that stay `QUEUED` too long are dispatched again.
- Redis can be wiped at any moment. It holds rate-limit counters, the revocation cache and the dashboard cache.
- PostgreSQL is the throughput ceiling and the single point of failure. Run it highly available.
