# Gateway

The gateway is the only part customers reach. It sends each request to a healthy replica of the right service, using a list the orchestrator keeps up to date. If the orchestrator stops, the gateway keeps its last list and its own circuit breakers, so customers are still served.

| | |
|---|---|
| Language | Plain Java 17 with one library, Jackson (see `docs/adr/0002-lightweight-gateway.md` for why not Spring Cloud Gateway) |
| Ports | 8080 public (published on your computer), 8081 control (orchestrator only, never published) |
| Settings | Environment variables, read by `GatewayConfig.java`; listed in `docs/02-configuration-reference.md` |
| Build and test | `..\mvnw.cmd -f gateway\pom.xml verify` (Windows) or `./mvnw -f gateway/pom.xml verify` |
| Output | `target/gateway.jar`, run with `java -jar gateway.jar` |

## 1. One request, step by step

`proxy/ProxyHandler.java` handles every request on port 8080:

1. **Rate limit.** More than 50 requests per second from one address (bursts of 100 allowed) gets HTTP 429.
2. **Blocked paths.** Anything ending in `/health`, `/health.php`, or containing `/actuator`, `/internal` or `/fault` gets 404, also when disguised with `..`, `//` or capital letters.
3. **Route.** The longest matching prefix wins: `/api/orders/12` goes to the route `/api/orders`. No route: 404. The path is passed on unchanged.
4. **Replica.** Healthy replicas are used in turn. A replica whose circuit breaker is open (5 failures in a row) is skipped for 30 seconds. None left: 503.
5. **Forward.** The request goes to `http://<replica-ip>:<port><path>` with `X-Forwarded-For`, `X-Forwarded-Proto`, `X-Forwarded-Host` and `X-Request-Id`. The control token is never passed on.
6. **Retry.** If the replica cannot be reached or times out (2 s), a GET, HEAD or OPTIONS request is tried once more on another replica. POST, PUT, PATCH and DELETE are never retried, so a payment is never sent twice by the gateway.
7. **Measure.** Time and result are counted per replica. Every 2 s the totals go to the orchestrator (`POST /internal/metrics`), which uses them to spot degraded replicas.

## 2. Every file

Paths are under `src/main/java/com/selfheal/gateway/`.

| File | What it does | Change it when |
|---|---|---|
| `GatewayApplication.java` | `main`: reads the settings, starts the gateway, finishes requests in progress for up to 5 s when Docker sends the stop signal. Sets a one-line log format. | Rarely. |
| `GatewayConfig.java` | Every setting from environment variables, with defaults and checks. Refuses to start without a 16+ character `CONTROL_TOKEN`. | You add a setting (also add it to `docker-compose.yml` and the configuration reference). |
| `Gateway.java` | Builds every part, starts the public server (HTTP, or HTTPS when a keystore is set) and the control server, and the timers. | You add a part or a timer. |
| `proxy/ProxyHandler.java` | The request path described above. | You change how requests are forwarded or retried. |
| `proxy/ClientAddress.java` | The client's address for rate limiting; trusts `X-Forwarded-For` only when `TRUST_FORWARDED_FOR=true`. | |
| `routing/Instance.java` | One replica: id, service, `http://ip:port`. Refuses anything else. | |
| `routing/RouteEntry.java` | One route: prefix, service, its healthy replicas. Checks the prefix is a plain path. | |
| `routing/RouteTable.java` | All routes as one unchangeable snapshot, longest prefix first. | |
| `routing/HealthyInstanceCache.java` | Holds the current table and swaps it in one step; ignores an older version from the orchestrator. | |
| `routing/InstanceSelector.java` | Round robin, skipping open circuits and replicas already tried. | You want a different balancing rule. |
| `routing/StaticRoutes.java` | Fixed routes from `STATIC_ROUTES`, for running the gateway without an orchestrator in a quick test. | |
| `control/ControlHandler.java` | Port 8081: `GET /internal/health` (no token), `POST /internal/instances` and `GET /internal/routes` (token). Checks every update before using it. | You add a control endpoint. |
| `resilience/InstanceCircuitBreaker.java` | One replica's breaker: closed, open for 30 s after 5 failures, then one trial request. | |
| `resilience/CircuitBreakers.java` | One breaker per replica id. | |
| `security/PublicPathBlocker.java` | The list of paths never served to the internet. | You add an internal path to a service. |
| `security/RateLimiter.java` | A token bucket per client address; forgets quiet clients after 5 minutes. | |
| `security/ControlToken.java` | Constant-time token comparison. | |
| `metrics/RequestMetrics.java` | Counts requests, errors (5xx and connection failures), total and maximum time per replica. | |
| `metrics/MetricsReporter.java` | Sends the counts to the orchestrator every 2 s; logs at most one warning a minute if it cannot. | |
| `util/Json.java`, `util/Responses.java` | The shared JSON mapper and the gateway's own JSON answers. | |
| `Dockerfile` | Builds with Maven in Docker, runs on a Java 17 runtime as a non-root user. | |

## 3. Tests

| File (under `src/test/java/com/selfheal/gateway/`) | What it checks |
|---|---|
| `routing/RouteTableTest.java` | Longest prefix, whole-segment matching, unsafe prefixes, static routes, old updates ignored. |
| `routing/InstanceSelectorTest.java` | Round robin, open circuits skipped, retries go elsewhere. |
| `resilience/InstanceCircuitBreakerTest.java` | Opening, half-open trial, closing, reopening. |
| `security/PublicPathBlockerTest.java` | Blocked and allowed paths, including tricks. |
| `security/RateLimiterTest.java` | Burst, refill, per-client buckets, token comparison. |
| `control/ControlHandlerParseTest.java` | Valid and invalid route updates. |
| `GatewayIntegrationTest.java` | A real gateway with two fake replicas: routing, headers, GET retry, no POST retry, 503, 404, control token, metrics. |

## 4. Trying it alone

Without Docker or the orchestrator, with two copies of any web server on ports 8000 and 8001:

```powershell
$env:CONTROL_TOKEN = "local-test-token-0123456789"
$env:STATIC_ROUTES = "demo=/api/demo=http://127.0.0.1:8000,http://127.0.0.1:8001"
java -jar target\gateway.jar
# then: curl http://localhost:8080/api/demo/anything
```

## 5. Limits

The gateway does not support WebSockets or HTTP/2, and it buffers request bodies up to 10 MB. Both are fine for the demo and for typical small JSON APIs. If you need either, put the same routing contract (`POST /internal/instances`) in front of a gateway that supports them; the orchestrator does not change.
