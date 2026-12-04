# Configuration reference

Settings live in four places. When the same setting is in more than one, the lower row wins.

| Place | Holds | Who edits it |
|---|---|---|
| `orchestrator/src/main/resources/application.yml` | Every orchestrator setting with its default | Developers, with a code change |
| `config/orchestrator.yml` | Your own orchestrator setting changes, without rebuilding | You; apply with `docker compose restart orchestrator` |
| `.env` | Secrets, ports, email, test switches | You; created by `scripts/setup.ps1`; apply with `docker compose up -d` |
| `docker-compose.yml` labels | Per-service settings (`selfheal.*`) | The team that owns each service |

## 1. `.env`

| Variable | Default | Used by | Meaning |
|---|---|---|---|
| `CONTROL_TOKEN` | random | orchestrator, gateway | Shared secret for `/internal` endpoints on both sides (SEC-04). At least 16 characters. |
| `STATUS_API_TOKEN` | random | orchestrator | Lets tools read the status API with the header `X-Api-Token`, read-only. Empty switches this off. |
| `DASHBOARD_ADMIN_USER` | admin | orchestrator | Admin login name. |
| `DASHBOARD_ADMIN_PASSWORD` | random | orchestrator | Admin password; at least 10 characters or the orchestrator refuses to start. |
| `DASHBOARD_VIEWER_USER`, `DASHBOARD_VIEWER_PASSWORD` | viewer, empty | orchestrator | Optional read-only login. Empty password means no viewer login. |
| `DASHBOARD_PORT` | 9090 | compose | Dashboard port, published on 127.0.0.1 only. |
| `DASHBOARD_URL` | http://localhost:9090 | orchestrator | The link put in alert emails. |
| `RECORDS_DB_PASSWORD` | random | records-db, orchestrator | Password of the records database. |
| `SHOP_DB_PASSWORD` | random | shop-db, demo services | Password of the business database. |
| `AUTH_TOKEN_SECRET` | random, 48 characters | demo services | Signs and checks customer tokens. At least 32 characters. |
| `FAULT_TOKEN` | random | orchestrator, demo services | Protects the demo services' `/fault` endpoints. |
| `GATEWAY_PORT` | 8080 | compose | The customer port. |
| `MAILPIT_PORT` | 8025 | compose | Mailpit's web inbox, on 127.0.0.1 only. |
| `ALERT_EMAIL_ENABLED` | true | orchestrator | false: alerts on the dashboard only. |
| `ALERT_EMAIL_FROM`, `ALERT_EMAIL_TO` | selfheal@localhost, ops@localhost | orchestrator | Sender, and receivers separated by commas. |
| `SMTP_HOST`, `SMTP_PORT` | mailpit, 1025 | orchestrator | Mail server. Gmail: smtp.gmail.com, 587. |
| `SMTP_AUTH`, `SMTP_STARTTLS` | false, false | orchestrator | Gmail: true, true. |
| `SMTP_USERNAME`, `SMTP_PASSWORD` | empty | orchestrator | Gmail: your address and an app password. |
| `CHAOS_ENABLED` | true in the example | orchestrator | Chaos buttons and endpoint. **false on a real server** (SEC-08). |
| `FAULT_INJECTION` | true in the example | demo services | Allows `/fault` on the demo services. **false on a real server.** |
| `RATE_LIMIT_PER_SECOND`, `RATE_LIMIT_BURST` | 50, 100 | gateway | Requests allowed per client address (SEC-11). |
| `GATEWAY_REQUEST_TIMEOUT_MS` | 2000 | gateway | How long the gateway waits for a replica. Raise it if a business call is normally slower. |
| `TLS_KEYSTORE_PATH`, `TLS_KEYSTORE_PASSWORD` | empty | gateway | HTTPS on the gateway (section 5). Empty means plain HTTP. |

## 2. Labels on a service (`docker-compose.yml`)

