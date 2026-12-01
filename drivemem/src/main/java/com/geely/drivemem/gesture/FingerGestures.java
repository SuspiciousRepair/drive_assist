package com.geely.drivemem.gesture;

/**
 * Multi-finger gestures, from a stream of touch events. Pure logic, no Android
 * types, so it is unit-tested and the root reader ({@link TouchDaemon}) runs
 * the same code as our own screens.
 *
 * The gestures:
 * - 3, 4 or 5 fingers swiped up, down, left or right (one step per swipe);
 * - 3, 4 or 5 fingers tapped (down and up again, quickly, without moving);
 * - only with {@link #setTwoFingers}: 2 fingers tapped, pinched in (the
 *   fingers come together) or pinched out.
 *
 * Rules:
 * - One finger is never ours. Two fingers are ours only after
 *   {@link #setTwoFingers}(true), which our own screens set while the owner
 *   has an action on a two-finger gesture. The root reader never sets it:
 *   other apps use two fingers (map zoom, scroll).
 * - The touch is ours from the third finger (the second with two fingers
 *   on): {@link #CLAIM} tells our screens to cancel the touch for the views
 *   under it, so a finger that came down on a button does nothing there. It
 *   stays ours until the last finger lifts.
 * - The gesture is decided by the most fingers that were down. When one more
 *   finger lands, the start point moves to it: fingers land some milliseconds
 *   apart, and the mean jumps each time.
 * - Only a move with all the fingers still down counts: when a finger lifts,
 *   the mean jumps, and that is not a swipe.
 * - One swipe makes one step. A swipe is a move of a part of the screen
 *   height, on both axes, not dp: on this panel 1 dp = 1 px, and a distance a
 *   hand makes must be a part of the glass (CLAUDE.md, "The display").
 * - A pinch is a change of the distance between the two fingers by the same
 *   part of the screen height. Two fingers swiped together: nothing.
 * - Six fingers or more: nothing.
 *
 * The car's own software does nothing with three or more fingers, and the
 * touch chip tracks 3, 4 and 5 fingers cleanly (car test 2026-11-29).
 */
public final class FingerGestures {
    /** MotionEvent action codes (masked), copied so this class has no Android import. */
    public static final int ACTION_DOWN = 0, ACTION_UP = 1, ACTION_MOVE = 2,
            ACTION_CANCEL = 3, ACTION_POINTER_DOWN = 5, ACTION_POINTER_UP = 6;

    /** Not ours: hand the event to the views. */
    public static final int PASS = 0;
    /** Ours from now: cancel the views' touch, swallow this event. */
    public static final int CLAIM = 1;
    /** Ours: swallow it. */
    public static final int SWALLOW = 2;
    // Ours, and a gesture is done (swallow the event too).
    public static final int SWIPE3_UP = 10, SWIPE3_DOWN = 11, SWIPE3_LEFT = 12, SWIPE3_RIGHT = 13;
    public static final int SWIPE4_UP = 14, SWIPE4_DOWN = 15, SWIPE4_LEFT = 16, SWIPE4_RIGHT = 17;
    public static final int SWIPE5_UP = 18, SWIPE5_DOWN = 19, SWIPE5_LEFT = 20, SWIPE5_RIGHT = 21;
    public static final int TAP2 = 22, TAP3 = 23, TAP4 = 24, TAP5 = 25;
    public static final int PINCH_IN = 26, PINCH_OUT = 27;
    /** The first and the last gesture result, to loop over them all. */
    public static final int FIRST = SWIPE3_UP, LAST = PINCH_OUT;

    private static final String[] DIRS = {"up", "down", "left", "right"};

    /** True for a result that is a finished gesture. */
    public static boolean isGesture(int r) { return r >= FIRST && r <= LAST; }

    /** True for the gestures that only our own screens see (two fingers). */
    public static boolean isTwoFinger(int r) { return r == TAP2 || r == PINCH_IN || r == PINCH_OUT; }

    /** The swipe of `fingers` (3..5) fingers; dir: 0 up, 1 down, 2 left, 3 right. */
    public static int swipe(int fingers, int dir) { return SWIPE3_UP + (fingers - 3) * 4 + dir; }

    /** The tap of `fingers` (2..5) fingers. */
    public static int tap(int fingers) { return TAP2 + fingers - 2; }

    /** The gesture's name, for logs, the reader's socket and the settings key. */
    public static String name(int r) {
        if (r >= SWIPE3_UP && r <= SWIPE5_RIGHT) {
            return "swipe" + (3 + (r - SWIPE3_UP) / 4) + "_" + DIRS[(r - SWIPE3_UP) % 4];
        }
        if (r >= TAP2 && r <= TAP5) return "tap" + (2 + r - TAP2);
        if (r == PINCH_IN) return "pinch_in";
        if (r == PINCH_OUT) return "pinch_out";
        return null;
    }

