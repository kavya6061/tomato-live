# Architecture

One Spring Boot deployable.

```mermaid
flowchart LR
  C[Clients] --> API[REST + SSE API]
  API --> PG[(PostgreSQL)]
  API --> R[(Redis GEO)]
  API -->|job row on READY| PG
  W[Dispatch worker] --> PG
  W --> R
  P[Payment provider] -->|signed webhook| API
  API -->|tool choice only| LLM[Gemini]
```

## Data model
users (role, capacity, load, location), orders (status, rider, paid, idempotency key),
offers (order, rider, status, expiry), jobs (order, run_at), payment_events (event id).

## Decisions and trade-offs
- Double assignment: partial unique index (one live offer per order), atomic `load < capacity` update, job rows locked with `FOR UPDATE SKIP LOCKED`.
- Late accept: the accept update requires `status='PENDING' AND expires_at > now()`, otherwise 409.
- Queue: a Postgres table, so the job commits with the status change. Simple, but it polls.
- Locations: pings write only to Redis. Riders silent for 60 s are removed.
- SSE subscribers live in memory, so several instances would need Redis pub/sub.
- ETA is straight-line distance at 20 km/h.
- AI: the model picks a tool; answers are templated from database facts. Without a model response, keywords pick the tool.
- Order prices come from the client; a server-side menu would be needed in production.
