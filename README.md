# Self-Healing Orchestrator

A lightweight, cost-aware self-healing orchestrator for small microservice deployments on one Docker host. It watches every replica of every service, notices crashes within a second and freezes within about five seconds, moves customers to healthy replicas first, then picks the cheapest repair (reroute, restart or replace) with a cost model that learns from every repair. Every decision is recorded with the cost of each option, and reported on a dashboard and by email.

Business services need no code change: a health URL and a few labels in `docker-compose.yml`. This repository contains the orchestrator, its gateway, and a small demo shop in four languages to show it working.

Part of the final-year B.Tech CSE project and research paper "A Lightweight Self-Healing Orchestration Framework with Cost-Aware Recovery Action Selection for Small-Scale Microservice Deployments", Department of CSE, Galgotias University.

## Start in five commands (Windows, Docker Desktop running)

```powershell
cd C:\dev\selfheal-orchestrator
powershell -ExecutionPolicy Bypass -File scripts\setup.ps1      # creates .env with random secrets, prints the dashboard password
docker compose up -d --build                                    # first build takes 5 to 10 minutes
# open http://localhost:9090 (dashboard, user admin) and http://localhost:8080/api/catalogue/products (the shop)
powershell -ExecutionPolicy Bypass -File tests\smoke\smoke-test.ps1   # end-to-end check with real repairs
```

Linux or macOS: `./scripts/setup.sh`, `docker compose up -d --build`, `bash tests/smoke/smoke-test.sh`.

Full guide: [docs/01-getting-started-windows.md](docs/01-getting-started-windows.md).

## What is where

| Path | What it is |
|---|---|
| `orchestrator/` | The orchestrator: detection, brakes, cost model, repairs, records, status API, dashboard (Java 17, Spring Boot) |
| `gateway/` | The front door: routes to healthy replicas, circuit breakers, retry, rate limit (Java 17) |
| `services/` | Demo shop: auth (Java), catalogue (Python), orders (PHP), payment (Java), notification worker (Node.js) |
| `database/postgres/` | Schemas: `shop/` for the demo shop, `records/` for the orchestrator |
| `config/orchestrator.yml` | Your own orchestrator settings, without rebuilding |
| `.env.example` | Template for `.env`, the file with secrets and ports (made by `scripts/setup.ps1`) |
| `docker-compose.yml` | The whole system; `docker-compose.dev.yml` adds database ports for local tools |
| `scripts/` | Setup, system check, run every test |
| `tests/` | Smoke test, manual requests, database check |
| `docs/` | Guides, configuration reference, workflow, testing, databases, troubleshooting, decision records |
| `.github/` | CI pipeline, release pipeline, dependency updates, templates |
| `mvnw`, `mvnw.cmd`, `pom.xml` | Build every Java module without installing Maven: `.\mvnw.cmd verify` |

## Ports on your computer

| Port | What |
|---|---|
| 8080 | Gateway, the shop's public entrance |
| 9090 | Dashboard and status API (this computer only) |
| 8025 | Mailpit, the test inbox for alert emails (this computer only) |

Demo customer logins: `priya`, `rahul`, `staff`, password `Demo@123`.

## Tests

| What | Command |
|---|---|
| Every unit test of every module (only Docker needed) | `scripts\test-all.ps1` |
| Java modules only (Java 17 needed) | `.\mvnw.cmd verify` |
| The running system, with real repairs | `tests\smoke\smoke-test.ps1` |

The CI pipeline runs all of this on every pull request; see [docs/04-development-workflow.md](docs/04-development-workflow.md).

## Before using it on a real server

Set `CHAOS_ENABLED=false` and `FAULT_INJECTION=false`, put HTTPS in front of the gateway (docs/02, section 5), keep port 9090 closed to the internet (reach the dashboard through an SSH tunnel or VPN), and read [SECURITY.md](SECURITY.md).

## Licence

Apache License 2.0, see [LICENSE](LICENSE).
