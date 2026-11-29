package com.geely.drivemem.controls;

/**
 * Three fingers swiped on the home screen set the car's own climate, one step
 * at a time: up / down = temperature up / down (0.5 C), right / left = fan up
 * / down (one level).
 *
 * Pure logic, no Android types, so it is unit-tested. The activity feeds it
 * every touch event (action, finger count, mean finger position) and acts on
 * the answer.
 *
 * - The touch is ours from the moment the third finger lands: CLAIM tells the
 *   caller to cancel the touch for the views under it, so a finger that came
 *   down on a button or on the ruler bar does nothing there.
 * - It stays ours until the last finger lifts, and every event is swallowed.
 * - A fourth finger spoils it: no step for that touch.
 * - One swipe is one step. The move is a fraction of the screen height, on
 *   both axes, not dp: on this panel 1 dp = 1 px, and a distance a hand makes
 *   must be a part of the glass (see CLAUDE.md, "The display"). The longer
 *   axis of the move decides between temperature and fan.
 *
 * The car's own software does nothing with three fingers (car test
 * 2026-11-29), and the touch chip tracks 3, 4 and 5 fingers cleanly.
 */
public final class ThreeFingerSwipe {
    /** MotionEvent action codes (masked), copied so this class has no Android import. */
    public static final int ACTION_DOWN = 0, ACTION_UP = 1, ACTION_MOVE = 2,
            ACTION_CANCEL = 3, ACTION_POINTER_DOWN = 5, ACTION_POINTER_UP = 6;

    /** What the caller does with the event. */
    public static final int PASS = 0;       // not ours: hand it to the views
    public static final int CLAIM = 1;      // ours from now: cancel the views' touch, swallow this
    public static final int SWALLOW = 2;    // ours: swallow it
    public static final int TEMP_UP = 3;    // ours: temperature one step up, swallow it
    public static final int TEMP_DOWN = 4;  // ours: temperature one step down, swallow it
    public static final int FAN_UP = 5;     // ours: fan one level up, swallow it
    public static final int FAN_DOWN = 6;   // ours: fan one level down, swallow it

    static final int FINGERS = 3;
    /** The move that makes a swipe, as a part of the screen height. */
    static final float MOVE_FRACTION = 0.12f;

    private boolean claimed;   // the touch is ours until the last finger lifts
    private boolean done;      // this touch already made its step, or a 4th finger spoiled it
    private float startX, startY;

    /** True while the current touch is ours. */
    public boolean claimed() { return claimed; }

    /**
     * Feeds one touch event.
     *
     * @param action  the masked action (MotionEvent.getActionMasked())
     * @param fingers the pointer count of the event (MotionEvent.getPointerCount())
     * @param meanX   the mean x of all pointers of the event
     * @param meanY   the mean y of all pointers of the event
     * @param height  the screen height in px
     */
    public int feed(int action, int fingers, float meanX, float meanY, int height) {
        if (action == ACTION_DOWN) { claimed = false; done = false; }

        if (!claimed) {
            if (action == ACTION_POINTER_DOWN && fingers == FINGERS) {
                claimed = true;
                done = false;
                startX = meanX;
                startY = meanY;
                return CLAIM;
            }
            return PASS;
        }

        // The touch is ours.
        if (action == ACTION_UP || action == ACTION_CANCEL) {
            claimed = false;
            return SWALLOW;
        }
        if (fingers > FINGERS) done = true;
        // Only a move with all three fingers still down counts: when a finger
        // lifts, the mean jumps, and that is not a swipe.
        if (done || action != ACTION_MOVE || fingers != FINGERS || height <= 0) return SWALLOW;

        float up = startY - meanY;            // > 0: the fingers went up
        float right = meanX - startX;         // > 0: the fingers went right
        float need = MOVE_FRACTION * height;
        if (Math.abs(up) >= Math.abs(right)) {
            if (Math.abs(up) < need) return SWALLOW;
            done = true;
            return up > 0 ? TEMP_UP : TEMP_DOWN;
        }
        if (Math.abs(right) < need) return SWALLOW;
        done = true;
        return right > 0 ? FAN_UP : FAN_DOWN;
    }
}
