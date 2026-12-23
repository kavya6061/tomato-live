# Tomato Live

## Run (Windows cmd)
    docker compose up -d
    docker run --rm -it --network tomato-live_default -p 8080:8080 -v "%cd%:/app" -v maven-cache:/root/.m2 -w /app -e DB_URL=jdbc:postgresql://db:5432/tomato -e REDIS_URL=redis://redis:6379 -e EVAL_ENABLED=true -e JWT_SECRET=<32+ chars> maven:3.9-eclipse-temurin-21 mvn spring-boot:run
API docs: http://localhost:8080/docs

## Feature status
M1 auth, M2 order states, M3 rider locations, M4 dispatch: written, not fully tested. M5 to M7: pending.

## AI usage log
- 22 Dec: Claude generated project setup, schema, auth and order state machine.
- 23 Dec: Claude generated eval hooks, rider locations and dispatch worker.
