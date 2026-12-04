<?php
/**
 * The health URL the orchestrator calls on every replica every 2 seconds.
 * It checks only that PHP and Apache answer. It does NOT open a database connection:
 * a slow database must not make every service look broken (health contract rule 4).
 */
declare(strict_types=1);

require __DIR__ . '/../src/Http.php';
require __DIR__ . '/../src/Fault.php';

Shop\Fault::apply(true);
Shop\Http::json(200, ['status' => 'UP', 'version' => getenv('APP_VERSION') ?: '1.0.0']);
