# auth-java

Logs customers in and hands out signed tokens. A plain Spring Boot service: it knows nothing about the orchestrator.

| | |
|---|---|
| Endpoints | `POST /api/auth/login` `{"username","password"}` gives `{"token","expires_in","user"}`; `GET /api/auth/me` with `Authorization: Bearer <token>` |
| Health URL | `/actuator/health/liveness` (Spring Boot Actuator; checks only this process, never the database) |
| Port | 8080 |
| Settings | `DB_URL`, `DB_USER`, `DB_PASSWORD`, `AUTH_TOKEN_SECRET` (32+ characters), `FAULT_INJECTION`, `FAULT_TOKEN` |
| Demo users | `priya`, `rahul`, `staff`, all with password `Demo@123` (from `database/postgres/shop/02_seed.sql`) |
| Build and test | `..\..\mvnw.cmd -f services\auth-java\pom.xml verify` |

| File | What it does |
|---|---|
| `pom.xml` | Spring Boot web, JDBC and Actuator, PostgreSQL driver, and only the BCrypt part of Spring Security. |
| `Dockerfile` | Builds with Maven in Docker; runs as a non-root user with an exec-form start command, so it receives Docker's stop signal. |
| `src/main/resources/application.yml` | Port, `0.0.0.0` listening, graceful shutdown, database pool that starts even if the database is late, liveness probe, token and fault settings. |
| `src/main/java/.../AuthApplication.java` | Starts the service. |
| `src/main/java/.../AuthController.java` | Login (BCrypt check against the `users` table) and "who am I". Answers include `served_by`, the replica's host name, so demos can show which replica answered. |
| `src/main/java/.../TokenService.java` | Creates and checks HS256 JWTs. Sessions live in the token, not in memory (EC-17). |
| `src/main/java/.../fault/FaultInjection.java` | Demo fault injection (see `../README.md`). |
| `src/test/java/.../TokenServiceTest.java` | Valid, tampered and expired tokens; short secrets refused; reading the Bearer header. |
