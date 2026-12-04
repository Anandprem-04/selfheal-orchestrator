<?php
declare(strict_types=1);

namespace Shop;

/**
 * Checks tokens issued by auth-java (JWT, HS256, shared AUTH_TOKEN_SECRET).
 * Every replica can check any token, so no replica keeps sessions in memory (EC-17).
 */
final class Jwt
{
    public function __construct(private string $secret)
    {
        if (strlen($secret) < 32) {
            throw new \RuntimeException('AUTH_TOKEN_SECRET must be at least 32 characters');
        }
    }

    /** The user id from "Bearer <token>", or null when missing, wrong or expired. */
    public function userId(?string $authorization, ?int $now = null): ?int
    {
        if ($authorization === null || !str_starts_with($authorization, 'Bearer ')) {
            return null;
        }
        $parts = explode('.', trim(substr($authorization, 7)));
        if (count($parts) !== 3) {
            return null;
        }
        $expected = self::base64url(hash_hmac('sha256', $parts[0] . '.' . $parts[1], $this->secret, true));
        if (!hash_equals($expected, $parts[2])) {
            return null;
        }
        $claims = json_decode(self::unbase64url($parts[1]), true);
        if (!is_array($claims) || !isset($claims['exp'], $claims['sub']) || (int) $claims['exp'] < ($now ?? time())) {
            return null;
        }
        return (int) $claims['sub'];
    }

    /** Makes a token; used by the tests only (auth-java issues the real ones). */
    public function issue(int $userId, int $expiresAt): string
    {
        $head = self::base64url('{"alg":"HS256","typ":"JWT"}');
        $body = self::base64url((string) json_encode(['sub' => (string) $userId, 'exp' => $expiresAt]));
        return $head . '.' . $body . '.' . self::base64url(hash_hmac('sha256', $head . '.' . $body, $this->secret, true));
    }

    private static function base64url(string $data): string
    {
        return rtrim(strtr(base64_encode($data), '+/', '-_'), '=');
    }

    private static function unbase64url(string $data): string
    {
        return (string) base64_decode(strtr($data, '-_', '+/') . str_repeat('=', (4 - strlen($data) % 4) % 4));
    }
}