    /** The result for a name from {@link #name}, or PASS. */
    public static int fromName(String s) {
        for (int r = FIRST; r <= LAST; r++) if (name(r).equals(s)) return r;
        return PASS;
    }

    static final int CLAIM_FINGERS = 3;
    static final int MAX_FINGERS = 5;
    /** The move that makes a swipe, as a part of the screen height. */
    static final float MOVE_FRACTION = 0.12f;
    /** A tap may drift this much (a part of the screen height)... */
    static final float TAP_SLOP_FRACTION = 0.05f;
    /** ...and last this long, from the first finger down to the last up. */
    static final long TAP_MS = 700;

    private boolean twoFingers;   // asked for; used from the next first finger
    private int claimAt = CLAIM_FINGERS;   // the finger count that makes this touch ours
    private float startSpread;    // the distance between two fingers when the second landed
    private float spreadDrift;    // its largest change since
    private boolean claimed;   // the touch is ours until the last finger lifts
    private boolean done;      // this touch already made its gesture, or it is spoiled
    private int most;          // the most fingers down at once in this touch
    private float startX, startY;
    private float drift;       // the largest move of the mean with `most` fingers down
    private long downMs;

    /** True while the current touch is ours. */
    public boolean claimed() { return claimed; }

    /** Two-finger gestures (tap, pinch) on or off, from the next touch on. */
    public void setTwoFingers(boolean on) { twoFingers = on; }

    /** {@link #feed(int, int, float, float, float, int, long)} with no finger
     * distance: for a reader that has no two-finger gestures. */
    public int feed(int action, int fingers, float meanX, float meanY, int height, long tMs) {
        return feed(action, fingers, meanX, meanY, 0, height, tMs);
    }

    /**
     * Feeds one touch event.
     *
     * @param action  the masked action (MotionEvent.getActionMasked())
     * @param fingers the pointer count of the event (MotionEvent.getPointerCount();
     *                for a POINTER_UP it still counts the finger that lifts)
     * @param meanX   the mean x of all pointers of the event
     * @param meanY   the mean y of all pointers of the event
     * @param spread  the distance between the two pointers of a two-pointer
     *                event (anything for other counts)
     * @param height  the screen height in px
     * @param tMs     the event time in ms (any clock that does not jump)
     */
    public int feed(int action, int fingers, float meanX, float meanY, float spread, int height, long tMs) {
        if (action == ACTION_DOWN) {
            claimed = false; done = false; most = 1; drift = 0; downMs = tMs;
            claimAt = twoFingers ? 2 : CLAIM_FINGERS;
        }

        if (!claimed) {
            if (action == ACTION_POINTER_DOWN && fingers >= claimAt) {
                claimed = true;
                anchor(fingers, meanX, meanY, spread);
                return CLAIM;
            }
            return PASS;
        }

        // The touch is ours.
        if (action == ACTION_UP || action == ACTION_CANCEL) {
            claimed = false;
            if (action == ACTION_UP && !done && most >= 2 && most <= MAX_FINGERS
                    && tMs - downMs <= TAP_MS && drift <= TAP_SLOP_FRACTION * height
                    && spreadDrift <= TAP_SLOP_FRACTION * height) {
                done = true;
                return tap(most);
            }
            return SWALLOW;
        }
        if (action == ACTION_POINTER_DOWN) {
            if (fingers > most) anchor(fingers, meanX, meanY, spread);
            return SWALLOW;
        }
        if (action != ACTION_MOVE || fingers != most || height <= 0) return SWALLOW;

        float up = startY - meanY;            // > 0: the fingers went up
        float right = meanX - startX;         // > 0: the fingers went right
        drift = Math.max(drift, (float) Math.hypot(up, right));
        float wider = most == 2 ? spread - startSpread : 0;   // > 0: the two fingers went apart
        spreadDrift = Math.max(spreadDrift, Math.abs(wider));
        if (done) return SWALLOW;
        float need = MOVE_FRACTION * height;
        if (most == 2) {
            if (Math.abs(wider) >= need) { done = true; return wider > 0 ? PINCH_OUT : PINCH_IN; }
            return SWALLOW;
        }
        boolean vertical = Math.abs(up) >= Math.abs(right);
        if (vertical && Math.abs(up) >= need) { done = true; return swipe(most, up > 0 ? 0 : 1); }
        if (!vertical && Math.abs(right) >= need) { done = true; return swipe(most, right > 0 ? 3 : 2); }
        return SWALLOW;
    }

    private void anchor(int fingers, float x, float y, float spread) {
        most = fingers;
        startX = x;
        startY = y;
        drift = 0;
        startSpread = spread;
        spreadDrift = 0;
        if (fingers > MAX_FINGERS) done = true;
    }
}
