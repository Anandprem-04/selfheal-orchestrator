# notification-node

A background worker with no web port. Every 2 seconds it sends the notifications queued in the `notifications` table. It only logs them; a real service would call an email or SMS provider at the marked place in `src/worker.js`.

| | |
|---|---|
| Health check | `selfheal.check: "process"`: healthy while it runs; a crash is noticed from Docker's "die" event within a second |
| Settings | `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USER`, `DB_PASSWORD`, `POLL_INTERVAL_MS` (default 2000) |
| Tests | `npm ci` then `npm test` (Node's built-in test runner) |

Rows are claimed with `SELECT ... FOR UPDATE SKIP LOCKED`, so if you run two replicas each notification is still sent once (C-13, EC-20). On SIGTERM it finishes the batch in progress, closes the database and exits with code 0. Because exit code 0 from a process-checked service means "finished", the orchestrator does not restart it after a clean stop.

| File | What it does |
|---|---|
| `package.json`, `package-lock.json` | One library, `pg`, at an exact version. |
| `Dockerfile` | Node 22 Alpine, production install only, runs as the `node` user, exec-form command. |
| `src/worker.js` | The polling loop, logging and clean shutdown. |
| `src/processor.js` | Sends one batch in one transaction; retries failed sends, gives up after 5; masks email addresses in logs. |
| `test/processor.test.js` | Batch sending, retry then FAILED, rollback on database error, masking. |
