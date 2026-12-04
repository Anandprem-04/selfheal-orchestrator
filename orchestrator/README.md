# Orchestrator

The orchestrator watches every replica of every service, decides the cheapest repair when one breaks, carries the repair out, and records and reports what it did. It is never on the customer's path: if it stops, the gateway keeps serving customers with the last list of healthy replicas it received.

This page is for the developer who has to change it. It explains how the parts fit together, then every file, then how to make the common changes safely.

| | |
|---|---|
| Language | Java 17, Spring Boot 3.5 (web server, security, mail, database pool) |
| Port | 9090 inside the container; published as `127.0.0.1:9090` on your computer only |
| Talks to | Docker through the socket proxy, the gateway's control port, records-db, the mail server, the replicas' health URLs |
| Settings | `src/main/resources/application.yml`, overridden by `config/orchestrator.yml` and `.env` |
| Build and test | `..\mvnw.cmd -f orchestrator\pom.xml verify` (Windows) or `./mvnw -f orchestrator/pom.xml verify` |
| Run alone | needs Docker, the socket proxy and the gateway; normally started with `docker compose up -d` |

## 1. How it works, in one page

```text
           Docker events ──┐        Health checks ──┐    Gateway figures ──┐    CPU/memory ──┐
          (platform/docker)│         (monitor)      │     (monitor)        │    (monitor)    │
                           ▼                        ▼                      ▼                 ▼
                 ┌──────────────────────────── core/Engine (one thread) ─────────────────────────┐
                 │  ServiceRegistry: services and replicas, rebuilt from Docker                  │
                 │  FailureDetector: every second, works out each replica's state                │
                 │  Brakes: shared failure, crash loop, new version                               │
                 └────────────┬───────────────────────────────┬──────────────────────────────────┘
                              │ replica broken                │ any state change
                              ▼                               ▼
                 recover/RecoveryExecutor           recover/RoutingUpdater ──► gateway's healthy list
                   decide/DecisionEngine + CostModel
                   recover/action: Reroute, Restart, Replace (journaled step by step)
                              │
                              ▼
                 notify/AlertService ──► dashboard popups, grouped emails
                 store/PostgresRecordStore ──► records-db (decisions, journal, estimates, ...)
```

**One writer.** Every change to services and replicas happens on one thread, the engine thread. Docker events, health results, gateway figures, the detector tick and the state changes reported by running repairs all arrive as small tasks on that thread (`Engine.submit`). Other threads only read copies (`ReplicaView`, `ServiceView`). This is why the logic needs no other locks and cannot race with itself. If you add code that changes a `Replica` or `ServiceGroup`, it must run through `Engine.submit`.

**Core without Spring.** Everything except `config/`, `api/`, `web/`, `chaos/ChaosController`, `notify/DashboardNotifier` and `notify/SpringMailTransport` is plain Java with constructor parameters. `config/OrchestratorConfig` is the only place that builds and connects the parts. The core is tested without starting Spring.

**A failure, from start to end** (walkthrough 8.3 of the architecture document):

