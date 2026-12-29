# Consistency guarantees

| Question | Answer |
|---|---|
| Can a job be lost after `201 Created`? | Not while PostgreSQL keeps its data. Everything else can be rebuilt from it. |
| Can a job be *started* twice? | Yes. Delivery and execution are **at-least-once**: a worker may die after doing the work and before recording it. |
| Can two workers *own* a job at once? | No. One `RUNNING` execution per job, enforced by a unique index. |
| Can a late result overwrite a newer one? | No. Results are fenced by execution id. |
| Can a side effect happen twice? | Yes, unless the handler uses the idempotency key. With it, effects are **effectively-once**. |
| Can a schedule fire twice for the same time? | No. The planned time is part of a unique key. |
| Can a workflow node start twice in one run? | No. `(run_id, node_key)` is unique. |

## At-least-once execution, effectively-once effects

Exactly-once execution is impossible as soon as a task touches the outside world: between "payment sent" and "result saved" there is always a moment to crash in. Kafka transactions do not change that; they cover Kafka, not the payment.

FlowForge hands every attempt of a job the same idempotency key (the job id):

- `ledger.record` inserts it as primary key together with the business row. A second attempt changes nothing.
- `http.request` sends it as `Idempotency-Key`. The effect is once-only **if the receiving service honours that header**.

## When things fail

| Failure | What happens |
|---|---|
| Worker crashes | Lease expires, recovery ends the attempt as `LEASE_EXPIRED` and schedules a retry. Costs one attempt. |
| Worker loses the database | It cannot renew, and stops its own tasks before anyone else may start them. |
| Kafka down | Jobs keep being accepted. The outbox grows and drains afterwards. Running jobs finish. |
| Message lost or consumer gave up | Job stays `QUEUED`; recovery dispatches it again after `queued-timeout`. |
| Completion event lost | Reconciliation advances runs that have been idle for a while. |
| Redis down | API rate limiting is suspended, session revocation is checked in PostgreSQL, the dashboard is computed on every request. |
| PostgreSQL down | API answers 503; dispatch stops. Workers retry storing results until their lease has run out. |
| Scheduler crashes | Its row locks are released with the connection; another instance continues. |
