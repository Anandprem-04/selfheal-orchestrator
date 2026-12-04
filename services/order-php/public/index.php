<?php
/**
 * order-php: places and reads orders. Every request except health.php comes here
 * (see docker/apache-site.conf).
 *
 * POST /api/orders        {"items":[{"product_id":1,"quantity":2}], "request_key":"optional-unique-key"}
 * GET  /api/orders        the logged-in customer's orders
 * GET  /api/orders/{id}   one order
 * POST /fault/{mode}      demo fault injection (see src/Fault.php)
 *
 * Every call needs "Authorization: Bearer <token>" from auth-java, except /fault.
 */
declare(strict_types=1);

require __DIR__ . '/../src/Http.php';
require __DIR__ . '/../src/Jwt.php';
require __DIR__ . '/../src/Db.php';
require __DIR__ . '/../src/Fault.php';
require __DIR__ . '/../src/OrderService.php';

use Shop\Db;
use Shop\Fault;
use Shop\Http;
use Shop\Jwt;
use Shop\OrderService;

$method = $_SERVER['REQUEST_METHOD'] ?? 'GET';
$path = parse_url($_SERVER['REQUEST_URI'] ?? '/', PHP_URL_PATH) ?: '/';

if (preg_match('#^/fault/([a-z]+)$#', $path, $m) && $method === 'POST') {
    Fault::handle($m[1]);
    return;
}
if (!Fault::apply(false)) {
    Http::json(500, ['error' => 'fault injection: error mode']);
    return;
}

try {
    $userId = (new Jwt((string) getenv('AUTH_TOKEN_SECRET')))->userId(Http::header('Authorization'));
    if ($userId === null) {
        Http::json(401, ['error' => 'missing, wrong or expired token']);
        return;
    }
    $orders = new OrderService(Db::connect());
    $servedBy = gethostname() ?: 'unknown';

    if ($path === '/api/orders' && $method === 'POST') {
        $body = Http::body();
        $lines = OrderService::validate($body);
        [$status, $answer] = $orders->place($userId, $lines, $body['request_key'] ?? null, $servedBy);
        Http::json($status, $answer);
    } elseif ($path === '/api/orders' && $method === 'GET') {
        Http::json(200, ['orders' => $orders->listFor($userId), 'served_by' => $servedBy]);
    } elseif (preg_match('#^/api/orders/(\d+)$#', $path, $m) && $method === 'GET') {
        $order = $orders->find($userId, (int) $m[1]);
        $order === null ? Http::json(404, ['error' => 'order not found']) : Http::json(200, $order + ['served_by' => $servedBy]);
    } else {
        Http::json(404, ['error' => 'not found']);
    }
} catch (InvalidArgumentException $e) {
    Http::json(400, ['error' => $e->getMessage()]);
} catch (PDOException $e) {
    error_log('order-php database error: ' . $e->getMessage());
    Http::json(503, ['error' => 'orders temporarily unavailable']);
}
