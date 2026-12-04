# Troubleshooting

Start with `docker compose ps -a` (what is running) and `docker compose logs --tail 100 orchestrator` (what the orchestrator thinks).

| What you see | Likely cause | What to do |
|---|---|---|
| `error during connect ... cannot find the file specified` | Docker Desktop is not open | Open Docker Desktop, wait for "Engine running". Switch on "Start Docker Desktop when you sign in". |
| `docker context show` prints `default` | Wrong Docker context | `docker context use desktop-linux` |
| `required variable ... is missing a value` when starting | No `.env`, or a line is missing | Run `scripts\setup.ps1`; compare with `.env.example`. |
| `Bind for 0.0.0.0:8080 failed: port is already allocated` | Another program uses the port (for example Tomcat, if started) | Stop it (`Get-NetTCPConnection -LocalPort 8080` shows the process), or set `GATEWAY_PORT=8088` in `.env`. Same for 9090 and 8025. |
| Orchestrator stops at start: `DASHBOARD_ADMIN_PASSWORD must be set` or `CONTROL_TOKEN must be set` | Secrets missing or too short | Run `scripts\setup.ps1 -Force`, then `docker compose down -v` and start again. |
| Gateway stops at start: `CONTROL_TOKEN must be set` | Same | Same. |
| `password authentication failed` in a service or the orchestrator | `.env` was recreated after the databases were made | `docker compose down -v`, then `docker compose up -d`. |
| The build fails downloading from Maven Central or Docker Hub | No internet, or a company proxy | Try again on another network; Docker Desktop > Settings > Resources > Proxies for a proxy. |
| http://localhost:9090 shows "Whitelabel Error Page ... status=404" for every page | Version 1.0.0 only: Docker Desktop delivers the dashboard port through the app network and the app-network guard refused it | Update to 1.0.1 or newer and rebuild: `docker compose up -d --build orchestrator gateway`. As a stopgap, add `security:` / `reject-app-network: false` under `selfheal:` in `config/orchestrator.yml` and `docker compose restart orchestrator`. |
| Dashboard shows "Warming up" for more than a minute | The orchestrator cannot reach Docker | `docker compose logs socket-proxy orchestrator`; check that socket-proxy is running. |
| A service stays "starting" and then becomes "needs attention: never passed a health check" | Wrong health port or path, the service listens on 127.0.0.1, or it starts slower than its grace | Look at the pre-flight findings on the dashboard. `POST /api/v1/services/<name>/check` (in `tests/http/requests.http`) shows each replica's exact check error. Read the service's log with `docker compose logs <service>`. Raise `selfheal.startup.grace` if it is only slow to start. |
| A service shows "observe-only" | A label value is wrong, or a pre-flight error | The service card on the dashboard lists the problem. Fix the label in `docker-compose.yml`, then `docker compose up -d <service>`. |
| "Repairs are paused" banner | The shared-failure brake: many replicas broke at once | Find the shared cause (often shop-db or Docker itself). Repairs resume on their own after 60 s of calm, or press "Resume repairs". |
| A replica shows "needs attention: crash loop" | It was restarted 3 times in 5 minutes | Read its log (`docker logs selfheal-<service>-1`). When fixed, press "Retry" on the dashboard. |
| A replica stays "stopped-by-operator" | It was stopped on purpose (`docker stop`, chaos "stop", Docker Desktop's stop button) | Start it: `docker start selfheal-<service>-<n>`. The orchestrator never restarts what a person stopped. |
| After a computer restart, the demo services are not running | They use `restart: "no"` (one healer per container) | `docker compose up -d` |
| No emails in Mailpit | Email off, or the orchestrator cannot reach Mailpit | Check `ALERT_EMAIL_ENABLED=true`; emails are grouped and sent within 10 to 60 s. `docker compose logs orchestrator` shows "Email ... not sent" with the reason. |
| Gmail emails not arriving | App password or 2-step verification missing | Use an app password, not your normal password; `SMTP_AUTH=true`, `SMTP_STARTTLS=true`, port 587. |
| Chaos buttons missing | `CHAOS_ENABLED` is false, or you are logged in as viewer | Set it in `.env`, `docker compose up -d orchestrator`. |
| Chaos "error" or "slow" answers "service refused the fault: HTTP 403" | `FAULT_INJECTION=false`, or the services were started before `.env` had `FAULT_TOKEN` | Set it, then `docker compose up -d` to recreate the services. |
| Login page says "locked" | 5 wrong passwords from this computer | Wait 15 minutes, or `docker compose restart orchestrator` (the lock is kept in memory). |
| `.\mvnw.cmd` fails with "JAVA_HOME is not set" warnings or the wrong Java | JAVA_HOME points elsewhere | `$env:JAVA_HOME = "C:\Program Files\Java\jdk-17"` in that PowerShell window. |
| A script says "running scripts is disabled on this system" | PowerShell execution policy | Run it as `powershell -ExecutionPolicy Bypass -File <script>`. |
| CI "system" job fails, but everything else passes | A real end-to-end problem, or slow GitHub runner | Open the job; read the smoke test step and the printed logs. Re-run once to rule out slowness. |

Still stuck: open an issue with the output of `docker compose ps -a` and the last 100 log lines of the orchestrator, with secrets removed.
