package com.selfheal.gateway;

import java.util.Map;

/**
 * Every gateway setting, read once at start-up from environment variables.
 *
 * <p>All settings have safe defaults except {@code CONTROL_TOKEN}, which must be
 * set (at least 16 characters) because it protects the control port. The full
 * list with explanations is in docs/02-configuration-reference.md.
 *
 * @param publicPort           port customers connect to (PUBLIC_PORT, default 8080)
 * @param controlPort          port the orchestrator talks to (CONTROL_PORT, default 8081)
 * @param controlToken         shared secret for the control port and metrics (CONTROL_TOKEN)
 * @param metricsUrl           where metrics are sent; empty disables reporting (ORCHESTRATOR_METRICS_URL)
 * @param metricsIntervalMs    how often metrics are sent (METRICS_INTERVAL_MS, default 2000)
 * @param connectTimeoutMs     time allowed to open a connection to a replica (CONNECT_TIMEOUT_MS, default 1000)
 * @param requestTimeoutMs     time allowed for a replica to answer (REQUEST_TIMEOUT_MS, default 2000)
 * @param rateLimitPerSecond   requests per second allowed per client IP (RATE_LIMIT_PER_SECOND, default 50)
 * @param rateLimitBurst       short bursts allowed above the rate (RATE_LIMIT_BURST, default 100)
 * @param breakerFailures      failures in a row that open a replica's circuit (CB_FAILURE_THRESHOLD, default 5)
 * @param breakerOpenSeconds   how long an open circuit skips the replica (CB_OPEN_SECONDS, default 30)
 * @param workerThreads        threads serving customer requests (WORKER_THREADS, default 64)
 * @param maxBodyBytes         largest request body accepted (MAX_BODY_BYTES, default 10485760)
 * @param trustForwardedFor    use X-Forwarded-For as the client IP; only behind a trusted proxy (TRUST_FORWARDED_FOR, default false)
 * @param staticRoutes         fixed routes for running without the orchestrator (STATIC_ROUTES, default empty)
 * @param tlsKeystorePath      PKCS12 keystore for HTTPS on the public port; empty means plain HTTP (TLS_KEYSTORE_PATH)
 * @param tlsKeystorePassword  password of that keystore (TLS_KEYSTORE_PASSWORD)
 */
public record GatewayConfig(
        int publicPort,
        int controlPort,
        String controlToken,
        String metricsUrl,
        long metricsIntervalMs,
        long connectTimeoutMs,
        long requestTimeoutMs,
        int rateLimitPerSecond,
        int rateLimitBurst,
        int breakerFailures,
        int breakerOpenSeconds,
        int workerThreads,
        long maxBodyBytes,
        boolean trustForwardedFor,
        String staticRoutes,
        String tlsKeystorePath,
        String tlsKeystorePassword) {

    /** Smallest token length accepted, so a weak token cannot be used by mistake. */
    public static final int MIN_TOKEN_LENGTH = 16;

    public GatewayConfig {
        if (controlToken == null || controlToken.length() < MIN_TOKEN_LENGTH) {
            throw new IllegalArgumentException(
                    "CONTROL_TOKEN must be set and at least " + MIN_TOKEN_LENGTH + " characters long. "
                            + "Run scripts/setup.ps1 (Windows) or scripts/setup.sh to create one in .env");
        }
        requirePort("PUBLIC_PORT", publicPort);
        requirePort("CONTROL_PORT", controlPort);
        if (publicPort != 0 && publicPort == controlPort) {
            throw new IllegalArgumentException("PUBLIC_PORT and CONTROL_PORT must be different");
        }
        requirePositive("METRICS_INTERVAL_MS", metricsIntervalMs);
        requirePositive("CONNECT_TIMEOUT_MS", connectTimeoutMs);
        requirePositive("REQUEST_TIMEOUT_MS", requestTimeoutMs);
        requirePositive("RATE_LIMIT_PER_SECOND", rateLimitPerSecond);
        requirePositive("RATE_LIMIT_BURST", rateLimitBurst);
        requirePositive("CB_FAILURE_THRESHOLD", breakerFailures);
        requirePositive("CB_OPEN_SECONDS", breakerOpenSeconds);
        requirePositive("WORKER_THREADS", workerThreads);
        requirePositive("MAX_BODY_BYTES", maxBodyBytes);
        metricsUrl = metricsUrl == null ? "" : metricsUrl.trim();
        staticRoutes = staticRoutes == null ? "" : staticRoutes.trim();
        tlsKeystorePath = tlsKeystorePath == null ? "" : tlsKeystorePath.trim();
        tlsKeystorePassword = tlsKeystorePassword == null ? "" : tlsKeystorePassword;
    }

    /** Reads the settings from the process environment. */
    public static GatewayConfig fromEnvironment() {
        return fromMap(System.getenv());
    }

    /** Reads the settings from any map, which keeps tests independent of the real environment. */
    public static GatewayConfig fromMap(Map<String, String> env) {
        return new GatewayConfig(
                intOf(env, "PUBLIC_PORT", 8080),
                intOf(env, "CONTROL_PORT", 8081),
                env.getOrDefault("CONTROL_TOKEN", ""),
                env.getOrDefault("ORCHESTRATOR_METRICS_URL", ""),
                longOf(env, "METRICS_INTERVAL_MS", 2000),
                longOf(env, "CONNECT_TIMEOUT_MS", 1000),
                longOf(env, "REQUEST_TIMEOUT_MS", 2000),
                intOf(env, "RATE_LIMIT_PER_SECOND", 50),
                intOf(env, "RATE_LIMIT_BURST", 100),
                intOf(env, "CB_FAILURE_THRESHOLD", 5),
                intOf(env, "CB_OPEN_SECONDS", 30),
                intOf(env, "WORKER_THREADS", 64),
                longOf(env, "MAX_BODY_BYTES", 10L * 1024 * 1024),
                Boolean.parseBoolean(env.getOrDefault("TRUST_FORWARDED_FOR", "false")),
                env.getOrDefault("STATIC_ROUTES", ""),
                env.getOrDefault("TLS_KEYSTORE_PATH", ""),
                env.getOrDefault("TLS_KEYSTORE_PASSWORD", ""));
    }

    public boolean tlsEnabled() {
        return !tlsKeystorePath.isEmpty();
    }

    private static int intOf(Map<String, String> env, String key, int fallback) {
        String value = env.get(key);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key + " must be a whole number, got: " + value);
        }
    }

    private static long longOf(Map<String, String> env, String key, long fallback) {
        String value = env.get(key);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key + " must be a whole number, got: " + value);
        }
    }

    /** Port 0 is allowed and means "any free port"; the tests use it. */
    private static void requirePort(String key, int value) {
        if (value < 0 || value > 65535) {
            throw new IllegalArgumentException(key + " must be between 0 and 65535, got: " + value);
        }
    }

    private static void requirePositive(String key, long value) {
        if (value <= 0) {
            throw new IllegalArgumentException(key + " must be greater than 0, got: " + value);
        }
    }
}
