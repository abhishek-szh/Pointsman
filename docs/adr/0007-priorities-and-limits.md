# 7. Priorities with aging, limits per queue

**Status:** accepted

**Decision.** Waiting jobs are ordered by `available_at` minus a head start: 60 minutes for HIGH, 30 for NORMAL, 0 for LOW. HIGH jobs overtake everything submitted within the last half hour, yet a LOW job is never delayed forever. Queues take turns, so one tenant's backlog cannot monopolize dispatch.

Concurrency and rate limits (token bucket) are kept in the queue row and applied while the dispatcher holds its lock. Redis would be faster but could overshoot during failover. API rate limiting does use Redis, where an occasional miscount is harmless.
