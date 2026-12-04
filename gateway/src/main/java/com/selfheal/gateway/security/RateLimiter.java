package com.selfheal.gateway.security;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Limits requests per client IP with a token bucket (security risk SEC-11).
 *
 * <p>Each IP has a bucket that holds up to {@code burst} tokens and refills at
 * {@code perSecond} tokens per second. Every request takes one token. With no token
 * left, the request is refused with HTTP 429.
 */
public final class RateLimiter {

    private static final long IDLE_BUCKET_MILLIS = 5 * 60 * 1000L;

    private final double perSecond;
    private final double burst;
    private final LongSupplier clock;
    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();

    public RateLimiter(int perSecond, int burst, LongSupplier clock) {
        this.perSecond = perSecond;
        this.burst = Math.max(burst, perSecond);
        this.clock = clock;
    }

    /** True when the request may go ahead. */
    public boolean tryAcquire(String clientIp) {
        long now = clock.getAsLong();
        Bucket bucket = buckets.computeIfAbsent(clientIp, ip -> new Bucket(burst, now));
        synchronized (bucket) {
            double elapsedSeconds = Math.max(0, now - bucket.lastRefill) / 1000.0;
            bucket.tokens = Math.min(burst, bucket.tokens + elapsedSeconds * perSecond);
            bucket.lastRefill = now;
            bucket.lastUsed = now;
            if (bucket.tokens >= 1.0) {
                bucket.tokens -= 1.0;
                return true;
            }
            return false;
        }
    }

    /** Removes buckets of clients that have been quiet for five minutes, so memory stays small. */
    public int removeIdleBuckets() {
        long now = clock.getAsLong();
        int before = buckets.size();
        buckets.entrySet().removeIf(e -> now - e.getValue().lastUsed > IDLE_BUCKET_MILLIS);
        return before - buckets.size();
    }

    public int trackedClients() {
        return buckets.size();
    }

    private static final class Bucket {
        double tokens;
        long lastRefill;
        long lastUsed;

        Bucket(double tokens, long now) {
            this.tokens = tokens;
            this.lastRefill = now;
            this.lastUsed = now;
        }
    }
}
