# 4. Database leases with fencing

**Status:** accepted

**Decision.** Each attempt is a `job_executions` row with a lease the worker renews on its heartbeat. The row id is the fencing token: results are accepted only while that row is `RUNNING`. A partial unique index allows one `RUNNING` row per job, so even a bug in the claim logic cannot create two owners.

A worker that cannot renew stops its own tasks once the lease has run out by its own monotonic clock. Database time is used for every stored timestamp, so clock skew between hosts does not matter.

**Consequences.** Between lease expiry and a stalled worker noticing, the old attempt's *side effects* can overlap with the new attempt. The database result is protected; external effects need the idempotency key (see [consistency guarantees](../architecture/consistency.md)).

Interrupted attempts count towards the retry limit. Otherwise a job that crashes its worker would crash workers forever.
