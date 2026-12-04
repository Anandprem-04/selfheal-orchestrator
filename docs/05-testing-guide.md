# Testing guide

## 1. The layers

| Layer | What it proves | Where | Needs |
|---|---|---|---|
| Unit tests | Each part's logic: detection rules, cost model, brakes, parsing, routing, security rules | Inside each module | Java 17, or only Docker with `scripts\test-all.ps1` |
| Integration tests | Parts working together for real: a gateway with fake replicas, the orchestrator's Spring setup, the records store on PostgreSQL | `GatewayIntegrationTest`, `OrchestratorSpringTest`, `PostgresRecordStoreIT` | Same; the PostgreSQL test needs Docker and is skipped without it |
| Database check | Every SQL statement of the records store runs on PostgreSQL 16 | `tests/database/check_records_sql.py` | PostgreSQL; run by CI |
| Smoke test | The whole running system, including real repairs | `tests/smoke/` | The system running |
| Manual requests | Any endpoint, by hand | `tests/http/requests.http` | The system running |

## 2. Unit and integration tests per module

| Module | Command | Number of tests | Main things covered |
|---|---|---|---|
| gateway | `.\mvnw.cmd -f gateway\pom.xml verify` | 32 | Routing, circuit breakers, rate limit, blocked paths, control token, GET retry, no POST retry |
| orchestrator | `.\mvnw.cmd -f orchestrator\pom.xml verify` | 66 unit, 8 Spring, 1 PostgreSQL | Detection rules, three brakes, cost model worked examples, learning, label checks, Docker parsing, clone safety, routing list, whole repairs against a fake Docker, event handling, security rules |
| auth-java | `.\mvnw.cmd -f services\auth-java\pom.xml verify` | 4 | Token creation and checking |
| payment-java | `.\mvnw.cmd -f services\payment-java\pom.xml verify` | 2 | Token checking |
| catalogue-python | in Docker via `scripts\test-all.ps1`, or `python -m pytest` | 7 | Health without database, endpoints, 503 on database errors, fault rules |
| order-php | `php tests\run_tests.php` | 12 | Tokens (including auth-java's format), order validation |
| notification-node | `npm test` | 4 | Batch sending, retries, rollback, masking |

`scripts\test-all.ps1` runs all of them inside containers and prints one table.

## 3. Smoke test

```powershell
powershell -ExecutionPolicy Bypass -File tests\smoke\smoke-test.ps1
```

| Step | Checklist test | Passes when |
|---|---|---|
| 1 | T-01 | All 6 services healthy within 5 minutes, no pre-flight errors |
| 2 | | Login, product list, order through the gateway work |
| 3 | EC-21 | Paying twice with one key returns the same payment, marked replayed |
| 4 | T-02 | A crashed catalogue replica is repaired and reported "recovered"; customer requests during the repair are counted |
| 5 | T-03, T-07 | A frozen orders replica shows `reachable: false` and `data: {}` with HTTP 200, then is repaired |
| 6 | T-06 | A replica stopped on purpose stays stopped-by-operator (the test starts it again afterwards) |

The result table is saved as JSON in `tests\smoke\results\`.

## 4. Chaos experiments for the research results

Start the customer traffic simulator first (`tests\traffic\simulate-traffic.ps1`, see `09-demo-guide.md`): "error" and "slow" are only detected from real traffic, and its CSV records what customers experienced. Then the dashboard's chaos buttons, or the API, break replicas on purpose. With `CHAOS_ENABLED=true` and an admin session:

| Kind | Effect | Expected handling | Measures |
|---|---|---|---|
| crash | Kills the container | Failed within 1 s (Docker event), reroute or restart | Detection time, recovery time |
| freeze | Pauses the container | Failed after 3 checks (about 5 s), drain, restart (unpause first) | Detection time for hangs |
| error | Business requests answer 500 (demo services) | Degraded from gateway figures within about 10 s | Detection from real traffic |
| slow | Business requests take 2.5 s | Degraded (average above the latency limit) | |
| leak | Memory grows (catalogue, auth, payment) | Killed for memory (catalogue: kernel; Java: JVM exits), out-of-memory alert, restart | |
| stop | Stops like a person would | Stopped-by-operator, never repaired | False repairs (should be 0) |
| two or more replicas of different services at once | | Shared-failure brake engages when more than a third are broken | Brake behaviour |

Every decision is in the `decisions` table with its detection time, chosen action, every option's cost and the recovery time; every minute's state is in `minute_summary`. `GET /api/v1/decisions` and `GET /api/v1/estimates` give the same data as JSON. For the paper, repeat each experiment 30 times and report the mean and spread of recovery time (`recovery_ms`), and compare with the simulation baselines.

## 5. What is not covered by automated tests

The real Docker calls in `DockerAdapter` (create, rename, network connect) are exercised by the smoke test only through crash, freeze and stop; the replace path runs in a real system only when a restart fails. To see it on purpose: set a service's `selfheal.startup.grace` very low, crash a replica, and watch the second attempt. The email path to a real SMTP server is checked by hand (step 6 of the getting-started guide).
