# API

Base path `/api/v1`, JSON throughout. The complete schema is served at `/api/openapi`, and as Swagger UI at `/api/docs`.

## Conventions

- **Authentication:** `Authorization: Bearer <access token>`, valid for 15 minutes. Login also sets an `HttpOnly` cookie that `/auth/refresh` exchanges for a new pair. Each refresh token works once; using one twice ends the session.
- **Tenancy:** the organization comes from the token. Resources of other organizations answer 404.
- **Errors:** [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) problem documents. `fields` names invalid input, `problems` lists workflow errors.
- **Idempotency:** `Idempotency-Key` on `POST /jobs` and `POST /workflows/{id}/runs`. A repeated key answers 200 with the original id instead of 201.
- **Correlation:** send `X-Correlation-Id` or take the generated one from the response. It appears in logs and on jobs.
- **Pages:** `page` (from 0) and `size` (up to 200); the response has `items` and `total`.
- **Limits:** 429 with `Retry-After` for too many requests, 429 without it for a full queue.

## Endpoints

| | Path | Role |
|---|---|---|
| POST | `/auth/register`, `/auth/login`, `/auth/refresh`, `/auth/logout` | none |
| GET | `/auth/me` | any |
| POST | `/auth/switch-organization` | any member |
| GET, POST | `/organizations` | viewer |
| PUT | `/organization` | admin |
| GET | `/organization/members` | viewer |
| POST | `/organization/members` | admin |
| PUT, DELETE | `/organization/members/{userId}` | admin |
| PUT | `/users/{userId}/enabled` | super admin |
| GET | `/workflows`, `/workflows/{id}`, `/workflows/{id}/versions` | viewer |
| POST | `/workflows/validate` | viewer |
| POST | `/workflows` | developer |
| PUT | `/workflows/{id}` | developer |
| POST | `/workflows/{id}/activate`, `pause`, `resume`, `deactivate` | developer |
| POST | `/workflows/{id}/cancel` (all active runs) | developer |
| POST | `/workflows/{id}/runs` | developer |
| GET | `/runs`, `/runs/{id}` | viewer |
| POST | `/runs/{id}/cancel` | developer |
| GET | `/jobs`, `/jobs/{id}`, `/jobs/{id}/logs` | viewer |
| POST | `/jobs` | developer |
| POST | `/jobs/{id}/cancel`, `/jobs/{id}/replay` | developer |
| GET | `/queues` | viewer |
| POST, PUT, DELETE | `/queues`, `/queues/{id}` | admin |
| GET | `/retry-policies` | viewer |
| POST, PUT, DELETE | `/retry-policies`, `/retry-policies/{id}` | developer |
| GET | `/schedules` | viewer |
| POST, PUT, DELETE | `/schedules`, `/schedules/{id}` | developer |
| GET | `/dashboard/overview?window=HOUR\|DAY\|WEEK`, `/workers`, `/task-types` | viewer |
| GET | `/audit-events` | admin |
| GET | `/events` (server-sent events) | viewer |

`PUT /workflows/{id}` needs the `revision` last read and answers 409 if somebody else saved in between.

## Submit a job

```bash
curl -X POST http://localhost:8080/api/v1/jobs -H "Authorization: Bearer $TOKEN" -H "Idempotency-Key: order-4711" -H "Content-Type: application/json" -d '{"name": "Notify warehouse", "taskType": "http.request", "priority": "HIGH", "payload": {"url": "https://example.com/hook", "method": "POST", "body": {"order": 4711}}}'
```

`runAt` delays the start, `timeoutMs` limits one attempt, `queueId` and `retryPolicyId` default to the ones named `default`.

## Workflow graph

```json
{
  "nodes": [
    {"key": "load", "name": "Load", "type": "TASK", "taskType": "echo", "config": {"amount": 1840}},
    {"key": "large", "name": "Large?", "type": "CONDITION", "config": {"source": "nodes.load.amount", "operator": "GT", "value": 1000}},
    {"key": "wait", "name": "Wait", "type": "DELAY", "config": {"delaySeconds": 60}},
    {"key": "book", "name": "Book", "type": "TASK", "taskType": "ledger.record", "config": {"account": "a", "amount": "1840"}}
  ],
  "edges": [
    {"source": "load", "target": "large"},
    {"source": "large", "target": "wait", "branch": true},
    {"source": "large", "target": "book", "branch": false},
    {"source": "wait", "target": "book"}
  ]
}
```

A node starts once all incoming connections are decided and at least one was taken. Conditions read `input.<field>` and `nodes.<key>.<field>`. Tasks receive the run's input and the results of their direct predecessors.

## Built-in task types

| Type | Configuration |
|---|---|
| `http.request` | `url`, `method`, `headers`, `body` |
| `ledger.record` | `account`, `amount` |
| `compute.primes` | `limit` |
| `sleep` | `durationMs` |
| `echo` | anything; returned as the result |
| `test.fail` | `failures`, `permanent` |

## Kafka messages

JSON with a `schemaVersion`. Consumers ignore unknown fields, so adding one is compatible; anything else needs a new version.

| Topic | Record | Key |
|---|---|---|
| `flowforge.jobs.high`, `.normal`, `.low`, `.retry` | [`JobMessage`](../../backend/common/src/main/java/io/flowforge/common/messaging/JobMessage.java) | job id |
| `flowforge.jobs.completed`, `.failed` | [`JobEvent`](../../backend/common/src/main/java/io/flowforge/common/messaging/JobEvent.java) | job id |
| `flowforge.worker.events` | [`WorkerEvent`](../../backend/common/src/main/java/io/flowforge/common/messaging/WorkerEvent.java) | worker id |
| `flowforge.messages.dlt` | messages no consumer could process, unchanged | original |

`.failed` carries every attempt that did not succeed, including those that will be retried; look at `status`. Dead-lettered *jobs* are rows with status `DEAD_LETTERED`, not messages.
