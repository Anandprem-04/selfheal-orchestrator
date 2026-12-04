# Documentation

| Read | When |
|---|---|
| [01 Getting started on Windows](01-getting-started-windows.md) | First time: install, configure `.env`, start, test |
| [02 Configuration reference](02-configuration-reference.md) | Every setting in `.env`, labels, `config/orchestrator.yml` and the gateway |
| [03 Architecture overview](03-architecture-overview.md) | How the parts fit, the seven rules in the code, differences from architecture v3 |
| [04 Development workflow](04-development-workflow.md) | Branches, pull requests, the CI pipeline, releases, common tasks |
| [05 Testing guide](05-testing-guide.md) | Every test, the smoke test, chaos experiments for research data |
| [06 Databases](06-database.md) | Every table, retention, research queries, backup and reset |
| [07 Troubleshooting](07-troubleshooting.md) | Symptom, cause, fix |
| [08 Service readiness checklist](08-service-readiness-checklist.md) | What a service needs before the orchestrator can look after it |
| [09 Demo guide](09-demo-guide.md) | Fake customer traffic and a step-by-step demo of every failure kind, for reviews and the research results |
| [adr/](adr/) | Why the code differs from the architecture document in four places |

Every module explains each of its files in its own README:

| Module | Guide |
|---|---|
| Orchestrator | [../orchestrator/README.md](../orchestrator/README.md) |
| Gateway | [../gateway/README.md](../gateway/README.md) |
| Demo services | [../services/README.md](../services/README.md), and one README per service |
| Database files | [../database/README.md](../database/README.md) |
| Scripts | [../scripts/README.md](../scripts/README.md) |
| System tests | [../tests/README.md](../tests/README.md) |