| Label | Default | Allowed | Meaning |
|---|---|---|---|
| `selfheal.schema` | 1 | 1 | Version of this label format. |
| `selfheal.enabled` | not watched | true, false | Watch this service. |
| `selfheal.weight` | 3 | 1 to 5 | Importance, w in the cost model. |
| `selfheal.check` | http | http, tcp, process | How replicas are checked. |
| `selfheal.health.path` | /health | a path | Health URL path, for http. |
| `selfheal.health.port` | the only exposed port | 1 to 65535 | Port to check, and the port the gateway sends traffic to. |
| `selfheal.route` | none (internal) | a plain path | Public path the gateway sends to this service. Must be unique. |
| `selfheal.startup.grace` | 30 | 0 to 600 | Seconds after start during which failures are ignored. Set to the measured start time plus 10. |
| `selfheal.latency.limit` | 1000 | 50 to 60000 | Average response time in ms above which a replica is degraded. |
| `selfheal.stateful` | false | true, false | Databases, caches, queues: restart only, never replace. |
| `selfheal.logs.capture` | false | true, false | Save the last 50 masked log lines when a replica fails. |
| `selfheal.scale.max` | none | at least the replica count | Reserved for future scaling. Nothing uses it yet. |

A wrong value puts the service in observe-only: watched and shown, never repaired, until fixed.

## 3. Orchestrator settings (`application.yml`, `config/orchestrator.yml`)

Write them in `config/orchestrator.yml` under `selfheal:` with the same indentation as below. Starting values come from Part 14 of the architecture document.

| Setting | Default | Meaning |
|---|---|---|
| `project` | selfheal | Compose project to watch. Only its containers are touched (EC-28). |
| `app-network` | selfheal_app | Network on which replicas are reached. |
| `orchestrator-service` | orchestrator | Its own compose name; services may not depend on it (EC-29). |
| `docker.url` | http://socket-proxy:2375 | The socket proxy. |
| `docker.api-version` | v1.41 | Docker API version used; works with Docker 20.10 and newer. |
| `gateway.control-url` | http://gateway:8081 | Where the healthy list is sent. |
| `gateway.sync-interval-ms` | 5000 | Full list sent at least this often. |
| `security.lockout-failures`, `security.lockout-minutes` | 5, 15 | Dashboard lock-out. |
| `security.reject-app-network` | true | Refuse web requests that arrive through the app network. |
| `checks.interval-ms` | 2000 | Health check interval. |
| `checks.timeout-ms` | 1000 | Health check timeout. |
| `checks.failed-after` | 3 | Failed checks in a row before failed. |
| `checks.healthy-after` | 2 | Good checks in a row before healthy. |
| `checks.max-body-bytes` | 4096 | Most of a health answer that is read. |
| `checks.threads` | 16 | Parallel checks. |
| `detector.tick-ms` | 1000 | How often states are worked out. |
| `detector.warm-up-seconds` | 10 | After the orchestrator starts, watch before acting. |
| `detector.default-startup-grace-seconds` | 30 | Grace for services without the label. |
| `detector.degraded-window-seconds` | 10 | Window for gateway figures. |
| `detector.degraded-error-rate` | 0.20 | Share of failed requests that means degraded. |
| `detector.degraded-min-requests` | 5 | Fewer requests are too few to judge. |
| `detector.slow-checks-in-row` | 3 | Slow health answers in a row that mean degraded. |
| `brakes.shared-fraction` | 0.3334 | More than this share of replicas broken pauses repairs. |
| `brakes.shared-window-seconds` | 10 | Within this time. |
| `brakes.shared-release-seconds` | 60 | Released after this long below the share. |
| `brakes.shared-min-replicas` | 2 | One broken replica never engages it. |
| `brakes.crash-loop-restarts`, `brakes.crash-loop-window-minutes` | 3, 5 | Crash-loop brake. |
| `brakes.trend-restarts`, `brakes.trend-window-hours` | 4, 24 | Slow-leak alert. |
| `recovery.drain-seconds` | 5 | Wait before stopping a replica that may have requests in progress. |
| `recovery.stop-timeout-seconds` | 10 | Clean stop time before Docker kills. |
| `recovery.extra-seconds-after-grace` | 30 | A repair has grace plus this to produce a healthy replica. |
| `recovery.max-attempts` | 3 | Attempts per failure before needs-attention. |
| `recovery.reroute-max-sibling-cpu` | 70 | Reroute only to siblings below this CPU %. |
| `recovery.threads` | 8 | Repairs that can run at once. |
| `cost.downtime-cost-per-second` | 1.0 | d in the cost model. |
| `cost.failure-penalty-seconds` | 30 | F = w × d × this. |
| `cost.reroute.resource`, `.initial-seconds`, `.initial-success` | 1, 2, 0.95 | R, first T, first p of reroute. |
| `cost.restart.resource`, `.initial-seconds`, `.initial-success` | 5, 20, 0.90 | Restart. First T is replaced by the measured start-up time + 1 s as soon as it is known. |
| `cost.replace.resource`, `.initial-success` | 8, 0.90 | Replace. Its first T is restart's T plus `cost.replace-extra-seconds` (4). |
| `stats.interval-ms` | 5000 | CPU and memory readings. |
| `stats.memory-alert-fraction` | 0.90 | Memory share of the limit that raises a trend alert. |
| `notify.email-group-seconds` | 60 | At most one email per service in this time. |
| `notify.email-retry-hours` | 24 | Unsent emails are retried this long. |
| `notify.dedup-seconds` | 60 | The same alert for the same replica is not repeated within this. |
| `records.enabled` | true | false keeps records in memory only. |
| `records.*-days` | 90, 30, 30, 90, 14, 90, 365, 14 | Retention of decisions, journal, restarts, alerts, minute summaries, deployments, audit, captured logs. |

