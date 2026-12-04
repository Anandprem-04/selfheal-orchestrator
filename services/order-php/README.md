# order-php

Places and reads orders, written in PHP 8.3 running under Apache.

| | |
|---|---|
| Endpoints | `POST /api/orders` `{"items":[{"product_id":1,"quantity":2}],"request_key":"optional"}`; `GET /api/orders`; `GET /api/orders/{id}`. All need `Authorization: Bearer <token>`. |
| Health URL | `/health.php`, answers `{"status":"UP","version":"..."}` and never opens a database connection |
| Port | 80 |
| Settings | `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USER`, `DB_PASSWORD`, `AUTH_TOKEN_SECRET`, `APP_VERSION`, `FAULT_INJECTION`, `FAULT_TOKEN` |
| Tests | `php tests/run_tests.php` (no Composer, no PHPUnit needed) |

Placing an order is one transaction: product rows are locked in id order (so two orders never deadlock), stock is checked and reduced, the order and its lines are written, and a notification is queued. A repeated `request_key` returns the first order instead of creating a second one.

| File | What it does |
|---|---|
| `Dockerfile` | `php:8.3-apache` with the PostgreSQL driver and URL rewriting; Apache stops gracefully on SIGWINCH. |
| `docker/apache-site.conf` | Sends every request except `/health.php` to `index.php`; logs to standard output. |
| `docker/php.ini` | Hides the PHP version, logs errors instead of showing them. |
| `public/index.php` | The router: fault endpoint, token check, then the order endpoints. Database errors answer 503. |
| `public/health.php` | The health URL. |
| `src/Http.php` | JSON answers, request body, headers. |
| `src/Jwt.php` | Checks tokens issued by auth-java. |
| `src/Db.php` | Opens the database, trying up to 3 times (C-07). |
| `src/OrderService.php` | Validates order requests, places orders, reads them. |
| `src/Fault.php` | Demo fault injection. PHP handles each request in a separate process, so the mode is kept in a small file in `/tmp`. |
| `tests/run_tests.php` | Token checks (including a token in auth-java's exact format) and order validation. |
