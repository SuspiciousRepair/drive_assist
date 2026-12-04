package com.geely.modehelper;

/** Darkest mode's backlight rules (BacklightFloorReceiver), kept free of
 * Android so they are tested.
 *
 * Levels: 2 is the panel's lowest lit level, 1 turns the panel off
 * (measured on the car 2026-11-17). Darkness 100 % asks for 1.
 *
 * The heartbeat: a dark panel must never stay dark when Drive Assist is no
 * longer there to bring it back (crash, update, force stop). While it is
 * dark, Drive Assist says "still here" every few seconds; when that stops
 * for {@link #BEAT_TIMEOUT_MS}, this app puts the car's own level back by
 * itself (owner, 2026-11-20: "hopefully we don't get the head unit locked
 * in a darkest mode"). */
final class BacklightPolicy {
    /** The panel's lowest lit level. */
    static final int FLOOR = 2;
    /** The panel off. */
    static final int OFF = 1;
    /** No "still here" for this long: light back. Drive Assist sends one
     * every 5 s, so two may be lost. */
    static final long BEAT_TIMEOUT_MS = 15_000L;

    /** The car's own brightness setting (Settings.System.SCREEN_BRIGHTNESS)
     * goes from 10 to 255 on this unit (dumpsys power, 2026-12-04). */
    static final int SETTING_MIN = 10, SETTING_MAX = 255;
    /** One swipe of the brightness gesture: about a tenth of the range. */
    static final int SETTING_STEP = 25;

    private BacklightPolicy() {}

    /** The car's brightness setting after one gesture step: `step` > 0 is
     * brighter, < 0 is dimmer. Kept in the car's range, so a gesture can
     * never turn the panel off. -1: write nothing (the setting was not
     * readable, no step, or it is already at the end). */
    static int stepSetting(int current, int step) {
        if (current < 0 || step == 0) return -1;
        int cur = Math.max(SETTING_MIN, Math.min(SETTING_MAX, current));
        int next = Math.max(SETTING_MIN, Math.min(SETTING_MAX, cur + (step > 0 ? SETTING_STEP : -SETTING_STEP)));
        return next == current ? -1 : next;
    }

    /** A requested dark level, kept to the two allowed: anything but 1
     * (off) is the lowest lit level. A spoofed or bad value can never ask
     * for a bright panel or for 0. */
    static int darkLevel(int requested) {
        return requested == OFF ? OFF : FLOOR;
    }

    /** Whether the heartbeat has stopped: the light must come back. */
    static boolean expired(long lastBeatMs, long nowMs) {
        return nowMs - lastBeatMs >= BEAT_TIMEOUT_MS;
    }

    /** Whether to turn ADB off after a write: only when this write turned
     * it on ({@code openedAt} is AdbControl.openCount() right after, -1 when
     * it was already on) and nobody switched it on since (the count moved). */
    static boolean closeAdbAfter(int openedAt, int countNow) {
        return openedAt >= 0 && openedAt == countNow;
    }

    /** The car's level, kept lit: a stored 0 or 1 must not leave the panel
     * dark after a restore. */
    static int restoreLevel(int carLevel) {
        return Math.max(FLOOR, Math.min(255, carLevel));
    }
}
