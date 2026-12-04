# Databases

There are two PostgreSQL 16 databases, in two containers, and they never mix (architecture Part 5.1).

| | shop-db | records-db |
|---|---|---|
| Holds | The demo shop's business data | Everything the orchestrator remembers |
| Used by | auth, catalogue, orders, payment, notification | orchestrator only |
| Network | app | control |
| Schema file | `database/postgres/shop/01_schema.sql` + `02_seed.sql` | `database/postgres/records/01_schema.sql` |
| Volume | `selfheal_shopdata` | `selfheal_recordsdata` |
| User / database | shop / shop | selfheal / selfheal |
| Password | `SHOP_DB_PASSWORD` in `.env` | `RECORDS_DB_PASSWORD` in `.env` |
| Watched by the orchestrator | Yes, stateful: restart only, never replace | No (Docker restarts it) |

The schema files run only the first time a container starts with an empty volume. All times are stored as `TIMESTAMPTZ` in UTC. Money is stored in paise as `BIGINT`, so there are no rounding errors.

## 1. shop-db tables

| Table | One row is | Key points |
|---|---|---|
| `users` | A customer or staff member | `username` and `email` unique; `password_hash` is BCrypt |
| `products` | A product | `sku` unique; `price_paise > 0`; `stock >= 0` |
| `orders` | One order | `status` PENDING, PAID or CANCELLED; `request_key` unique so a repeated "place order" creates one order |
| `order_items` | One line of an order | One row per product per order |
| `payments` | One payment attempt | `idempotency_key` unique (EC-21); a partial unique index allows only one SUCCEEDED payment per order; `served_by` shows which replica took it |
| `notifications` | One message to send | An outbox: written by orders and payment, sent by notification; `status` PENDING, SENT or FAILED |

## 2. records-db tables

| Table | One row is | Written by | Kept for |
|---|---|---|---|
| `decisions` | One repair decision: replica, failure type and reason, every option with its cost parts (JSON), the chosen action and cost, the outcome and the recovery time | `RecoveryExecutor` | 90 days |
| `action_journal` | One repair step, written as STARTED before it runs and marked DONE or FAILED after | `ActionJournal` | 30 days |
| `estimates` | Learned T (seconds) and p (success chance) for one service and action | `EstimateStore` | always |
| `restarts` | One restart or replace | `RecoveryExecutor` | 30 days |
| `alerts` | One alert on one channel (DASHBOARD or EMAIL) with its status | `AlertService` | 90 days |
| `minute_summary` | One replica's minute: final state, checks, failed checks, average and maximum response time, requests, errors, CPU, memory | `Engine` | 14 days |
| `preflight_results` | One configuration problem of one service; `fixed_at` set when it disappears | `Engine` | open ones always; fixed ones 30 days |
| `deployments` | One image change of a service, with old and new image and outcome | `Engine` | 90 days |
| `audit` | One login, failed login, lock-out, chaos test, brake resume or retry, with who and from where | security handlers, operator actions | 365 days |
| `captured_logs` | The last 50 masked log lines of a failed replica (only with `selfheal.logs.capture`) | `LogCapture` | 14 days |

Old rows are deleted every 6 hours by the retention job. Retention periods are settings (`selfheal.records.*-days`).

**Useful queries for the research data:**

```sql
-- Recovery time per action, last 7 days
SELECT chosen_action, count(*), round(avg(recovery_ms)/1000.0, 1) AS avg_s,
       round(percentile_cont(0.95) WITHIN GROUP (ORDER BY recovery_ms)/1000.0, 1) AS p95_s
FROM decisions WHERE outcome = 'SUCCEEDED' AND decided_at > now() - interval '7 days'
GROUP BY chosen_action;

-- Every option considered for the last 5 decisions
SELECT d.slot, o->>'action' AS action, o->>'total' AS cost, o->>'possible' AS possible
FROM (SELECT replica_slot AS slot, options FROM decisions ORDER BY decided_at DESC LIMIT 5) d,
     jsonb_array_elements(d.options) o;

-- Availability per service per day, from minute summaries
SELECT service, date_trunc('day', minute) AS day,
       round(100.0 * avg(CASE WHEN state = 'healthy' THEN 1 ELSE 0 END), 2) AS healthy_pct
FROM minute_summary GROUP BY 1, 2 ORDER BY 1, 2;
```

## 3. Connecting

From the command line, while the system runs:

```powershell
docker compose exec records-db psql -U selfheal -d selfheal
docker compose exec shop-db psql -U shop -d shop
```

With a graphical tool (DBeaver, pgAdmin): start with the development file, which opens both databases on this computer only, then connect to `localhost:5432` (shop) and `localhost:5433` (records) with the passwords from `.env`.

```powershell
docker compose -f docker-compose.yml -f docker-compose.dev.yml up -d
```

## 4. Backup, restore, reset

```powershell
# Backup
docker compose exec -T records-db pg_dump -U selfheal -d selfheal > records-backup.sql
docker compose exec -T shop-db pg_dump -U shop -d shop > shop-backup.sql

# Restore into a fresh database
docker compose exec -T records-db psql -U selfheal -d selfheal < records-backup.sql

# Reset both databases to their first-start state (deletes all data)
docker compose down -v
docker compose up -d
```

If you created a new `.env` with `setup.ps1 -Force`, the passwords changed but the old databases still expect the old ones. Reset the databases with `docker compose down -v`.
