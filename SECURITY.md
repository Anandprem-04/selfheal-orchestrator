# Security

## Secrets

All secrets are in `.env`, created by `scripts/setup.ps1` with random values. `.env` is in `.gitignore`; never commit it, never paste it into an issue, and keep it readable only by you on a server (`chmod 600 .env`). If a secret leaks, run `scripts/setup.ps1 -Force`, then `docker compose down -v` and `docker compose up -d` (this resets both databases).

## What protects what

| Risk | Protection | Where |
|---|---|---|
| Docker socket gives full control of the server | Only the socket proxy touches it, with a short allow-list; no exec, images, volumes or build | `docker-compose.yml`, socket-proxy |
| Creating a dangerous container | Clones only copy existing labelled containers and refuse privileged, host network, host folders, added capabilities | `ContainerCloner.java` |
| A broken-into service reaches the orchestrator | Separate networks; requests arriving through the app network are refused; tokens on `/internal` | `AppNetworkGuard.java`, `ApiTokenFilter.java` |
| Dashboard password guessed | Random password, 5 tries then 15 minutes locked per user and address, every attempt audited | `SecurityConfig.java`, `LoginAttemptService.java` |
| Script injection through alert or log text | The dashboard writes all data as text, never HTML; strict Content-Security-Policy | `app.js`, `SecurityConfig.java` |
| Internal URLs reachable from the internet | The gateway blocks health, actuator, internal and fault paths | `PublicPathBlocker.java` |
| Request floods | Rate limit per client address at the gateway | `RateLimiter.java` |
| Customer data in captured logs | Capture off by default; masking of emails, card numbers, phone numbers, tokens, passwords; never emailed; 14-day retention | `LogMasker.java` |
| Chaos tests used as an off switch | Off by default; admin only; audited | `ChaosService.java` |
| Orchestrator taken over | Non-root user, read-only file system, no internet-facing port | Dockerfiles, `docker-compose.yml` |

## On a real server

Switch `CHAOS_ENABLED` and `FAULT_INJECTION` off, serve the gateway over HTTPS, do not publish port 9090 (use an SSH tunnel: `ssh -L 9090:127.0.0.1:9090 you@server`), keep images and libraries updated (Dependabot pull requests), and back up records-db.

## Reporting a problem

Report a security problem privately to the project lead, not in a public issue.
