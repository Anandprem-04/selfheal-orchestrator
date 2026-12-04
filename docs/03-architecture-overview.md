# Architecture overview

This is the short version for someone joining the project. The full design, with every rule, data flow diagram, edge case and breakpoint, is the architecture document version 3 (`04_architecture_v3.md` in the project files). This page says how the code implements it and where the code differs.

## What runs

| Container | Networks | Reachable from your computer | Job |
|---|---|---|---|
| gateway | app, control | 8080 | Front door. Sends each request to a healthy replica. |
| orchestrator | control, app | 127.0.0.1:9090 | Watches, decides, repairs, records, reports. Dashboard and status API. |
| socket-proxy | control | no | The only container that touches the Docker socket; allows a short list of commands. |
| records-db | control | no (5433 with the dev file) | PostgreSQL with the orchestrator's records. |
| mailpit | control | 127.0.0.1:8025 | Test inbox for alert emails. |
| shop-db | app | no (5432 with the dev file) | PostgreSQL with the demo shop's data. Watched, stateful. |
| auth, catalogue, orders, payment | app | no | Demo services, 2 replicas each. Watched. |
| notification | app | no | Demo worker. Watched with a process check. |

**Two networks.** Customer traffic stays on the app network. Management traffic (the orchestrator's API, the gateway's control port, the socket proxy, records-db) is on the control network. The orchestrator joins the app network only to send health checks, and `AppNetworkGuard` refuses any web request sent by another container on the app network, so a broken-into service cannot reach the orchestrator. The gateway reports its figures to `orchestrator-control`, a name that exists only on the control network.

## The seven rules, and where the code keeps them

| Rule | Where |
|---|---|
| 1. The orchestrator is never on the customer's path | The gateway routes from its own memory (`HealthyInstanceCache`); the orchestrator only sends it lists. |
| 2. Every replica is checked on its own | `HealthCheckScheduler` checks each replica's own address, in parallel, with its own timeout. |
| 3. A broken replica leaves the gateway's list before it is repaired | `Engine.broken` marks it changed for `RoutingUpdater` before `startRepair`; the list goes out within 250 ms. |
| 4. The replica count never rises on its own | No action creates a replica. Replace stops the old container before starting its clone. |
| 5. Many failures at once: stop and ask a person | `SharedFailureBrake`. |
| 6. Every action is written down before it is done | `ActionJournal`, used by every action; `Reconciler` at start-up. |
| 7. Everything that may change sits behind an interface | `PlatformAdapter`, `HealthChecker`, `RecoveryAction`, `Notifier`, `PreflightRule`, `RecordStore`. |

## Where the code differs from architecture v3, and why

Each change has a short decision record in `docs/adr/`.

| v3 document said | The code does | Why | Record |
|---|---|---|---|
| Records in SQLite | Records in PostgreSQL (records-db), behind the same `RecordStore` interface | One database technology for the whole project; real concurrent access; the future "two orchestrators" feature needs it anyway. Healing never waits for it. | `adr/0001` |
| Gateway on Spring Cloud Gateway | A small plain-Java gateway with one library | It sits on every request: fast start, little memory, every line testable. Same routing contract. | `adr/0002` |
| docker-java library | Plain HTTP calls to the Docker API | Every command readable in one file; fewer dependencies. | `adr/0003` |
| (not specified) | Demo services use `restart: "no"`; infrastructure uses `unless-stopped` | One healer per container. | `adr/0004` |

## Threads inside the orchestrator

| Thread | Does |
|---|---|
| engine (1) | Every change to services and replicas: events, readings, the 1-second tick, state changes from repairs. |
| engine-timer (2) | Starts rounds of checks, stats, routing sends and other timed jobs. |
| health-check (16) | Health checks and CPU/memory readings. |
| recovery (8) | One thread per repair in progress. |
| docker-events (1) | Keeps the Docker event stream open. |
| engine-background (4) | Start-up, comparing with Docker, pre-flight, emails, clean-up. |
| records-writer (1) | Queued writes to records-db. |

Only the engine thread changes state; everyone else sends it a task or reads a copy.

## The cost model in one line

For each possible action: **E = R + w × d × T + (1 − p) × F**, with F = w × d × 30 s. R is fixed per action (reroute 1, restart 5, replace 8); w is the service's weight; d is 1; T and p are learned per service and action from every repair. The cheapest possible action wins. With the defaults, a frozen payment replica with a healthy sibling is rerouted (18.5 against 115 for a plain restart); if the background restart then fails, replace (138) beats another restart (182.5). `decide/CostModelTest.java` checks these numbers.