1. A replica stops answering. `HealthCheckScheduler` runs its check every 2 s; three timeouts in a row are recorded on the `Replica`.
2. On the next tick, `FailureDetector` returns "failed". `Engine.broken` marks it failed, tells `RoutingUpdater` (the replica leaves the gateway's list within 250 ms), raises an alert, and feeds `SharedFailureBrake`.
3. If no brake is on and the warm-up is over, `Engine.startRepair` opens an incident and hands it to `RecoveryExecutor`, on its own thread.
4. `RecoveryExecutor` checks the brakes again, collects the facts (`DecisionInput`), and `DecisionEngine` prices every action with `CostModel`. The decision and every option's cost are saved.
5. The chosen action runs. Each step is written to the journal before it runs. It waits until the replica passes two checks.
6. The result updates the learned time and success chance (`EstimateStore`), the replica is marked healthy, it rejoins the gateway's list, and a "recovered" alert goes out. If it failed, the next attempt is decided, up to 3; then the replica is marked needs-attention.

## 2. Every file

Paths are under `src/main/java/com/selfheal/orchestrator/` unless they start with `src/`.

### Start-up and settings: `config/`, root

| File | What it does | Change it when |
|---|---|---|
| `OrchestratorApplication.java` | The `main` method. Starts Spring Boot. | Rarely. |
| `config/SelfHealProperties.java` | Every `selfheal.*` setting as one Java object with its default. Plain Java; Spring fills it from `application.yml`, `config/orchestrator.yml` and environment variables. | You add a setting. Add the field with a safe default, a getter and setter, a line in `application.yml`, and a row in `docs/02-configuration-reference.md`. |
| `config/OrchestratorConfig.java` | Builds every part and connects them. Holds the lists of recovery actions, health checkers, notifiers and pre-flight rules. Chooses PostgreSQL or in-memory records. | You add an action, checker, notifier or rule: create the class, add it to the list here. |
| `config/SecurityConfig.java` | Who may call what: dashboard login with lock-out, admin and viewer roles, API token, control token, CSRF, Content-Security-Policy. Refuses to start without a dashboard password and control token. | You add an endpoint that needs a different role. |
| `config/EngineLifecycle.java` | Starts the engine when the application is ready and stops it on shutdown. | Rarely. |
| `src/main/resources/application.yml` | Default value of every setting, and the environment variables that feed them. | With every new setting. |

### Data shapes: `model/`

| File | What it is |
|---|---|
| `ReplicaState.java` | The 8 replica states (starting, healthy, degraded, failed, recovering, stopped-by-operator, needs-attention, finished) and their JSON names. |
| `ServiceState.java` | The 7 service states shown by the status API. |
| `FailureType.java` | Why a replica broke: CRASH, OUT_OF_MEMORY, NO_ANSWER, DEGRADED, NEVER_HEALTHY. Saved with each decision. |
| `CheckType.java` | http, tcp or process, read from the `selfheal.check` label. |
| `ServiceSpec.java` | A service's settings from its labels: weight, check, health path and port, route, grace, latency limit, stateful, log capture. |
| `HealthReading.java` | One health check result: passed or not, reachable or not, status code, time, reason, and the JSON fields read (status, version). |
| `ContainerInfo.java` | What Docker says about one container, without any Docker types: name, compose service, image ID, IPs, labels, memory limit, risky settings. |
| `ContainerStats.java` | One CPU and memory reading. |
| `PlatformEvent.java` | One container event (start, die, kill, oom, destroy...). |
| `Replica.java` | One replica with its live state and counters. Changed only on the engine thread. The **slot** (container name) stays the same through restarts and replaces. |
| `ReplicaView.java` | Read-only copy of a `Replica` for other threads. |
| `ServiceGroup.java` | One service, its replicas, its label errors, pre-flight errors and deployment state. Changed only on the engine thread. |
| `ServiceView.java` | Read-only copy of a `ServiceGroup`. |
| `Alert.java` | One alert: level, kind, service, replica, title, message. |

### Talking to Docker: `platform/`

Nothing outside this package knows it is talking to Docker. A future Kubernetes or multi-server version is a new implementation of `PlatformAdapter`.

| File | What it does | Change it when |
|---|---|---|
| `PlatformAdapter.java` | The interface: list, inspect, restart, start, stop, kill, pause, rename, remove, clone, stats, logs, events. | A new kind of platform command is needed. Then also allow it in the socket proxy in `docker-compose.yml`. |
| `PlatformException.java` | Thrown when Docker cannot be reached or refuses. Carries the HTTP status. | Rarely. |
| `ActionMarkers.java` | Remembers containers the orchestrator itself is acting on, so the events its own restart causes are not mistaken for a crash; and chaos kills, so they are treated as crashes. | You add an action that stops or starts containers. |
| `docker/DockerApiClient.java` | Plain HTTP calls to the Docker Engine API through the socket proxy (no Docker library), including the event stream. | Rarely. |
| `docker/DockerAdapter.java` | The Docker version of `PlatformAdapter`. Every Docker command the orchestrator can send is in this one file, with the table of API calls at the top. | You add a command. Keep the table at the top current. |
| `docker/DockerJson.java` | Turns Docker's JSON into `ContainerInfo`, `PlatformEvent` and `ContainerStats`; removes the frame headers from log output. Pure functions, tested with saved Docker answers. | Docker changes its answer format. |
| `docker/ContainerCloner.java` | Builds the request for an exact clone (same image ID, settings, labels, networks) and refuses privileged, host-network, host-folder and added-capability containers (SEC-02). | You need to copy another setting to clones. |
| `docker/DockerEventListener.java` | Keeps the event stream open; reconnects with back-off and with `since`, so no event is lost, then asks for a full comparison with Docker. | Rarely. |

### Finding services: `discovery/`

| File | What it does | Change it when |
|---|---|---|
| `Labels.java` | The names of every `selfheal.*` label. | You add a label (also add it to `LabelReader`, `LabelValidator`, the checklist and the configuration reference). |
| `LabelReader.java` | Reads labels into a `ServiceSpec` with defaults. Never fails. | New label. |
| `LabelValidator.java` | Finds wrong label values. Any error puts the service in observe-only (EC-22). | New label or new rule. |
| `ServiceRegistry.java` | The live list of services and replicas, grouped by compose service, only for this compose project (EC-28). Ignores `-old-` containers left by an interrupted replace. | Rarely. |

### Checking configuration: `preflight/`

| File | What it does |
|---|---|
| `PreflightRule.java` | The interface every rule implements. |
| `PreflightFinding.java` | One problem: service, rule id, ERROR or WARNING, message. |
| `PreflightContext.java` | What rules may look at: the service, Docker's details of one container, all services, one health probe. |
| `PreflightChecker.java` | Runs every rule once a minute per service. ERROR findings put the service in observe-only until fixed. |
| `rules/LabelRule.java` | PF-LABEL: label errors. |
| `rules/HealthEndpointRule.java` | PF-HEALTH-LOGIN, -REDIRECT, -PATH, -REFUSED (errors) and -SLOW (warning), from one real call. |
| `rules/RouteClashRule.java` | PF-ROUTE-CLASH: two services with the same route. |
| `rules/ComposeSetupRule.java` | PF-DEPENDS-ON-ORCHESTRATOR (error), PF-PUBLISHED-PORT and PF-CONTAINER-NAME (warnings). |
| `rules/ResourceRule.java` | PF-NO-MEMORY-LIMIT, PF-LATEST-TAG, PF-STATEFUL-IMAGE, PF-SINGLE-REPLICA (warnings). |
| `rules/StartCommandRule.java` | PF-SHELL-FORM (warning). |

To add a rule: create a class in `rules/`, add it to the list in `OrchestratorConfig.engine(...)`, add a test, and add a row to the pre-flight table in `docs/08-service-readiness-checklist.md`.

### Watching: `monitor/`

| File | What it does |
|---|---|
| `check/HealthChecker.java` | The interface for a kind of check. |
| `check/CheckTarget.java` | What a check needs: address, port, path, type. |
| `check/HttpHealthChecker.java` | Calls the health URL: 2xx within 1 s, no redirect, reads at most 4 KB, keeps `status` and `version`. |
| `check/TcpHealthChecker.java` | Opens a connection to the port. |
| `check/ProcessHealthChecker.java` | For workers: healthy while running; crashes come from Docker events. |
| `HealthCheckScheduler.java` | Runs a round of checks every 2 s in parallel, never two at once for the same replica (BP-14). Also the on-demand check for the status API. |
| `HealthState.java` | Gateway figures in 10-second windows, and per-minute totals that are written to `minute_summary`. Engine thread only. |
| `MetricsWindow.java` | The 10-second window of request counts, errors and response times for one replica. |
| `MetricsReceiver.java` | Reads the JSON the gateway sends to `/internal/metrics`. |
| `StatsCollector.java` | Reads CPU and memory of every running replica every 5 s. |

### Deciding the state: `detect/`

| File | What it does | Change it when |
|---|---|---|
| `FailureDetector.java` | The rules of Part 6.2: grace, never healthy, 3 failures, degraded by error rate or slowness, 2 good checks. Pure: reads a replica, returns a verdict. | You change what counts as failed or degraded. Update `FailureDetectorTest` first. |
| `SharedFailureBrake.java` | Pauses all repairs when more than a third of replicas break within 10 s; releases after 60 s below that, or by hand. | |
| `CrashLoopGuard.java` | Counts restarts per slot; 3 in 5 minutes stops healing. | |
| `TrendWatcher.java` | Alerts only: 4 restarts in 24 h (slow leak), memory above 90% of the limit 3 readings in a row. | |

### Deciding the repair: `decide/`

| File | What it does |
|---|---|
| `CostModel.java` | E[C] = R + w × d × T + (1 − p) × F, with the worked example in its comment. |
| `Estimate.java` | T, p and the number of repairs they are based on. |
| `EstimateStore.java` | First guesses (restart T from the measured start-up time), and learning: T moves 30% towards each measurement, p halves after a failure. |
| `DecisionInput.java` | The facts for one decision: weight, stateful, routed, attempt, failed restarts, siblings, clone refusal, free memory. |
| `Feasibility.java` | Possible or not, with the reason that is saved. |
| `ActionOption.java` | One priced option with every part of its cost; also the JSON shape saved in `decisions.options`. |
| `DecisionEngine.java` | Asks each action if it is possible, prices it, picks the cheapest. |

### Repairing: `recover/`

| File | What it does | Change it when |
|---|---|---|
| `RecoveryExecutor.java` | Runs one incident from brakes to result, up to 3 attempts; saves decisions; learns from results. Also waits for health (`awaitHealthy`). | |
| `ReplicaStateWriter.java` | How a repair thread asks the engine to change a replica's state. Implemented by `Engine`. | |
| `ActionJournal.java` | Writes each step before it runs and marks it done or failed (rule 6). | |
| `Reconciler.java` | At start-up, finishes or undoes an interrupted replace using the `-old-` container, and closes unfinished journal steps (BP-02). | You add an action with steps that must be undone after a crash. |
| `RoutingUpdater.java` | Builds the healthy list per route and sends it to the gateway on change and every 5 s. Sends nothing during warm-up. | You change which replicas receive traffic. |
| `action/RecoveryAction.java` | The interface: name, resource cost R, feasibility, run. | |
| `action/RerouteAction.java` | Siblings carry the traffic; background restart. First attempt only. | |
| `action/RestartAction.java` | Drain if alive, restart, wait for health. Skips the restart if Docker already did it. | |
| `action/ReplaceAction.java` | Stop, rename to `-old-`, create exact clone with the same name, start, wait; remove old or roll back. Never stateful; only after a failed restart. | |
| `action/ActionContext.java` | Everything an action needs. | |
| `action/ActionResult.java`, `action/EstimateUpdate.java` | The outcome and what to learn from it. | |
| `action/RecoveryHooks.java` | Waiting for health, pausing, recording restarts; faked in tests. | |

**Adding an action** (for example `ScaleUpAction` in the future): implement `RecoveryAction`, give it a name, an R and a feasibility rule; journal every step; return `EstimateUpdate`s; add first-guess values to `EstimateStore.initial` and `SelfHealProperties.Cost`; add it to the list in `OrchestratorConfig.decisionEngine`; add an undo path to `Reconciler` if a crash could leave it half done; switch it off by default.

### Alerts: `notify/`

| File | What it does |
|---|---|
| `Notifier.java` | The interface for an alert channel. |
| `AlertService.java` | Sends each alert to every channel and records it; the same alert for the same replica is sent once a minute. |
| `DashboardNotifier.java` | Pushes alerts to open dashboards (Server-Sent Events), with a keep-alive every 20 s. |
| `EmailNotifier.java` | Groups alerts: one email per service per minute, retried for 24 h; never includes log lines. |
| `MailTransport.java`, `SpringMailTransport.java` | Sending one email; the Spring version uses the `SPRING_MAIL_*` settings. |
| `LogMasker.java` | Hides emails, card numbers, phone numbers, tokens and passwords in log lines. |
| `LogCapture.java` | Saves the last 50 masked log lines of a failed replica when its service has `selfheal.logs.capture: "true"`. |

### Records: `store/`

| File | What it does |
|---|---|
| `RecordStore.java` | The interface: every write and every query the orchestrator uses. |
| `Records.java` | The row shapes, one per table. |
| `PostgresRecordStore.java` | Plain JDBC to records-db. All SQL is in the `Sql` class. Id-returning writes run at once; other writes are queued on one background thread and retried when the database is down. Healing never waits for it. |
| `InMemoryRecordStore.java` | For tests, and when `RECORDS_ENABLED=false`. |

The tables themselves are in `../database/postgres/records/01_schema.sql` and explained in `docs/06-database.md`. If you change SQL, run `tests/database/check_records_sql.py` (the CI job "database" does).

### The engine: `core/`

| File | What it does |
|---|---|
| `Engine.java` | Start-up sequence, timers, Docker event handling, the detector tick, deployments and the new-version brake, readings, pre-flight rounds, operator actions, and the state changes asked for by repairs. The table of timers is at the top of the file. |

### Web: `api/`, `web/`, `chaos/`, static files

| File | What it does |
|---|---|
| `api/StatusApiController.java` | `/api/v1/health`, `/services`, `/services/{name}`, `/services/{name}/replicas/{id}`, `POST .../check`. |
| `api/StatusService.java` | Builds those answers from copies of the registry; a silent replica gets `reachable: false` and `data: {}`. |
| `api/dto/SystemHealth.java`, `ServiceStatus.java`, `ReplicaStatus.java` | The JSON shapes (snake_case). |
| `api/RecordsApiController.java` | `/api/v1/decisions`, `/alerts`, `/preflight`, `/deployments`, `/estimates`, `/audit`. |
| `api/OperatorController.java` | `/api/v1/me`, resume repairs, retry a needs-attention replica. |
| `api/EventsController.java` | `/api/v1/events`, the alert stream. |
| `api/InternalController.java` | `/internal/metrics` from the gateway. |
| `api/ApiErrors.java` | Turns expected errors into short JSON answers (400, 409). |
| `chaos/ChaosService.java`, `chaos/ChaosController.java` | Breaking a replica on purpose: crash, freeze, unfreeze, stop, and app faults for the demo services. Off unless `CHAOS_ENABLED=true`; admin only; audited. |
| `web/ApiTokenFilter.java` | Lets the gateway (control token) and monitoring tools (API token, read-only) in without a login. |
| `web/LoginAttemptService.java`, `web/LoginLockoutFilter.java` | Five wrong passwords lock that user name from that address for 15 minutes. |
| `web/CsrfCookieFilter.java` | Keeps the XSRF-TOKEN cookie present for the dashboard's JavaScript. |
| `web/AppNetworkGuard.java` | Refuses requests sent by other containers on the app network, so a broken-into service cannot reach the API. Decides by the sender, because Docker Desktop delivers the published dashboard port through the app network. |
| `src/main/resources/static/login.html`, `assets/login.js` | The sign-in page. |
| `src/main/resources/static/index.html`, `assets/app.js`, `assets/app.css` | The dashboard. Builds the page with `textContent` only, never HTML from data (SEC-07). |

### Tests: `src/test/java/com/selfheal/orchestrator/`

| File | What it checks |
|---|---|
| `decide/CostModelTest.java` | The worked examples: reroute 18.5, restart 115; after a failed restart 182.5 against replace 138; worker restart 11.5. |
| `decide/EstimateStoreTest.java` | First guesses and learning rules. |
| `detect/FailureDetectorTest.java` | Grace, never healthy, 3 failures, degraded, recovery, hands-off states, workers. |
| `detect/BrakesTest.java` | Shared-failure brake, crash loop, trend alerts. |
| `discovery/LabelsTest.java` | Defaults, every label, wrong values, project filter. |
| `platform/docker/DockerJsonTest.java` | Parsing real-shaped Docker answers, clone plans and refusals. The saved answers are in `src/test/resources/docker/`: `inspect-payment.json` (a container), `event-die.json` (a crash event), `stats.json` (a CPU and memory reading). |
| `notify/NotifyTest.java` | Masking, email grouping and retry, duplicate suppression. |
| `recover/RoutingUpdaterTest.java` | Which replicas go to the gateway. |
| `recover/RecoveryExecutorTest.java` | Whole repairs against a fake Docker: reroute, restart then replace, stateful, crash loop, shared brake. |
| `core/EngineTest.java` | Event handling: crash, stop by a person, chaos kill, own actions, freeze, warm-up, observe-only, removal. |
| `api/StatusServiceTest.java` | Service state from replica states. |
| `web/LoginAttemptServiceTest.java` | Lock-out. |
| `OrchestratorSpringTest.java` | Starts the whole application and checks the access rules and security headers. |
| `store/PostgresRecordStoreIT.java` | The records store against a real PostgreSQL in Docker (skipped without Docker). |
| `support/FakePlatform.java`, `support/Fixtures.java` | Test helpers: a pretend Docker, a movable clock, ready-made containers. |

## 3. Making changes safely

1. Write or change the test first, in the matching test class. Most logic can be tested without Spring or Docker.
2. Keep the "one writer" rule: state changes go through `Engine.submit`.
3. Any new Docker command goes in `DockerAdapter` and needs the socket proxy to allow it.
4. New features start switched off, with a setting in `SelfHealProperties` and `application.yml`.
5. Run `..\mvnw.cmd -f orchestrator\pom.xml verify`, then the smoke test against the running system (`tests\smoke\smoke-test.ps1`).
6. Update this page if you add, rename or remove a file.
