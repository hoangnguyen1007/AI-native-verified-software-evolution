package com.evolution.backend.auth;

import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Thread-safe sliding-window rate limiter for authentication routes (IP and account keys).
 */
public final class AuthRateLimiter {

    public static final long DEFAULT_WINDOW_MILLIS = 60_000L;
    public static final int DEFAULT_IP_MAX_ATTEMPTS = 20;
    public static final int DEFAULT_ACCOUNT_MAX_ATTEMPTS = 10;
    private static final int MAX_TRACKED_BUCKETS = 10_000;

    public record Decision(boolean allowed, int limit, int remaining, long retryAfterSeconds) {
    }

    private final long windowMillis;
    private final int ipMaxAttempts;
    private final int accountMaxAttempts;
    private final LongSupplier clockMillis;
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    public AuthRateLimiter() {
        this(windowMillisFromEnvironment(), ipMaxAttemptsFromEnvironment(),
                accountMaxAttemptsFromEnvironment(), System::currentTimeMillis);
    }

    public AuthRateLimiter(long windowMillis, int ipMaxAttempts, int accountMaxAttempts,
            LongSupplier clockMillis) {
        if (windowMillis < 1_000L || windowMillis > 3_600_000L) {
            throw new IllegalArgumentException("windowMillis must be within [1000, 3600000]");
        }
        if (ipMaxAttempts < 1 || ipMaxAttempts > 10_000) {
            throw new IllegalArgumentException("ipMaxAttempts must be within [1, 10000]");
        }
        if (accountMaxAttempts < 1 || accountMaxAttempts > 10_000) {
            throw new IllegalArgumentException("accountMaxAttempts must be within [1, 10000]");
        }
        this.windowMillis = windowMillis;
        this.ipMaxAttempts = ipMaxAttempts;
        this.accountMaxAttempts = accountMaxAttempts;
        this.clockMillis = Objects.requireNonNull(clockMillis, "clockMillis");
    }

    public static AuthRateLimiter fromEnvironment() {
        return new AuthRateLimiter();
    }

    public Decision checkIp(String ipAddress) {
        String key = "ip:" + normalizeKey(ipAddress, "unknown");
        return check(key, ipMaxAttempts);
    }

    public Decision checkAccount(String rawIdentifier) {
        String normalized = normalizeKey(rawIdentifier, "anonymous");
        return check("acct:" + normalized, accountMaxAttempts);
    }

    public long windowMillis() {
        return windowMillis;
    }

    public int ipMaxAttempts() {
        return ipMaxAttempts;
    }

    public int accountMaxAttempts() {
        return accountMaxAttempts;
    }

    private Decision check(String key, int maxAttempts) {
        long now = clockMillis.getAsLong();
        if (buckets.size() >= MAX_TRACKED_BUCKETS) {
            evictStaleBuckets(now);
        }
        Bucket bucket = buckets.computeIfAbsent(key, ignored -> new Bucket());
        return bucket.tryAcquire(now, windowMillis, maxAttempts);
    }

    private void evictStaleBuckets(long now) {
        long cutoff = now - windowMillis;
        Iterator<Map.Entry<String, Bucket>> it = buckets.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Bucket> entry = it.next();
            if (entry.getValue().isExpired(cutoff)) {
                it.remove();
            }
        }
        if (buckets.size() >= MAX_TRACKED_BUCKETS) {
            Iterator<Map.Entry<String, Bucket>> trimIt = buckets.entrySet().iterator();
            int toDrop = buckets.size() - (MAX_TRACKED_BUCKETS * 3 / 4);
            while (trimIt.hasNext() && toDrop > 0) {
                trimIt.next();
                trimIt.remove();
                toDrop--;
            }
        }
    }

    private static String normalizeKey(String raw, String fallback) {
        if (raw == null) {
            return fallback;
        }
        String trimmed = raw.strip().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty()) {
            return fallback;
        }
        return trimmed.length() > 256 ? trimmed.substring(0, 256) : trimmed;
    }

    private static long windowMillisFromEnvironment() {
        return parseLongSetting("evo.auth.rateLimitWindowMs", "EVO_AUTH_RATE_LIMIT_WINDOW_MS",
                DEFAULT_WINDOW_MILLIS, 1_000L, 3_600_000L);
    }

    private static int ipMaxAttemptsFromEnvironment() {
        return parseIntSetting("evo.auth.rateLimitIpMax", "EVO_AUTH_RATE_LIMIT_IP_MAX",
                DEFAULT_IP_MAX_ATTEMPTS, 1, 10_000);
    }

    private static int accountMaxAttemptsFromEnvironment() {
        return parseIntSetting("evo.auth.rateLimitAccountMax", "EVO_AUTH_RATE_LIMIT_ACCOUNT_MAX",
                DEFAULT_ACCOUNT_MAX_ATTEMPTS, 1, 10_000);
    }

    private static int parseIntSetting(String sysProp, String envVar, int defaultVal, int min, int max) {
        String raw = System.getProperty(sysProp);
        if (raw == null || raw.isBlank()) {
            raw = System.getenv(envVar);
        }
        if (raw == null || raw.isBlank()) {
            return defaultVal;
        }
        try {
            int parsed = Integer.parseInt(raw.strip());
            return Math.max(min, Math.min(max, parsed));
        } catch (NumberFormatException ignored) {
            return defaultVal;
        }
    }

    private static long parseLongSetting(String sysProp, String envVar, long defaultVal, long min, long max) {
        String raw = System.getProperty(sysProp);
        if (raw == null || raw.isBlank()) {
            raw = System.getenv(envVar);
        }
        if (raw == null || raw.isBlank()) {
            return defaultVal;
        }
        try {
            long parsed = Long.parseLong(raw.strip());
            return Math.max(min, Math.min(max, parsed));
        } catch (NumberFormatException ignored) {
            return defaultVal;
        }
    }

    private static final class Bucket {
        private final ArrayDeque<Long> timestamps = new ArrayDeque<>();
        private long lastSeenMillis;

        synchronized Decision tryAcquire(long now, long windowMillis, int limit) {
            long cutoff = now - windowMillis;
            while (!timestamps.isEmpty() && timestamps.peekFirst() <= cutoff) {
                timestamps.removeFirst();
            }
            lastSeenMillis = now;
            if (timestamps.size() >= limit) {
                long oldest = timestamps.peekFirst();
                long waitMillis = Math.max(1L, (oldest + windowMillis) - now);
                long retryAfterSeconds = Math.max(1L, (waitMillis + 999L) / 1000L);
                return new Decision(false, limit, 0, retryAfterSeconds);
            }
            timestamps.addLast(now);
            int remaining = Math.max(0, limit - timestamps.size());
            return new Decision(true, limit, remaining, 0L);
        }

        synchronized boolean isExpired(long cutoff) {
            while (!timestamps.isEmpty() && timestamps.peekFirst() <= cutoff) {
                timestamps.removeFirst();
            }
            return timestamps.isEmpty() && lastSeenMillis <= cutoff;
        }
    }
}
