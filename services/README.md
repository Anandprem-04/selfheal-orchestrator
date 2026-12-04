# Demo business services

These five small services stand in for a client's real business code. They form a tiny shop: customers log in, browse products, order and pay, and a worker sends the notifications. They exist to show that the orchestrator works with any language and needs no change in the services: each one only meets the health contract and carries labels in `docker-compose.yml`.

| Folder | Compose service | Language | Health check | Route | Replicas | Shows |
|---|---|---|---|---|---|---|
| `auth-java/` | auth | Java 17, Spring Boot | http `/actuator/health/liveness` on 8080 | `/api/auth` | 2 | A standard Spring Boot service using Actuator |
| `catalogue-python/` | catalogue | Python 3.12, FastAPI | http `/health` on 8000 | `/api/catalogue` | 2 | A Python service; masked log capture is switched on |
| `order-php/` | orders | PHP 8.3, Apache | http `/health.php` on 80 | `/api/orders` | 2 | A PHP service where each request is a separate process |
| `payment-java/` | payment | Java 17, Spring Boot | http `/health` on 8080, with version | `/api/payments` | 2 | Paying once with an idempotency key; version in the health answer |
| `notification-node/` | notification | Node.js 22 | process (no web port) | none | 1 | A background worker |

The shared database `shop-db` (PostgreSQL, schema in `../database/postgres/shop/`) is also watched, as a stateful service: it is only ever restarted, never replaced.

**How they fit together.** auth-java issues a signed token (JWT, HS256). order-php and payment-java check that token themselves with the shared `AUTH_TOKEN_SECRET`, so no replica keeps sessions in memory and customers stay logged in when they are moved to another replica (EC-17). order-php and payment-java write a row to the `notifications` table; notification-node sends it.

**Fault injection, for demos only.** Every web service has `POST /fault/{mode}`, usable only with `FAULT_INJECTION=true` and the `X-Fault-Token` header, and blocked at the gateway. Modes: `error` (business requests answer 500), `slow` (business requests wait 2.5 s), `hang` (every request waits 5 minutes), `leak` (memory grows until the container is killed; not in PHP), `reset`. The orchestrator's chaos buttons use it. **Never copy the fault code into a real service.**

Each folder has its own README listing every file.
