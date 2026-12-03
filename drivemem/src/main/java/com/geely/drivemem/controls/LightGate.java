package com.geely.drivemem.controls;

/** Decides "it is dark around the car" from the cameras' light level, for
 * "Sun and cameras" (SunSchedule). Plain Java, tested on a desktop JVM.
 *
 * The level is 0 (black) to 255 (white), one reading every few seconds
 * (modehelper's LightMeter has the numbers measured on the car: about 100
 * outdoors before sunset, 53 at sunset, 30 to 50 at night, 64 in a lit
 * garage by day).
 *
 * Two limits with a gap between them, and a wait: dark after the level
 * stayed under {@link #DARK_BELOW} for {@link #DARK_HOLD_MS}, light again
 * after it stayed over {@link #LIGHT_ABOVE} for {@link #LIGHT_HOLD_MS}. The
 * long wait keeps the day through a bridge or a row of trees (the car's own
 * lamp signal showed those last 7 to 27 seconds). The way back is shorter:
 * a dark screen in daylight is hard to read, and nothing at night holds the
 * level over the limit for that long (a street lamp passes in a few
 * seconds). The gap keeps a level that sits at one limit from switching
 * back and forth.
 *
 * With no reading for {@link #STALE_MS} (cameras off, car off) nothing is
 * known, and that counts as not dark: the sun's times then stand alone. */
public final class LightGate {
    public static final int DARK_BELOW = 68;
    public static final int LIGHT_ABOVE = 82;
    public static final long DARK_HOLD_MS = 60_000L;
    public static final long LIGHT_HOLD_MS = 20_000L;
    public static final long STALE_MS = 30_000L;

    private boolean dark;
    private long since = -1;      // when the level first crossed toward the other state
    private long last = -1;       // the last reading
    private int level = -1;

    /** One reading. True when the answer of {@link #dark} changed. */
    public boolean update(int level, long nowMs) {
        boolean was = dark(nowMs);
        // After a gap the old run of readings says nothing about now.
        if (last >= 0 && nowMs - last > STALE_MS) { dark = false; since = -1; }
        last = nowMs;
        this.level = level;
        boolean toward = dark ? level > LIGHT_ABOVE : level < DARK_BELOW;
        if (!toward) {
            since = -1;
        } else if (since < 0) {
            since = nowMs;
        } else if (nowMs - since >= (dark ? LIGHT_HOLD_MS : DARK_HOLD_MS)) {
            dark = !dark;
            since = -1;
        }
        return dark(nowMs) != was;
    }

    /** Whether it is dark around the car, as far as the cameras know. */
    public boolean dark(long nowMs) {
        return dark && !stale(nowMs);
    }

    /** No reading, or the last one is too old to stand for now. */
    public boolean stale(long nowMs) {
        return last < 0 || nowMs - last > STALE_MS;
    }

    /** Forgets every reading. */
    public void reset() { dark = false; since = -1; last = -1; level = -1; }

    /** The last level, or -1 before the first reading. */
    public int level() { return level; }
}
