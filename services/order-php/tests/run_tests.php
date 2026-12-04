<?php
/**
 * Small checks for order-php that need no database and no PHPUnit.
 * Run: php tests/run_tests.php      (exit code 0 means every check passed)
 */
declare(strict_types=1);

require __DIR__ . '/../src/Http.php';
require __DIR__ . '/../src/Jwt.php';
require __DIR__ . '/../src/OrderService.php';

use Shop\Jwt;
use Shop\OrderService;

$passed = 0;
$failed = 0;
function check(string $name, bool $ok): void
{
    global $passed, $failed;
    if ($ok) {
        $passed++;
    } else {
        $failed++;
        echo "FAIL: $name\n";
    }
}
function throws(callable $f): bool
{
    try {
        $f();
        return false;
    } catch (InvalidArgumentException) {
        return true;
    }
}

$secret = '0123456789abcdef0123456789abcdef';
$jwt = new Jwt($secret);
$token = $jwt->issue(7, 2000);
check('valid token gives the user id', $jwt->userId('Bearer ' . $token, 1000) === 7);
check('expired token is refused', $jwt->userId('Bearer ' . $token, 3000) === null);
check('tampered token is refused', $jwt->userId('Bearer ' . $token . 'x', 1000) === null);
check('missing header is refused', $jwt->userId(null, 1000) === null);
check('other secret is refused', (new Jwt(str_repeat('z', 32)))->userId('Bearer ' . $token, 1000) === null);

// A token made by auth-java's Java code for the same secret, sub "3", exp 4102444800 (year 2100)
$javaHead = rtrim(strtr(base64_encode('{"alg":"HS256","typ":"JWT"}'), '+/', '-_'), '=');
$javaBody = rtrim(strtr(base64_encode('{"sub":"3","name":"staff","iat":1700000000,"exp":4102444800}'), '+/', '-_'), '=');
$javaSig = rtrim(strtr(base64_encode(hash_hmac('sha256', "$javaHead.$javaBody", $secret, true)), '+/', '-_'), '=');
check('token in auth-java format is accepted', $jwt->userId("Bearer $javaHead.$javaBody.$javaSig", 1000) === 3);

check('valid order lines', OrderService::validate(['items' => [['product_id' => 1, 'quantity' => 2]]]) === [1 => 2]);
check('empty order refused', throws(fn() => OrderService::validate(['items' => []])));
check('quantity 0 refused', throws(fn() => OrderService::validate(['items' => [['product_id' => 1, 'quantity' => 0]]])));
check('text id refused', throws(fn() => OrderService::validate(['items' => [['product_id' => '1', 'quantity' => 1]]])));
check('duplicate product refused', throws(fn() => OrderService::validate(['items' => [
    ['product_id' => 1, 'quantity' => 1], ['product_id' => 1, 'quantity' => 2]]])));
check('long request key refused', throws(fn() => OrderService::validate([
    'items' => [['product_id' => 1, 'quantity' => 1]], 'request_key' => str_repeat('k', 81)])));

echo "order-php checks: $passed passed, $failed failed\n";
exit($failed === 0 ? 0 : 1);
