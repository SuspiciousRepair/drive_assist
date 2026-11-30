package com.geely.drivemem.sensors;

/** When {@link ImuHub} asks ModeHelper to wake the motion sensor. Pure.
 *
 * After the head unit sleeps, the sensor can stay silent until a reboot:
 * the listener is registered and no sample comes. A healthy sensor sends
 * 16 samples each second, parked or moving, so some seconds of silence
 * while listening is the fault and nothing else. ModeHelper then restarts
 * the sensor chip (its SENSOR_WAKE), and the samples come back. */
final class ImuStall {
    private ImuStall() {}

    /** Silence, while listening, that counts as the fault. */
    static final long SILENT_MS = 20_000L;
    /** Between two requests. Longer than ModeHelper's own five-minute gap. */
    static final long RETRY_MS = 6 * 60_000L;
    /** Requests in one drive (one stay out of Park). A sensor that two
     * restarts do not wake is left alone until the next drive. */
    static final int MAX_PER_DRIVE = 2;
    /** A gap this long between two samples: the filter starts fresh. */
    static final long GAP_MS = 5_000L;

    /** All times on one monotonic clock; 0 = never.
     * @param listeningSinceMs when the listener was registered, 0 = not listening
     * @param lastSampleMs     the last sample of any kind
     * @param lastWakeMs       the last request sent
     * @param wakesThisDrive   requests sent since the car left Park */
    static boolean shouldWake(long nowMs, long listeningSinceMs, long lastSampleMs,
                              long lastWakeMs, int wakesThisDrive) {
        if (listeningSinceMs <= 0) return false;
        long quietSince = Math.max(listeningSinceMs, lastSampleMs);
        if (nowMs - quietSince < SILENT_MS) return false;
        if (wakesThisDrive >= MAX_PER_DRIVE) return false;
        return lastWakeMs <= 0 || nowMs - lastWakeMs >= RETRY_MS;
    }

    /** True when this sample comes after a hole in the stream. */
    static boolean afterGap(long nowMs, long lastSampleMs) {
        return lastSampleMs > 0 && nowMs - lastSampleMs >= GAP_MS;
    }
}
