# Tomato Live

## Run (Windows cmd)
    docker compose up -d
    docker run --rm -it --network tomato-live_default -p 8080:8080 -v "%cd%:/app" -v maven-cache:/root/.m2 -w /app -e DB_URL=jdbc:postgresql://db:5432/tomato -e REDIS_URL=redis://redis:6379 -e EVAL_ENABLED=true -e JWT_SECRET=<32+ chars> -e WEBHOOK_SECRET=<secret> maven:3.9-eclipse-temurin-21 mvn spring-boot:run
API docs: http://localhost:8080/docs

## Realtime
`GET /api/orders/{id}/track` with a Bearer token (SSE). Event `update`: orderId, status, riderId, rider {lat,lng}, etaSeconds.
ETA assumes 20 km/h in a straight line.

## Tests
`test-dispatch.ps1`, `test-payment.ps1`, `test-tracking.ps1`

## Feature status
M1 to M4 and M6: basic flow tested. Offer timeout and load test pending.
M5: written. M7: pending.

## AI usage log
- 22 Dec: Claude generated project setup, schema, auth and order state machine.
- 23 Dec: Claude generated eval hooks, rider locations, dispatch worker, payment webhook, SSE tracking and test scripts.
