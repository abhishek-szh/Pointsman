# Security

## What is in place

| Topic | Implementation |
|---|---|
| Passwords | bcrypt; 12 to 72 characters; same response and timing for unknown accounts |
| Access tokens | JWT (HS256), 15 minutes, kept in browser memory only |
| Refresh tokens | 256 random bits, stored as SHA-256, single use; reuse revokes the whole session. `HttpOnly`, `SameSite=Strict`, limited to `/api/v1/auth` |
| Revocation | Checked on every request. Logout, role changes, removal and account locks take effect at once |
| Authorization | `@PreAuthorize` on service methods, with a role hierarchy |
| Tenant isolation | Organization id from the token in every query; composite foreign keys for jobs, runs and schedules; tests for 19 operations on foreign resources |
| Injection | Bound parameters only; conditions are fixed operators, not an expression language |
| Outgoing requests | `http.request` refuses private, local and metadata addresses and does not follow redirects; a network policy adds a second barrier on Kubernetes |
| Limits | Sign-in attempts, API requests per user, request size, payload and result size, queue depth |
| Browser | Content Security Policy without inline scripts, no framing |
| Containers | Non-root; on Kubernetes also no capabilities, restricted pod security, read-only file systems for the backend |
| Audit | Changes are recorded in the same transaction as the change |

Actuator endpoints need no login. The edge proxy does not route them; keep the services themselves off public networks.

## What you should know

- **Payloads, results and logs are stored as they are** and visible to every member of the organization. There is no secret store. Do not put credentials into task configurations.
- **All organizations share the workers.** Handlers are trusted code from this repository. Do not add one that runs tenant-supplied code.
- **While Redis is down, rate limits are off**, the sign-in limit included. An alert reports it.
- **DNS rebinding:** `http.request` checks the resolved address, but the HTTP client resolves the name again. The network policy closes that gap; with Compose, filter outgoing traffic yourself.
- **Registration is open** and reveals whether an email address has an account. There is no email verification, password reset or second factor.
- Traffic between the services and to Kafka is not encrypted.
- Changing `JWT_SECRET` signs everybody out; there is no overlap of two keys.
