# Changelog

## Unreleased

## 1.0.1 - 2026-12-04

- Fix: the dashboard answered every request with 404 on Docker Desktop. Docker Desktop delivers the published port 9090 through the app network, and the app-network guard refused everything arriving there. The guard (`web/AppNetworkGuard`) now decides by the sender: it refuses only requests sent by other containers of the project on the app network, and logs a warning when it does. Requests from your own computer are let through on either network.
- The gateway now reports its figures to `orchestrator-control`, a name that exists only on the control network, so the reports never travel over the app network.
- Fix: auth-java and payment-java stopped at start with "No default constructor found". `TokenService` and `TokenVerifier` have two constructors (one for tests), so Spring needs `@Autowired` on the one it should use.
- New: `tests/traffic/simulate-traffic.ps1`, a customer traffic simulator, and `docs/09-demo-guide.md`, a step-by-step demo of every failure kind with live traffic.

## 1.0.0 - 2026-12-04

First complete version.

- Orchestrator: discovery by labels, pre-flight checks, per-replica http/tcp/process checks, gateway figures, Docker events, detection rules with start-up grace and warm-up, shared-failure, crash-loop and new-version brakes, cost-aware decisions (reroute, restart, replace) with learned estimates, journaled repairs with reconciliation, routing updates, alerts by dashboard and grouped email, masked log capture, status API v1, dashboard, chaos tests, PostgreSQL records.
- Gateway: routing to healthy replicas, circuit breaker per replica, GET-only retry, rate limit, blocked internal paths, figures to the orchestrator, optional HTTPS.
- Demo shop: auth (Java), catalogue (Python), orders (PHP), payment (Java), notification worker (Node.js), with fault injection for demos.
- Docker Compose setup, setup and test scripts, smoke test, CI and release pipelines, documentation for every module.
