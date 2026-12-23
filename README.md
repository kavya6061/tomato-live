# Tomato Live

## Run
    docker compose up -d
    export JWT_SECRET=$(openssl rand -hex 32)
    mvn spring-boot:run
API docs: http://localhost:8080/docs

## Feature status
M1 auth and M2 order state machine: written, not yet tested. M3 to M7: pending.

## AI usage log
- 22 Dec: Claude generated project setup, schema, auth and order state machine.
