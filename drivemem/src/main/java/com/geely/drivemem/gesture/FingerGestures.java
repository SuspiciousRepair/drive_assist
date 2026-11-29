package com.geely.drivemem.gesture;

/**
 * Multi-finger gestures, from a stream of touch events. Pure logic, no Android
 * types, so it is unit-tested and the root reader ({@link TouchDaemon}) runs
 * the same code as our own screens.
 *
 * The gestures:
 * - 3 fingers swiped up, down, left or right (one step per swipe);
 * - 4 fingers swiped left or right;
 * - 4 or 5 fingers tapped (down and up again, quickly, without moving).
 *
 * Rules:
 * - One and two fingers are never ours: pinch, scroll and taps stay the
 *   app's. The touch is ours from the third finger: {@link #CLAIM} tells our
 *   screens to cancel the touch for the views under it, so a finger that came
 *   down on a button does nothing there. It stays ours until the last finger
 *   lifts.
 * - The gesture is decided by the most fingers that were down. When one more
 *   finger lands, the start point moves to it: fingers land some milliseconds
 *   apart, and the mean jumps each time.
 * - Only a move with all the fingers still down counts: when a finger lifts,
 *   the mean jumps, and that is not a swipe.
 * - One swipe makes one step. A swipe is a move of a part of the screen
 *   height, on both axes, not dp: on this panel 1 dp = 1 px, and a distance a
 *   hand makes must be a part of the glass (CLAUDE.md, "The display").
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
    public static final int SWIPE4_LEFT = 14, SWIPE4_RIGHT = 15;
    public static final int TAP4 = 16, TAP5 = 17;

    /** True for a result that is a finished gesture. */
    public static boolean isGesture(int r) { return r >= SWIPE3_UP && r <= TAP5; }

    /** The gesture's name, for logs and the reader's socket. */
    public static String name(int r) {
        switch (r) {
            case SWIPE3_UP: return "swipe3_up";
            case SWIPE3_DOWN: return "swipe3_down";
            case SWIPE3_LEFT: return "swipe3_left";
            case SWIPE3_RIGHT: return "swipe3_right";
            case SWIPE4_LEFT: return "swipe4_left";
            case SWIPE4_RIGHT: return "swipe4_right";
            case TAP4: return "tap4";
            case TAP5: return "tap5";
            default: return null;
        }
    }

    /** The result for a name from {@link #name}, or PASS. */
    public static int fromName(String s) {
        for (int r = SWIPE3_UP; r <= TAP5; r++) if (name(r).equals(s)) return r;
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

    private boolean claimed;   // the touch is ours until the last finger lifts
    private boolean done;      // this touch already made its gesture, or it is spoiled
    private int most;          // the most fingers down at once in this touch
    private float startX, startY;
    private float drift;       // the largest move of the mean with `most` fingers down
    private long downMs;

    /** True while the current touch is ours. */
    public boolean claimed() { return claimed; }

    /**
     * Feeds one touch event.
     *
     * @param action  the masked action (MotionEvent.getActionMasked())
     * @param fingers the pointer count of the event (MotionEvent.getPointerCount();
     *                for a POINTER_UP it still counts the finger that lifts)
     * @param meanX   the mean x of all pointers of the event
     * @param meanY   the mean y of all pointers of the event
     * @param height  the screen height in px
     * @param tMs     the event time in ms (any clock that does not jump)
     */
    public int feed(int action, int fingers, float meanX, float meanY, int height, long tMs) {
        if (action == ACTION_DOWN) {
            claimed = false; done = false; most = 1; drift = 0; downMs = tMs;
        }

        if (!claimed) {
            if (action == ACTION_POINTER_DOWN && fingers >= CLAIM_FINGERS) {
                claimed = true;
                anchor(fingers, meanX, meanY);
                return CLAIM;
            }
            return PASS;
        }

        // The touch is ours.
        if (action == ACTION_UP || action == ACTION_CANCEL) {
            claimed = false;
            if (action == ACTION_UP && !done && (most == 4 || most == 5)
                    && tMs - downMs <= TAP_MS && drift <= TAP_SLOP_FRACTION * height) {
                done = true;
                return most == 4 ? TAP4 : TAP5;
            }
            return SWALLOW;
        }
        if (action == ACTION_POINTER_DOWN) {
            if (fingers > most) anchor(fingers, meanX, meanY);
            return SWALLOW;
        }
        if (action != ACTION_MOVE || fingers != most || height <= 0) return SWALLOW;

        float up = startY - meanY;            // > 0: the fingers went up
        float right = meanX - startX;         // > 0: the fingers went right
        drift = Math.max(drift, (float) Math.hypot(up, right));
        if (done) return SWALLOW;
        float need = MOVE_FRACTION * height;
        boolean vertical = Math.abs(up) >= Math.abs(right);
        if (most == 3) {
            if (vertical && Math.abs(up) >= need) { done = true; return up > 0 ? SWIPE3_UP : SWIPE3_DOWN; }
            if (!vertical && Math.abs(right) >= need) { done = true; return right > 0 ? SWIPE3_RIGHT : SWIPE3_LEFT; }
        } else if (most == 4) {
            if (!vertical && Math.abs(right) >= need) { done = true; return right > 0 ? SWIPE4_RIGHT : SWIPE4_LEFT; }
        }
        return SWALLOW;
    }

    private void anchor(int fingers, float x, float y) {
        most = fingers;
        startX = x;
        startY = y;
        drift = 0;
        if (fingers > MAX_FINGERS) done = true;
    }
}
