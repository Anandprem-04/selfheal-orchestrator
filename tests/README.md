# Tests outside the modules

Unit tests live inside each module (see each module's README). This folder holds the tests that look at the whole system.

| Path | What it is | How to run |
|---|---|---|
| `smoke/smoke-test.ps1` | End-to-end check of the running system, with real repairs (crash, freeze, stop on purpose). Saves a JSON result in `smoke/results/`. | `powershell -ExecutionPolicy Bypass -File tests\smoke\smoke-test.ps1` |
| `smoke/smoke-test.sh` | The same for Linux, macOS and the CI pipeline. | `bash tests/smoke/smoke-test.sh` |
| `traffic/simulate-traffic.ps1` | Fake customers: a steady stream of shop requests through the gateway, with a live line per second and a per-request CSV in `traffic/results/`. Use it while breaking replicas, see `docs/09-demo-guide.md`. | `powershell -ExecutionPolicy Bypass -File tests\traffic\simulate-traffic.ps1` |
| `http/requests.http` | Ready-made requests for VS Code's REST Client or IntelliJ, to try every endpoint by hand. | Open the file, click "Send Request" |
| `database/check_records_sql.py` | Runs every SQL statement of the orchestrator's records store against PostgreSQL. | See the top of the file; the CI job "database" runs it |

`docs/05-testing-guide.md` explains what each test covers and how to run chaos experiments for the research results.