## 4. Gateway settings (environment variables)

| Variable | Default | Meaning |
|---|---|---|
| `PUBLIC_PORT`, `CONTROL_PORT` | 8080, 8081 | Customer port and orchestrator port inside the container. |
| `CONTROL_TOKEN` | required | Same value as the orchestrator's. |
| `ORCHESTRATOR_METRICS_URL` | empty (off) | Where request figures go every `METRICS_INTERVAL_MS` (2000). |
| `CONNECT_TIMEOUT_MS`, `REQUEST_TIMEOUT_MS` | 1000, 2000 | Time to connect to, and to hear from, a replica. |
| `RATE_LIMIT_PER_SECOND`, `RATE_LIMIT_BURST` | 50, 100 | Per client address. |
| `CB_FAILURE_THRESHOLD`, `CB_OPEN_SECONDS` | 5, 30 | Circuit breaker per replica. |
| `WORKER_THREADS` | 64 | Requests handled at once. |
| `MAX_BODY_BYTES` | 10485760 | Largest request body. |
| `TRUST_FORWARDED_FOR` | false | true only behind a load balancer you control. |
| `STATIC_ROUTES` | empty | Fixed routes for testing without the orchestrator. |
| `TLS_KEYSTORE_PATH`, `TLS_KEYSTORE_PASSWORD` | empty | HTTPS (next section). |

## 5. HTTPS on the gateway

On your own computer plain HTTP is fine. On a server, either put a TLS-terminating proxy you trust in front of the gateway, or let the gateway do it:

1. Get a certificate and key (for example from Let's Encrypt) and make a PKCS12 file:
   `openssl pkcs12 -export -in fullchain.pem -inkey privkey.pem -out gateway.p12 -name gateway`
2. Put `gateway.p12` in a folder `certs/` next to `docker-compose.yml` (it is in `.gitignore`).
3. Add to the gateway service in `docker-compose.yml`: `volumes: ["./certs:/certs:ro"]`, and change its port line to `"443:8080"`.
4. In `.env`: `TLS_KEYSTORE_PATH=/certs/gateway.p12` and `TLS_KEYSTORE_PASSWORD=...`.
