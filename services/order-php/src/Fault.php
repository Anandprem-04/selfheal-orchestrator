<?php
declare(strict_types=1);

namespace Shop;

/**
 * DEMO ONLY: lets the orchestrator's chaos tests make this replica misbehave.
 * PHP runs each request separately, so the mode is kept in a small file that every
 * worker process of this container reads. Modes: error, slow, hang, reset
 * (leak is not supported in PHP). Never copy this into a real service.
 */
final class Fault
{
    private const FILE = '/tmp/selfheal-fault-mode';
    private const MODES = ['error', 'slow', 'hang', 'reset'];

    public static function mode(): string
    {
        return is_file(self::FILE) ? trim((string) file_get_contents(self::FILE)) : 'none';
    }

    /** Applies the current mode; returns false when the request must answer 500. */
    public static function apply(bool $isHealth): bool
    {
        $mode = self::mode();
        if ($mode === 'hang') {
            sleep(300);
        } elseif ($mode === 'slow' && !$isHealth) {
            usleep(2500000);
        } elseif ($mode === 'error' && !$isHealth) {
            return false;
        }
        return true;
    }

    public static function handle(string $mode): void
    {
        $token = (string) (getenv('FAULT_TOKEN') ?: '');
        $presented = Http::header('X-Fault-Token');
        if (getenv('FAULT_INJECTION') !== 'true' || $token === '' || $presented === null || !hash_equals($token, $presented)) {
            Http::json(403, ['error' => 'fault injection is disabled or the token is wrong']);
            return;
        }
        if (!in_array($mode, self::MODES, true)) {
            Http::json(400, ['error' => 'unknown or unsupported mode (PHP supports error, slow, hang, reset)']);
            return;
        }
        if ($mode === 'reset') {
            @unlink(self::FILE);
        } else {
            file_put_contents(self::FILE, $mode);
        }
        Http::json(200, ['fault' => $mode]);
    }
}
