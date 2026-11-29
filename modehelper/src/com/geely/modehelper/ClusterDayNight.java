package com.geely.modehelper;

/**
 * Sends the head unit's day/night to the cluster (the screen behind the
 * wheel) after each car start.
 *
 * How the car does it: when the theme changes, the car sends the broadcast
 * {@link #THEME_CHANGED}, and the top-bar app tells the cluster the new mode.
 * While the car is on, the cluster follows the 06:30/18:00 schedule that way.
 * CarService's own syncDayNightToIPK only writes a log line.
 *
 * The bug: when the switch time passes while the car sleeps, the head unit
 * wakes in the new mode but the cluster keeps the old one (seen 2026-11-20
 * and 2026-11-28). Why the car's message is lost at wake is not known.
 *
 * So after each start (restore window: car on, wake, screen on) the service
 * sends the head unit's mode to the cluster twice, at SEND_AT_MS. The car can
 * take up to a minute to switch the head unit after a wake, so the second
 * send comes after that. Sending the mode the cluster already has changes
 * nothing. The cluster cannot be read back (every cluster property reads 0),
 * so each send is only logged.
 *
 * Plain Java, so it is tested on a desktop JVM. Times are elapsedRealtime.
 * Not thread-safe: the poll thread calls due()/sent(); start() and
 * themeMessage() are called under the service's lock.
 */
final class ClusterDayNight {
    /** SYNC_DAY_NIGHT_MODE_TO_IPK: 1 day, 2 night. Write-only (reads 0). The
     * cluster followed it on the car on 2026-11-25. */
    static final int PROP = 0x2140a244;
    static final int DAY = 1;
    static final int NIGHT = 2;
    /** The car's broadcast when the theme (day/night) changes. */
    static final String THEME_CHANGED = "com.meizu.theme.change";
    /** When to send, counted from the start. */
    static final long[] SEND_AT_MS = {15_000L, 90_000L};

    private long startedAt = -1;
    private int next = SEND_AT_MS.length;   // nothing due until a start
    private long themeAt = -1;

    /** The cluster value for a Configuration.uiMode, or null when the head
     * unit is in neither day nor night. */
    static Integer modeFor(int uiMode) {
        int night = uiMode & 0x30;          // Configuration.UI_MODE_NIGHT_MASK
        if (night == 0x20) return NIGHT;    // UI_MODE_NIGHT_YES
        if (night == 0x10) return DAY;      // UI_MODE_NIGHT_NO
        return null;
    }

    static String name(Integer mode) {
        if (mode == null) return "unknown";
        return mode == NIGHT ? "night" : mode == DAY ? "day" : String.valueOf(mode);
    }

    /** The car started (or woke): send again from now. */
    void start(long now) {
        startedAt = now;
        next = 0;
    }

    /** The car is off: nothing more to send until the next start. */
    void cancel() {
        next = SEND_AT_MS.length;
    }

    /** The car sent {@link #THEME_CHANGED}. */
    void themeMessage(long now) {
        themeAt = now;
    }

    /** A send is due now. */
    boolean due(long now) {
        return next < SEND_AT_MS.length && now - startedAt >= SEND_AT_MS[next];
    }

    /** The due send was made (or failed): move on to the next one. */
    void sent() {
        if (next < SEND_AT_MS.length) next++;
    }

    /** One log line for a send. */
    String line(Integer mode, boolean wrote, long now) {
        String theme = themeAt >= startedAt && startedAt >= 0
            ? "car's theme message " + (themeAt - startedAt) / 1000 + " s after start"
            : "no theme message from the car since start";
        String act = mode == null ? "nothing sent"
            : (wrote ? "sent " : "send failed: ") + name(mode);
        return "cluster: " + (now - startedAt) / 1000 + " s after start, head unit "
            + name(mode) + ", " + theme + " -> " + act;
    }
}
