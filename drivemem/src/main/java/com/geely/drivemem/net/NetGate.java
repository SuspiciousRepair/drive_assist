package com.geely.drivemem.net;

/**
 * Pure-JVM shared connectivity and exponential backoff gate for network uploaders
 * (MQTT, ABRP, OTA checks, and future DriveSync v1 batches).
 */
public final class NetGate {
    private final long baseBackoffMs;
    private final long maxBackoffMs;

    private int failures;
    private long nextAllowedMs;

    public NetGate(long baseBackoffMs, long maxBackoffMs) {
        this.baseBackoffMs = Math.max(1_000L, baseBackoffMs);
        this.maxBackoffMs = Math.max(this.baseBackoffMs, maxBackoffMs);
    }

    public synchronized boolean canAttempt(long nowMs, boolean networkReady) {
        if (!networkReady) {
            return false;
        }
        return nowMs >= nextAllowedMs;
    }

    public synchronized void recordSuccess(long nowMs) {
        failures = 0;
        nextAllowedMs = nowMs;
    }

    public synchronized long recordFailure(long nowMs) {
        failures++;
        int shift = Math.min(16, Math.max(0, failures - 1));
        long delay = baseBackoffMs;
        for (int i = 0; i < shift; i++) {
            if (delay >= maxBackoffMs / 2L) {
                delay = maxBackoffMs;
                break;
            }
            delay = delay * 2L;
        }
        if (delay > maxBackoffMs) {
            delay = maxBackoffMs;
        }
        nextAllowedMs = nowMs + delay;
        return nextAllowedMs;
    }

    public synchronized int consecutiveFailures() {
        return failures;
    }

    public synchronized long nextAllowedMs() {
        return nextAllowedMs;
    }

    public synchronized void reset() {
        failures = 0;
        nextAllowedMs = 0L;
    }
}
