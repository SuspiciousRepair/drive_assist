package com.geely.modehelper;

/** The battery power in kW, as Drive Assist reports it, for the dashcam
 * subtitle. Above zero the car draws power, below zero it regenerates.
 *
 * This process has no power signal of its own: it comes from the CAN bus or
 * the OBD2 dongle, which Drive Assist reads (its hub key energy.power_kw).
 * Drive Assist sends DASH_POWER when the whole-kW value changes, and again
 * every 4 s while it has one and the car is out of Park (see its DashPower).
 *
 * A value is believed for HOLD_MS after it was last heard, no longer: if
 * Drive Assist dies, the line stops showing a power within seconds.
 *
 * Only Drive Assist may report: the message carries the same PendingIntent
 * proof as the brake (see {@link BrakeSignal}).
 *
 * Times are elapsedRealtime, which counts a sleep: nothing from before one
 * is believed after it. Plain Java, so it is tested on a desktop JVM. */
final class PowerSignal {
    static final String ACTION = "com.geely.modehelper.DASH_POWER";
    /** Whole kW. Absent (or {@link #UNKNOWN}): not known. */
    static final String EXTRA = "kw";
    static final int UNKNOWN = Integer.MIN_VALUE;
    // Drive Assist repeats every 4 s; this allows one repeat to be late.
    static final long HOLD_MS = 10_000L;

    /** The one the receiver writes and the recorder reads. */
    static final PowerSignal SHARED = new PowerSignal();

    private int kw = UNKNOWN;
    private long heardAtMs = -1;

    synchronized void report(int kw, long nowMs) {
        this.kw = kw;
        heardAtMs = nowMs;
    }

    /** For one subtitle line: the power in whole kW, or null when none is
     * known now. */
    synchronized Integer get(long nowMs) {
        if (kw == UNKNOWN || heardAtMs < 0 || nowMs < heardAtMs || nowMs - heardAtMs > HOLD_MS) return null;
        return kw;
    }
}
