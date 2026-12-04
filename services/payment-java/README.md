# payment-java

Takes a payment for an order, exactly once, even if the customer presses Pay twice or the gateway moves them to another replica in between.

| | |
|---|---|
| Endpoints | `POST /api/payments` `{"order_id": 12}` with headers `Authorization: Bearer <token>` and `Idempotency-Key: <unique text>`; `GET /api/payments/{id}` |
| Health URL | `/health`, answers `{"status":"UP","version":"1.0.0"}`; the version lets the orchestrator notice a new deployment |
| Port | 8080 |
| Settings | `DB_URL`, `DB_USER`, `DB_PASSWORD`, `AUTH_TOKEN_SECRET`, `APP_VERSION`, `FAULT_INJECTION`, `FAULT_TOKEN` |
| Build and test | `..\..\mvnw.cmd -f services\payment-java\pom.xml verify` |

**Paying once (EC-21).** In one transaction the order row is locked (`SELECT ... FOR UPDATE`), then the idempotency key is looked up. A key already used for this order returns the first payment with `"replayed": true` and HTTP 200; a new key inserts the payment, marks the order PAID and queues a notification, with HTTP 201. Because the key is checked after the lock, two replicas handling the same retry at the same moment still charge once. The database also has a unique index on the key and allows only one successful payment per order.

| File | What it does |
|---|---|
| `pom.xml` | Spring Boot web, JDBC and Actuator, PostgreSQL driver. |
| `Dockerfile` | Same pattern as auth-java. |
| `src/main/resources/application.yml` | Port, listening address, graceful shutdown, database pool, token and fault settings. |
| `src/main/java/.../PaymentApplication.java` | Starts the service. |
| `src/main/java/.../PaymentController.java` | The health URL and the payment endpoints described above. |
| `src/main/java/.../TokenVerifier.java` | Checks tokens issued by auth-java. |
| `src/main/java/.../fault/FaultInjection.java` | Demo fault injection. |
| `src/test/java/.../TokenVerifierTest.java` | Valid, expired, tampered and missing tokens. |
