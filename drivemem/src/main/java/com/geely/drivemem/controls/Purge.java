package com.geely.drivemem.controls;

import com.geely.drivemem.car.CarAccess;

import android.content.SharedPreferences;
import android.util.Log;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** Opens all windows halfway, then restores them to original positions.
 *
 * Uses a present-human button press to control window state, so no timer, alarm,
 * or watchdog is needed — the person who opens the windows closes them.
 *
 * Follows three core rules: (1) read before writing to avoid moving glass that
 * is already where the user set it; (2) only close windows that were opened by
 * this action, restoring each to its original position; (3) determine action by
 * reading glass position directly, never from cached state (which can become
 * stale via manual moves, auto-close on lock, or app replacement).
 */
public final class Purge {
    static final String TAG = CarAccess.TAG;

    private static final Purge SHARED = new Purge();
    /** The one window purge of the process. The Climate card's tile and the
     * gesture both use it: it remembers which glass it opened, and two of
     * them each put back only their own part. */
    public static Purge shared() { return SHARED; }

    // Window lock is not readable (AOSP WINDOW_LOCK id is null) and is not
    // enforced by the car's VHAL against writes, so this button drops rear windows
    // regardless of lock state. This is acceptable because a present human initiates
    // the action — not automatic. See field-catalog.md for full details.
    /** Window area IDs for the four fitted panes. */
    public static final int[] AREAS = {16, 64, 256, 1024};

    // Position values: 0 = shut, increasing values = more open (e.g. 50 = halfway).
    // OPEN is only the fallback default now -- see targetsFromPrefs(). A single
    // raw value doesn't open every pane the same real amount: each pane's own
    // regulator/gearing maps position units to physical travel differently, so
    // "50" can look like a third of the way down on one pane and two-thirds on
    // another. Configurable per pane in Config > Doors.
    public static final int OPEN = 50, SHUT = 0;

    // One SharedPreferences key per pane, keyed by its area id so it's
    // unambiguous which pane a stored value belongs to. "drivemem" prefs,
    // same file ComfortActivity and TelemetryActivity already share.
    public static String prefKey(int area) { return "purge_open_" + area; }

    /** Reads each pane's configured open target, defaulting to OPEN (50) for
     * any pane that was never set -- i.e. behaves exactly like the old fixed
     * OPEN constant until someone tunes a pane in Config > Doors. Clamped to
     * WINDOW_POS's own real range (0 = fully closed, 100 = fully open, see
     * field-catalog.md) here, at the point of use, rather than trusting
     * whatever a raw pref value happens to hold. */
    public static Map<Integer, Integer> targetsFromPrefs(SharedPreferences prefs) {
        Map<Integer, Integer> targets = new LinkedHashMap<>();
        for (int area : AREAS) targets.put(area, snapTarget(prefs.getInt(prefKey(area), OPEN)));
        return targets;
    }

    /** Steps of an open target: the glass shows no movement below 10, so the
     * targets go 0 (stay shut), 10, 20 ... 100. */
    public static final int TARGET_STEP = 10;

    /** A stored target on the step grid, inside 0..100. An old value typed
     * by hand (5, 15, 37) goes to the nearest step, half up: 5 opens to 10. */
    public static int snapTarget(int raw) {
        int c = Math.max(0, Math.min(100, raw));
        return (c + TARGET_STEP / 2) / TARGET_STEP * TARGET_STEP;
    }

    // Door-crack margin: DoorWindow cracks a pane to 10 and counts anything
    // under 14 as its own crack (the glass may still be moving when the door
    // latches). It is only a ceiling here, see openAt().
    public static final int OPEN_AT_LEAST = DoorWindow.MORE_THAN_CRACK;

    /** Position from which a pane counts as open for this button, given the
     * pane's own open target. A pane opened to its target always counts, even
     * a target below the door-crack margin: with every target at 10 the
     * button used to read "all shut" and never closed them (#208). With a
     * larger target the door margin (14) still applies, so a door crack at
     * 10 does not flip the button. Never below 1: a shut pane is not open. */
    public static int openAt(int target) {
        return Math.max(1, Math.min(OPEN_AT_LEAST, target));
    }

    /** Whether one pane at {@code pos} counts as open, using its own target
     * from {@code targets} (OPEN when the pane has none). */
    public static boolean isOpen(int area, int pos, Map<Integer, Integer> targets) {
        Integer t = targets.get(area);
        return pos >= openAt(t != null ? t : OPEN);
    }

    // Where each pane was before we moved it. Only panes WE moved are in here,
    // which is what makes "only close what we opened" true.
    private final Map<Integer, Integer> before = new LinkedHashMap<>();

    /** Returns null if windows cannot be read (distinct from shut), true if any
     * window is open (see isOpen()), false if all read windows are closed. */
    public Boolean anyOpen(CarAccess car, Map<Integer, Integer> targets) {
        if (!car.isReady()) return null;
        boolean readAny = false, open = false;
        for (int area : AREAS) {
            Integer pos = car.readIntRaw(CarAccess.WINDOW_POS, area);
            if (pos == null) continue;
            readAny = true;
            if (isOpen(area, pos, targets)) open = true;
        }
        return readAny ? open : null;
    }

    /** Opens all panes to OPEN (50), the same target for every pane. Kept for
     * callers with no configured per-pane targets yet; see the other overload. */
    public int open(CarAccess car) {
        Map<Integer, Integer> allSame = new LinkedHashMap<>();
        for (int area : AREAS) allSame.put(area, OPEN);
        return open(car, allSame);
    }

    /** Opens each pane to its own target position (see targetsFromPrefs()).
     * Returns count of panes that moved. */
    public int open(CarAccess car, Map<Integer, Integer> targets) {
        if (!car.isReady()) return 0;
        int moved = 0;
        for (int area : AREAS) {
            int target = targets.containsKey(area) ? targets.get(area) : OPEN;
            Integer pos = car.readIntRaw(CarAccess.WINDOW_POS, area);
            if (pos == null) { Log.i(TAG, "purge: window " + area + " unreadable — leaving it"); continue; }
            // Already further down than we would take it: somebody put it there.
            if (pos >= target) {
                Log.i(TAG, "purge: window " + area + " already at " + pos + " — not ours to move");
                continue;
            }
            before.put(area, pos);
            if (car.setIntRaw(CarAccess.WINDOW_POS, area, target)) moved++;
            Log.i(TAG, "purge: window " + area + " " + pos + " -> " + target);
        }
        return moved;
    }

    /** Restores panes to their pre-open positions. If no positions were recorded
     * (e.g., due to app replacement between open and close), closes all windows
     * as a safe fallback. Returns count of panes that moved. */
    public int close(CarAccess car) {
        if (!car.isReady()) return 0;
        Map<Integer, Integer> targets = new HashMap<>();
        if (before.isEmpty()) {
            for (int area : AREAS) targets.put(area, SHUT);
            Log.i(TAG, "purge: nothing recorded — shutting whatever is open");
        } else {
            targets.putAll(before);
        }

        int moved = 0;
        for (int area : AREAS) {
            Integer want = targets.get(area);
            if (want == null) continue;
            Integer pos = car.readIntRaw(CarAccess.WINDOW_POS, area);
            if (pos == null) { Log.i(TAG, "purge: window " + area + " unreadable — leaving it"); continue; }
            if (pos <= SHUT && want == SHUT) continue;   // already there
            if (car.setIntRaw(CarAccess.WINDOW_POS, area, want)) moved++;
            Log.i(TAG, "purge: window " + area + " " + pos + " -> " + want);
        }
        before.clear();
        return moved;
    }
}
