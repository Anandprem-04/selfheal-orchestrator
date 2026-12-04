# catalogue-python

The product catalogue, written in Python with FastAPI.

| | |
|---|---|
| Endpoints | `GET /api/catalogue/products?q=&limit=`, `GET /api/catalogue/products/{id}` |
| Health URL | `/health`, answers `{"status":"UP","version":"..."}` without touching the database |
| Port | 8000, started with `--host 0.0.0.0` |
| Settings | `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USER`, `DB_PASSWORD`, `APP_VERSION`, `FAULT_INJECTION`, `FAULT_TOKEN` |
| Tests | `pip install -r requirements-dev.txt` then `python -m pytest`; or `scripts\test-all.ps1`, which needs only Docker |

| File | What it does |
|---|---|
| `requirements.txt` | Exact versions of FastAPI, Uvicorn, psycopg and its pool. |
| `requirements-dev.txt` | Adds pytest and httpx for the tests. |
| `Dockerfile` | Python 3.12 slim, non-root user, exec-form `uvicorn` command with a 10 s graceful shutdown. |
| `app/main.py` | The endpoints, the health URL, and the middleware that applies fault modes. A database error answers 503 instead of crashing. |
| `app/repository.py` | Product queries through a connection pool that keeps retrying in the background, so the service starts even when the database is late (C-07). |
| `app/faults.py` | Demo fault injection, including `leak`, which grows memory until the container is killed for memory: a real out-of-memory test for the orchestrator. |
| `tests/test_main.py` | Health without a database, listing and search, 404, database down gives 503, fault token rules, error mode. Uses a fake repository. |
| `pytest.ini` | Tells pytest where the tests are. |

In `docker-compose.yml` this service has `selfheal.logs.capture: "true"`: when a replica fails, its last 50 log lines are saved with the decision, masked.
