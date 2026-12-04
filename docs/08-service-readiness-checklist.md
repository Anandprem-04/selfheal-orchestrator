# Service Readiness Checklist

## For teams putting their services under the Self-Healing Orchestrator

Fill this in for each service before going live. Most problems are caught automatically by the orchestrator's pre-flight check, listed in section 4. The items in section 3 cannot be seen from outside a service, so your team confirms them here.

The IDs in brackets, such as (EC-17), point to the edge case register of the architecture document (version 3). The demo services in `services/` meet every item and can be copied as examples.

---

## 1. The health URL

Every service that serves web requests needs a health URL. The orchestrator calls it on every replica every two seconds.

**The rules**

1. It answers **without a login**.
2. It answers **within 1 second**.
3. It returns a status from **200 to 299**. Redirects count as failure.
4. It checks **only the service itself**. Do not check the database or other services. If the database is slow, every service would fail at once.
5. The service listens on **0.0.0.0**, not 127.0.0.1.

**Optional:** return a small JSON body. The orchestrator reads `status` and `version` if present. Sending `version` lets it recognise a new deployment.

```json
{ "status": "UP", "version": "1.4.0" }
```

### 1.1 Java, Spring Boot

Spring Boot already has a health URL. Use the liveness one, because it does not check the database.

`application.properties`:

```properties
management.endpoints.web.exposure.include=health
management.endpoint.health.probes.enabled=true
management.endpoint.health.show-details=never
server.address=0.0.0.0
```

The URL is `/actuator/health/liveness`. If the service uses Spring Security, allow it without a login:

```java
http.authorizeHttpRequests(auth -> auth
    .requestMatchers("/actuator/health/**").permitAll()
    .anyRequest().authenticated());
```

### 1.2 Python, FastAPI

```python
from fastapi import FastAPI

app = FastAPI()
APP_VERSION = "1.4.0"

@app.get("/health")
def health():
    return {"status": "UP", "version": APP_VERSION}
```

Start it on all addresses:

```dockerfile
CMD ["uvicorn", "main:app", "--host", "0.0.0.0", "--port", "8000"]
```

For Flask, use `gunicorn -b 0.0.0.0:8000 app:app`. The Flask development server listens on 127.0.0.1 by default and cannot be reached.

### 1.3 PHP

A file named `health.php` in the web root:

```php
<?php
header('Content-Type: application/json');
http_response_code(200);
echo json_encode(['status' => 'UP', 'version' => '1.4.0']);
```

Do not open a database connection in this file.

### 1.4 Node.js, Express

```javascript
const express = require('express');
const app = express();

app.get('/health', (req, res) => {
  res.json({ status: 'UP', version: process.env.APP_VERSION });
});

const server = app.listen(3000, '0.0.0.0');

// Finish requests in progress when Docker asks the service to stop
process.on('SIGTERM', () => server.close(() => process.exit(0)));
```

### 1.5 Services with no web port

Background workers and queue consumers do not serve requests. Give them this label, and the orchestrator will act only on crashes that Docker reports:

```yaml
selfheal.check: "process"
```

---

## 2. Example compose entries

### 2.1 A normal service

```yaml
catalogue:
  image: yourcompany/catalogue:1.4.0      # exact version, never "latest"
  deploy:
    replicas: 2                            # at least 2 for anything important
  mem_limit: 256m                          # always set a memory limit
  init: true                               # passes stop signals correctly
  networks: [app]
  logging:
    driver: json-file
    options: { max-size: "10m", max-file: "3" }
  depends_on:
    db: { condition: service_healthy }
  labels:
    selfheal.schema: "1"
    selfheal.enabled: "true"
    selfheal.weight: "3"
    selfheal.check: "http"
    selfheal.health.path: "/health"
    selfheal.health.port: "8000"
    selfheal.route: "/api/catalogue"
    selfheal.startup.grace: "20"
  # Do NOT add "ports:" or "container_name:"
```

### 2.2 A database

```yaml
db:
  image: postgres:16.4
  volumes: [dbdata:/var/lib/postgresql/data]
  mem_limit: 1g
  networks: [app]
  healthcheck:
    test: ["CMD-SHELL", "pg_isready -U shop"]
    interval: 5s
    retries: 10
  labels:
    selfheal.enabled: "true"
    selfheal.weight: "5"
    selfheal.check: "tcp"
    selfheal.health.port: "5432"
    selfheal.stateful: "true"              # restart only, never replace
    selfheal.startup.grace: "30"
```

### 2.3 Start commands

Write the start command in **exec form**, with square brackets. The service then receives Docker's stop signal and can finish its work.

```dockerfile
# Correct
CMD ["java", "-jar", "app.jar"]

# Wrong: a shell sits in between and the stop signal is lost
CMD java -jar app.jar
```

---

## 3. The checklist

Service name: ____________________ Team: ____________________ Date: ______________

### 3.1 Health

| ID | Check | Why it matters | Done |
|---|---|---|---|
| C-01 | The health URL answers without a login (EC-01) | Otherwise every replica looks failed | ☐ |
| C-02 | It returns 2xx within 1 second, without redirecting (EC-02, EC-05) | Anything else counts as a failure | ☐ |
| C-03 | It checks only the service, not the database or other services (EC-03) | Otherwise one slow database fails every service | ☐ |
| C-04 | The service listens on 0.0.0.0 (EC-10) | Otherwise nothing outside the container can reach it | ☐ |
| C-05 | Workers with no web port use `selfheal.check: process` (EC-04) | Otherwise they cannot be checked | ☐ |

### 3.2 Starting and stopping

