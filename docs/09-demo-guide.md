# Demo guide: showing self-healing with live customer traffic

This guide is a script for showing the system to someone (a review, a viva, a video). Fake customers use the shop all the time, you break replicas on purpose, and everyone can watch the orchestrator notice, decide, repair, and report, while the customers' requests show what an outage costs.

Everything here runs on your own computer. Nothing is sent outside.

## 1. Before you start

1. The system is running and the dashboard shows all 10 replicas healthy (`docker compose up -d`, then http://localhost:9090).
2. `.env` has `CHAOS_ENABLED=true` and `FAULT_INJECTION=true`. These are the defaults that `scripts\setup.ps1` writes.
3. Close IntelliJ and other heavy programs, so the demo is not slowed down.

Open three windows side by side:

| Window | Open | Shows |
|---|---|---|
| Browser tab 1 | http://localhost:9090, logged in as admin | Replica states, decisions with their costs, alerts, chaos buttons |
| PowerShell | `powershell -ExecutionPolicy Bypass -File tests\traffic\simulate-traffic.ps1` | One line per second: what customers experience |
| Browser tab 2 | http://localhost:8025 (Mailpit) | The alert emails |

## 2. The traffic simulator

`tests\traffic\simulate-traffic.ps1` behaves like two shoppers (priya and rahul): it lists products, opens one product, places orders, pays for them, and logs in, about 5 times a second, all through the gateway on port 8080.

```powershell
powershell -ExecutionPolicy Bypass -File tests\traffic\simulate-traffic.ps1              # until Ctrl+C
powershell -ExecutionPolicy Bypass -File tests\traffic\simulate-traffic.ps1 -Rate 10     # busier
powershell -ExecutionPolicy Bypass -File tests\traffic\simulate-traffic.ps1 -Seconds 300 # five minutes
```

Each line reads like this:

```
20:14:07  sent  5  ok  4  failed  1  rejected  0  avg    38 ms  | catalogue-2:3 orders-1:1
    FAIL GET /api/catalogue/products -> 502 {"error":"no healthy replica for /api/catalogue"}
```

| Part | Meaning |
|---|---|
| ok | Answered normally |
| failed | No answer, a timeout or a 5xx error: what an outage feels like to a customer. Each failure is printed in red underneath |
| rejected | A normal "no" from a working service: out of stock (409), expired token (401), rate limit (429) |
| after the `\|` | Which replicas answered, and how many times. When one replica is broken, its name disappears from the list; when it is repaired, it comes back |

Green lines mean no failures, yellow means rejections only, red means failures. Ctrl+C prints a summary per service (requests, failed, availability %, average and 95th-percentile time) and saves every request in `tests\traffic\results\traffic-<date>-<time>.csv` for the report.

The chaos kinds **error** and **slow** are detected from the gateway's figures, so they are only noticed while there is traffic. Always start the simulator first.

If the shop runs out of stock after a long run (many yellow "rejected" orders), refill it:

```powershell
docker compose exec shop-db psql -U shop -d shop -c "UPDATE products SET stock = 500"
```

## 3. Scenarios

Run them one at a time. Wait until the dashboard is all healthy again before the next one. Press the chaos buttons on the replica's card (or use `POST /api/v1/chaos/<kind>/<replica>`, see `tests/http/requests.http`). Times are typical for this laptop; yours may differ by a few seconds.

| # | Do | What the customers see | What the dashboard shows | Point to make |
|---|---|---|---|---|
| 1 | **crash** `selfheal-catalogue-1` | Usually no failures: the gateway retries the product list on the other replica | Red within 1 s (from Docker's "die" event). Decision table: REROUTE chosen, with the cost of reroute, restart and replace side by side; the replica is then restarted in the background and is healthy again after about 10 to 20 s. Email in Mailpit | Detection by event is instant. Reroute is cheapest because a healthy sibling has room |
| 2 | **freeze** `selfheal-orders-1` | A few red `POST /api/orders` failures for about 5 s: orders are never retried, so no order is placed twice | Failed after 3 missed checks (about 5 s), then restart. The status API keeps answering while the replica is frozen | Hangs are slower to detect than crashes; the system still never duplicates an order |
| 3 | **error** `selfheal-payment-1` | Some payments fail with 500 | Degraded within about 10 s, judged from the gateway's error rate (above 20%) | Detection from real traffic, not only from health checks: the replica's health check still says OK |
| 4 | **slow** `selfheal-catalogue-2` | Average time jumps; some requests time out at the gateway (504) | Degraded (response time above the limit) | Slow is a failure too |
| 5 | **leak** `selfheal-catalogue-1` | A short blip when it dies | Memory climbs on the card, then the replica is killed for memory: "out of memory" alert, restart | Different failure types get the right label in the records |
| 6 | **stop** `selfheal-orders-2` | No change while the other orders replica works | "stopped-by-operator", grey, **not repaired** | No false repairs. Start it again with `docker start selfheal-orders-2` |
| 7 | **crash** four replicas of different services quickly: `catalogue-1`, `orders-1`, `payment-1`, `auth-1` | Failures across the shop | "Repairs are paused" banner: the shared-failure brake. More than a third of the replicas broke within 10 s, which points to a shared cause (database, network, the server) that restarts would not fix | Press **Resume repairs**: the repairs then run. Restarting everything blindly during a shared failure makes it worse |
| 8 | **crash** `selfheal-catalogue-2` three times, waiting for each repair | Short blips | After the third restart within 5 minutes: "needs attention: crash loop", no more restarts | The crash-loop brake stops endless restarts. Press **Retry** on the card when the cause is fixed |

## 4. Showing the numbers

After a few scenarios, the decisions and outcomes are in the records database:

| Where | Shows |
|---|---|
| Dashboard, decisions table | Each repair: failure type, every option with its cost parts, the chosen action, recovery time |
| `GET /api/v1/decisions` and `GET /api/v1/estimates` (in `tests/http/requests.http`) | The same as JSON, and the learned repair times and success rates |
| `docs/06-database.md`, "Useful queries" | SQL for average and 95th-percentile recovery time per action, and availability per service |
| The simulator's CSV | What customers experienced, request by request, to put next to the recovery times |

For the research results, repeat each scenario (for example 30 times), and report the mean and spread of the recovery time and the share of failed customer requests during each repair.
