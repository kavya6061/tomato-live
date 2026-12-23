# Tomato Live

Live: https://tomato-live-0lck.onrender.com/docs

## Test logins (created by `test-support.ps1`; password `password123`)
cust@test.com, resto@test.com, rider@test.com

## Run locally (Windows cmd)
    docker compose up -d
    docker run --rm -it --network tomato-live_default -p 8080:8080 -v "%cd%:/app" -v maven-cache:/root/.m2 -w /app -e DB_URL=jdbc:postgresql://db:5432/tomato -e REDIS_URL=redis://redis:6379 -e EVAL_ENABLED=true -e JWT_SECRET=<32+ chars> -e WEBHOOK_SECRET=<secret> maven:3.9-eclipse-temurin-21 mvn spring-boot:run

## .env.example
See `.env.example`, plus: DB_URL, DB_USER, DB_PASSWORD, REDIS_URL, WEBHOOK_SECRET, EVAL_ENABLED, GEMINI_API_KEY (optional), LLM_MODEL (optional).

## API
OpenAPI at `/docs`. SSE: `GET /api/orders/{id}/track`, event `update` {orderId,status,riderId,rider,etaSeconds}.
Support: `POST /api/support/ask` {orderId?, question}; tools `get_order_status`, `get_delay_reason`; `GET /api/support/delays` (admin).

## Feature status
M1-M6 basic flows tested locally. M7 written. Not tested: offer timeout, load test, admin endpoint. No bonus features, G1 or G2.

## AI usage log
- 22 Dec: Claude generated project setup, schema, auth and order state machine.
- 23 Dec: Claude generated eval hooks, locations, dispatch, payments, tracking, AI support, docs and test scripts; it also guided deployment.
