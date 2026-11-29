package com.geely.drivemem;

import com.geely.drivemem.gesture.FingerGestures;
import com.geely.drivemem.gesture.SlotTracker;
import com.geely.drivemem.gesture.TouchDaemon;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;
import static com.geely.drivemem.gesture.SlotTracker.*;

// The root reader turns raw touch-chip events (multi-touch protocol B) into
// the touch events a screen sees.
public class SlotTrackerTest {
    private final SlotTracker t = new SlotTracker();
    private final List<String> out = new ArrayList<>();
    private final SlotTracker.Sink sink = (a, n, x, y) -> out.add(a + ":" + n + "@" + Math.round(x) + "," + Math.round(y));

    private void abs(int code, int value) { t.raw(EV_ABS, code, value, sink); }
    private void syn() { t.raw(EV_SYN, SYN_REPORT, 0, sink); }
    private void finger(int slot, int id, int x, int y) {
        abs(ABS_MT_SLOT, slot); abs(ABS_MT_TRACKING_ID, id); abs(ABS_MT_POSITION_X, x); abs(ABS_MT_POSITION_Y, y);
    }
    private void lift(int slot) { abs(ABS_MT_SLOT, slot); abs(ABS_MT_TRACKING_ID, -1); }

    static final int D = FingerGestures.ACTION_DOWN, U = FingerGestures.ACTION_UP, M = FingerGestures.ACTION_MOVE,
                     PD = FingerGestures.ACTION_POINTER_DOWN, PU = FingerGestures.ACTION_POINTER_UP;

    // Three fingers that land in ONE frame are three events, in order.
    @Test public void threeFingersInOneFrame() {
        finger(0, 100, 100, 500); finger(1, 101, 200, 500); finger(2, 102, 300, 500);
        syn();
        assertEquals(List.of(D + ":1@100,500", PD + ":2@150,500", PD + ":3@200,500"), out);
    }

    @Test public void moveThenLift() {
        finger(0, 1, 100, 500); finger(1, 2, 300, 500); syn();
        out.clear();
        abs(ABS_MT_SLOT, 0); abs(ABS_MT_POSITION_Y, 400);
        abs(ABS_MT_SLOT, 1); abs(ABS_MT_POSITION_Y, 400);
        syn();
        assertEquals(List.of(M + ":2@200,400"), out);
        out.clear();
        lift(1); syn();
        lift(0); syn();
        // A POINTER_UP still counts, and places, the finger that lifts.
        assertEquals(List.of(PU + ":2@200,400", U + ":1@100,400"), out);
    }

    @Test public void aFrameWithNoChangeSaysNothing() {
        finger(0, 1, 100, 500); syn();
        out.clear();
        syn();
        assertTrue(out.isEmpty());
    }

    // End to end: the reader's events drive the same gestures as a screen.
    @Test public void aFourFingerTapEndToEnd() {
        FingerGestures g = new FingerGestures();
        List<Integer> results = new ArrayList<>();
        SlotTracker.Sink s = (a, n, x, y) -> results.add(g.feed(a, n, x, y, 1080, 0));
        for (int i = 0; i < 4; i++) {
            t.raw(EV_ABS, ABS_MT_SLOT, i, s); t.raw(EV_ABS, ABS_MT_TRACKING_ID, 10 + i, s);
            t.raw(EV_ABS, ABS_MT_POSITION_X, 800 + 50 * i, s); t.raw(EV_ABS, ABS_MT_POSITION_Y, 500, s);
        }
        t.raw(EV_SYN, SYN_REPORT, 0, s);
        for (int i = 0; i < 4; i++) { t.raw(EV_ABS, ABS_MT_SLOT, i, s); t.raw(EV_ABS, ABS_MT_TRACKING_ID, -1, s); }
        t.raw(EV_SYN, SYN_REPORT, 0, s);
        assertEquals(Integer.valueOf(FingerGestures.TAP4), results.get(results.size() - 1));
    }

    @Test public void findsTheTouchscreenByName() throws Exception {
        String devices = "I: Bus=0000 Vendor=0000\nN: Name=\"ecarx-keypad\"\nH: Handlers=event2\n\n"
                       + "I: Bus=0018 Vendor=0000\nN: Name=\"himax-touchscreen\"\nH: Handlers=event4\n";
        assertEquals("/dev/input/event4", TouchDaemon.parseTouchscreen(new BufferedReader(new StringReader(devices))));
        assertNull(TouchDaemon.parseTouchscreen(new BufferedReader(new StringReader("N: Name=\"keys\"\nH: Handlers=kbd event1\n"))));
    }
}