| ID | Check | Why it matters | Done |
|---|---|---|---|
| C-06 | `selfheal.startup.grace` is set to the measured start time plus 10 seconds (EC-09) | Otherwise new replicas are judged before they finish starting | ☐ |
| C-07 | The service retries its database connection at start-up (EC-11) | Otherwise it crashes if the database is a few seconds late | ☐ |
| C-08 | Database migrations run once as a separate job, not in every replica (EC-12) | Otherwise replicas clash or leave the schema half-changed | ☐ |
| C-09 | The start command uses exec form, and the service finishes requests in progress within 10 seconds of a stop signal (EC-16) | Otherwise requests are cut off on every restart | ☐ |

### 3.3 Data and state

| ID | Check | Why it matters | Done |
|---|---|---|---|
| C-10 | Login sessions are stored in a shared store, such as Redis, or in tokens, not in one replica's memory (EC-17) | Otherwise users are logged out when traffic moves to another replica | ☐ |
| C-11 | Uploaded and generated files are saved to a volume or cloud storage, not inside the container (EC-18) | Otherwise they are lost when a replica is replaced | ☐ |
| C-12 | Databases, caches and queues have `selfheal.stateful: "true"` (EC-19) | Otherwise a replacement could start empty | ☐ |
| C-13 | Scheduled tasks run in one place only, not in every replica (EC-20) | Otherwise emails and reports go out twice | ☐ |
| C-14 | Payment and order requests carry a unique key, so a repeated request is not processed twice (EC-21) | Customers often press Pay again after a timeout | ☐ |

### 3.4 Configuration and resources

| ID | Check | Why it matters | Done |
|---|---|---|---|
| C-15 | No `ports:` entry (EC-24) | It bypasses the gateway and blocks a second replica | ☐ |
| C-16 | No `container_name:` entry (EC-25) | It allows only one replica | ☐ |
| C-17 | Services with weight 4 or 5 have at least 2 replicas (EC-26) | With one replica, customers cannot be moved during a repair | ☐ |
| C-18 | The route is unique across all services (EC-27) | The gateway cannot choose between two | ☐ |
| C-19 | A memory limit is set (EC-30) | One leak could exhaust the whole server | ☐ |
| C-20 | The image uses an exact version tag, not `latest` (EC-37) | A replacement could start a different version | ☐ |
| C-21 | The service logs to standard output, not to files inside the container (EC-34) | Log files inside containers can fill the disk | ☐ |
| C-22 | No service lists the orchestrator under `depends_on` (EC-29) | Services would be blocked if the orchestrator is down | ☐ |

---

## 4. What the pre-flight check does for you

When the orchestrator first finds a service, or when its setup changes, it runs these checks and shows the results on the dashboard. **Errors** must be fixed: until then the service is only watched, never repaired. **Warnings** should be fixed before going live.

| Rule id | Pre-flight check | Level | Matches |
|---|---|---|---|
| PF-LABEL | A label value is invalid | Error | EC-22 |
| PF-HEALTH-LOGIN | The health URL asks for a login (401 or 403) | Error | C-01 |
| PF-HEALTH-REDIRECT | The health URL redirects | Error | C-02 |
| PF-HEALTH-PATH | The health URL does not exist (404) | Error | EC-23 |
| PF-HEALTH-REFUSED | The health port refuses connections, often a 127.0.0.1 listener | Error | C-04 |
| PF-ROUTE-CLASH | Two services claim the same route | Error | C-18 |
| PF-DEPENDS-ON-ORCHESTRATOR | A service depends on the orchestrator in compose | Error | C-22 |
| PF-HEALTH-SLOW | The health URL takes more than 300 ms | Warning | C-02 |
| PF-SHELL-FORM | The start command uses shell form | Warning | C-09 |
| PF-STATEFUL-IMAGE | The image looks like a database, cache or queue without `stateful` | Warning | C-12 |
| PF-PUBLISHED-PORT | A `ports:` entry is present | Warning | C-15 |
| PF-CONTAINER-NAME | A `container_name:` entry is present | Warning | C-16 |
| PF-SINGLE-REPLICA | Weight 4 or 5 with only one replica | Warning | C-17 |
| PF-NO-MEMORY-LIMIT | No memory limit | Warning | C-19 |
| PF-LATEST-TAG | The image tag is `latest` or missing | Warning | C-20 |

The health checks run once a replica is past its start-up grace. Every rule runs again once a minute, so a fixed problem disappears from the dashboard by itself. The rules are in `orchestrator/src/main/java/com/selfheal/orchestrator/preflight/rules/`.

---

## 5. Go-live tests

Run these on a test server, with the chaos feature switched on there. Switch chaos off in production. `tests/smoke/smoke-test.ps1` runs T-01, T-02, T-03, T-06 and T-07 automatically.

| ID | Test | Expected result | Passed |
|---|---|---|---|
| T-01 | Open the dashboard after `docker compose up` | No pre-flight errors | ☐ |
| T-02 | Kill one replica of each service from the dashboard | Replica marked failed within 1 s, restarted, back in service; one popup and one email | ☐ |
| T-03 | Pause one replica of each web service | Replica marked failed within about 5 s, customers moved to a sibling, replica repaired | ☐ |
| T-04 | Log in as a user, then pause the replica serving that user | The user stays logged in | ☐ |
| T-05 | Deploy a deliberately broken version of one service | No endless restarts; alert names the failing and the previous version | ☐ |
| T-06 | Stop a service with `docker compose stop` | Marked as stopped by operator; not restarted | ☐ |
| T-07 | Call `GET /api/v1/services/{name}` while one replica is paused | HTTP 200; paused replica shows `reachable: false` and empty `data` | ☐ |

---

## 6. Sign-off

| Role | Name | Date | Signature |
|---|---|---|---|
| Service owner | | | |
| Reviewer | | | |
