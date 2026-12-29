# 5. Row locks instead of leader election for schedulers

**Status:** accepted

**Decision.** All scheduler instances are active. Each unit of work (due schedule, queue, expired lease, outbox batch) is claimed with `FOR UPDATE SKIP LOCKED`. In addition a schedule fires with the idempotency key `schedule:<id>:<planned time>`, which has a unique constraint.

**Consequences.** No election delay, no split brain, no lease tuning: a crashed instance's locks vanish with its connection. Dispatch for one queue is serialized, which is what makes its concurrency and rate limits exact.
