# ADR 0004: One healer per container

Status: accepted, December 2026

## Context

Docker can restart containers by itself (`restart: always`, `unless-stopped`, `on-failure`). If the orchestrator also restarts them, both act on the same failure: two restarts, crash-loop counts that do not match reality, and decisions that measure Docker's work instead of the orchestrator's.

## Decision

Services under the orchestrator's care use `restart: "no"` in `docker-compose.yml`. Infrastructure that the orchestrator does not watch (orchestrator, gateway, socket proxy, records-db, Mailpit) uses `restart: unless-stopped`, so Docker brings it back.

`RestartAction` still checks whether Docker already restarted a container after the failure and, if so, only waits for it to become healthy. Teams that keep a restart policy on their services therefore get correct behaviour, just less clean measurements.

## Consequences

If the orchestrator is down when a service crashes, that service stays down until the orchestrator returns (breakpoint BP-01, accepted in the design). After the computer restarts, the services are started with `docker compose up -d`; the orchestrator finds replicas that exited cleanly and leaves them alone, and repairs those that crashed while it was not watching.
