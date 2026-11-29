package com.geely.drivemem.gesture;

/**
 * Turns the touch chip's raw Linux events (multi-touch protocol B: slots,
 * tracking ids, positions, one SYN_REPORT per frame) into the same touch
 * events a screen sees: DOWN, POINTER_DOWN, MOVE, POINTER_UP, UP, with the
 * finger count and the mean position. {@link TouchDaemon} feeds them to
 * {@link FingerGestures}.
 *
 * Pure logic, no Android types, unit-tested.
 *
 * One frame can add or lift several fingers at once (the chip reports every
 * 8-17 ms, and a hand lands faster than that). Each one becomes its own event,
 * in the order a screen would get them: the lifts first, then the landings,
 * then a MOVE if a finger that stayed down moved.
 */
public final class SlotTracker {
    public static final int EV_SYN = 0x00, EV_ABS = 0x03;
    public static final int SYN_REPORT = 0x00;
    public static final int ABS_MT_SLOT = 0x2f, ABS_MT_POSITION_X = 0x35,
            ABS_MT_POSITION_Y = 0x36, ABS_MT_TRACKING_ID = 0x39;

    static final int SLOTS = 10;

    /** Receives each touch event. */
    public interface Sink { void event(int action, int fingers, float meanX, float meanY); }

    // The state the chip is reporting for the frame in progress...
    private final boolean[] down = new boolean[SLOTS];
    private final int[] x = new int[SLOTS], y = new int[SLOTS];
    // ...and the state the last finished frame ended with.
    private final boolean[] wasDown = new boolean[SLOTS];
    private final int[] wasX = new int[SLOTS], wasY = new int[SLOTS];
    private int slot = 0;

    /** Feeds one raw input event (type, code, value). */
    public void raw(int type, int code, int value, Sink out) {
        if (type == EV_ABS) {
            switch (code) {
                case ABS_MT_SLOT: slot = value; break;
                case ABS_MT_TRACKING_ID: if (ok()) down[slot] = value >= 0; break;
                case ABS_MT_POSITION_X: if (ok()) x[slot] = value; break;
                case ABS_MT_POSITION_Y: if (ok()) y[slot] = value; break;
                default: break;
            }
        } else if (type == EV_SYN && code == SYN_REPORT) {
            frame(out);
        }
    }

    private boolean ok() { return slot >= 0 && slot < SLOTS; }

    private void frame(Sink out) {
        // Work on the last frame's set, one finger at a time.
        boolean[] cur = wasDown.clone();
        int[] cx = wasX.clone(), cy = wasY.clone();

        for (int s = 0; s < SLOTS; s++) {
            if (cur[s] && !down[s]) {
                int n = count(cur);
                // A screen's POINTER_UP still counts, and places, the finger that lifts.
                out.event(n == 1 ? FingerGestures.ACTION_UP : FingerGestures.ACTION_POINTER_UP,
                          n, mean(cur, cx), mean(cur, cy));
                cur[s] = false;
            }
        }
        boolean moved = false;
        for (int s = 0; s < SLOTS; s++) {
            if (cur[s] && down[s] && (cx[s] != x[s] || cy[s] != y[s])) {
                cx[s] = x[s]; cy[s] = y[s];
                moved = true;
            }
        }
        for (int s = 0; s < SLOTS; s++) {
            if (!cur[s] && down[s]) {
                cur[s] = true; cx[s] = x[s]; cy[s] = y[s];
                int n = count(cur);
                out.event(n == 1 ? FingerGestures.ACTION_DOWN : FingerGestures.ACTION_POINTER_DOWN,
                          n, mean(cur, cx), mean(cur, cy));
            }
        }
        if (moved) {
            int n = count(cur);
            if (n > 0) out.event(FingerGestures.ACTION_MOVE, n, mean(cur, cx), mean(cur, cy));
        }

        System.arraycopy(cur, 0, wasDown, 0, SLOTS);
        System.arraycopy(cx, 0, wasX, 0, SLOTS);
        System.arraycopy(cy, 0, wasY, 0, SLOTS);
    }

    private static int count(boolean[] d) {
        int n = 0;
        for (boolean b : d) if (b) n++;
        return n;
    }

    private static float mean(boolean[] d, int[] v) {
        long sum = 0;
        int n = 0;
        for (int s = 0; s < SLOTS; s++) if (d[s]) { sum += v[s]; n++; }
        return n == 0 ? 0 : (float) sum / n;
    }
}
