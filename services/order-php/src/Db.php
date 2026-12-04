<?php
declare(strict_types=1);

namespace Shop;

/** Opens the shop database, trying a few times if it is not ready yet (checklist C-07). */
final class Db
{
    public static function connect(): \PDO
    {
        $dsn = sprintf('pgsql:host=%s;port=%s;dbname=%s', getenv('DB_HOST') ?: 'shop-db',
            getenv('DB_PORT') ?: '5432', getenv('DB_NAME') ?: 'shop');
        $last = null;
        for ($attempt = 1; $attempt <= 3; $attempt++) {
            try {
                return new \PDO($dsn, getenv('DB_USER') ?: 'shop', getenv('DB_PASSWORD') ?: '', [
                    \PDO::ATTR_ERRMODE => \PDO::ERRMODE_EXCEPTION,
                    \PDO::ATTR_DEFAULT_FETCH_MODE => \PDO::FETCH_ASSOC,
                    \PDO::ATTR_TIMEOUT => 3,
                ]);
            } catch (\PDOException $e) {
                $last = $e;
                usleep(300000 * $attempt);
            }
        }
        throw $last;
    }
}
