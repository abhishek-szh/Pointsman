# 3. Transactional outbox with a polling relay

**Status:** accepted

**Context.** Writing to PostgreSQL and Kafka separately loses or invents messages when a process dies in between.

**Decision.** State changes insert into `outbox_events` in the same transaction. The relay in every scheduler instance claims rows with `FOR UPDATE SKIP LOCKED`, sends them, waits for `acks=all` and deletes them in that transaction.

**Consequences.** A crash after the broker acknowledged but before the commit sends messages twice, so consumers must be idempotent. They are, because they act on database state. Global ordering is not preserved and nothing relies on it. Polling adds up to 50 ms of latency; change data capture would avoid that at the cost of another system to run.
