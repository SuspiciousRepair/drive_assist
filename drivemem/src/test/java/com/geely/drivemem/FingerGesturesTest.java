package com.geely.drivemem;

import com.geely.drivemem.gesture.FingerGestures;

import org.junit.Test;
import static org.junit.Assert.*;
import static com.geely.drivemem.gesture.FingerGestures.*;

// Multi-finger gestures: 3-finger swipes, 4-finger sideways swipes, 4/5-finger taps.
public class FingerGesturesTest {
    static final int H = 1080;   // the panel height in px
    static final int NEED = Math.round(H * 0.12f);

    /** Lands `fingers` fingers at (x, y), at time t, one after another. */
    private static FingerGestures land(int fingers, float x, float y, long t) {
        FingerGestures g = new FingerGestures();
        assertEquals(PASS, g.feed(ACTION_DOWN, 1, x, y, H, t));
        assertEquals(PASS, g.feed(ACTION_POINTER_DOWN, 2, x, y, H, t + 5));
        if (fingers >= 3) assertEquals(CLAIM, g.feed(ACTION_POINTER_DOWN, 3, x, y, H, t + 10));
        for (int n = 4; n <= fingers; n++) assertEquals(SWALLOW, g.feed(ACTION_POINTER_DOWN, n, x, y, H, t + 5L * n));
        return g;
    }

    /** Lifts all `fingers` at (x, y), at time t; returns the last result. */
    private static int lift(FingerGestures g, int fingers, float x, float y, long t) {
        for (int n = fingers; n >= 2; n--) assertEquals(SWALLOW, g.feed(ACTION_POINTER_UP, n, x, y, H, t));
        return g.feed(ACTION_UP, 1, x, y, H, t + 5);
    }

    @Test public void threeFingersFourWays() {
        assertEquals(SWIPE3_UP, land(3, 900, 700, 0).feed(ACTION_MOVE, 3, 900, 700 - NEED - 1, H, 100));
        assertEquals(SWIPE3_DOWN, land(3, 900, 300, 0).feed(ACTION_MOVE, 3, 900, 300 + NEED + 1, H, 100));
        assertEquals(SWIPE3_RIGHT, land(3, 900, 500, 0).feed(ACTION_MOVE, 3, 900 + NEED + 1, 500, H, 100));
        assertEquals(SWIPE3_LEFT, land(3, 900, 500, 0).feed(ACTION_MOVE, 3, 900 - NEED - 1, 500, H, 100));
    }

    @Test public void oneSwipeIsOneStepAndTheTouchStaysOurs() {
        FingerGestures g = land(3, 900, 700, 0);
        assertEquals(SWALLOW, g.feed(ACTION_MOVE, 3, 900, 700 - NEED + 5, H, 50));   // not far enough yet
        assertEquals(SWIPE3_UP, g.feed(ACTION_MOVE, 3, 900, 700 - NEED - 1, H, 100));
        assertEquals(SWALLOW, g.feed(ACTION_MOVE, 3, 900, 100, H, 200));
        assertTrue(g.claimed());
        assertEquals(SWALLOW, lift(g, 3, 900, 100, 300));
        assertFalse(g.claimed());
    }

    // The longer axis of the move decides.
    @Test public void aSlantedSwipeGoesToItsLongerAxis() {
        assertEquals(SWIPE3_RIGHT, land(3, 900, 500, 0).feed(ACTION_MOVE, 3, 1400, 350, H, 100));
        assertEquals(SWIPE3_UP, land(3, 900, 500, 0).feed(ACTION_MOVE, 3, 1000, 300, H, 100));
    }

    @Test public void oneAndTwoFingersAreNeverOurs() {
        FingerGestures g = new FingerGestures();
        assertEquals(PASS, g.feed(ACTION_DOWN, 1, 900, 700, H, 0));
        assertEquals(PASS, g.feed(ACTION_MOVE, 1, 900, 100, H, 50));
        assertEquals(PASS, g.feed(ACTION_POINTER_DOWN, 2, 900, 100, H, 60));
        assertEquals(PASS, g.feed(ACTION_MOVE, 2, 900, 900, H, 100));
        assertEquals(PASS, g.feed(ACTION_POINTER_UP, 2, 900, 900, H, 150));
        assertEquals(PASS, g.feed(ACTION_UP, 1, 900, 900, H, 160));
        assertFalse(g.claimed());
    }

    @Test public void fourFingersSideways() {
        assertEquals(SWIPE4_RIGHT, land(4, 900, 500, 0).feed(ACTION_MOVE, 4, 900 + NEED + 1, 500, H, 100));
        assertEquals(SWIPE4_LEFT, land(4, 900, 500, 0).feed(ACTION_MOVE, 4, 900 - NEED - 1, 500, H, 100));
    }

    @Test public void fourFingersUpDownDoNothing() {
        FingerGestures g = land(4, 900, 700, 0);
        assertEquals(SWALLOW, g.feed(ACTION_MOVE, 4, 900, 100, H, 100));
        assertEquals(SWALLOW, lift(g, 4, 900, 100, 200));   // it moved: not a tap either
    }

    // A fourth finger makes it a 4-finger touch: the 3-finger swipe is gone.
    @Test public void aFourthFingerIsNotAThreeFingerSwipe() {
        FingerGestures g = land(4, 900, 700, 0);
        assertEquals(SWALLOW, g.feed(ACTION_POINTER_UP, 4, 900, 700, H, 50));
        assertEquals(SWALLOW, g.feed(ACTION_MOVE, 3, 900, 100, H, 100));
    }

    @Test public void fourAndFiveFingerTaps() {
        assertEquals(TAP4, lift(land(4, 900, 500, 0), 4, 900, 500, 200));
        assertEquals(TAP5, lift(land(5, 900, 500, 0), 5, 900, 500, 200));
    }

    @Test public void aTapMayDriftALittle() {
        FingerGestures g = land(4, 900, 500, 0);
        assertEquals(SWALLOW, g.feed(ACTION_MOVE, 4, 920, 510, H, 100));
        assertEquals(TAP4, lift(g, 4, 920, 510, 200));
    }

    @Test public void aSlowOrMovingTapIsNoTap() {
        assertEquals(SWALLOW, lift(land(4, 900, 500, 0), 4, 900, 500, 900));   // too slow
        FingerGestures g = land(5, 900, 500, 0);
        assertEquals(SWALLOW, g.feed(ACTION_MOVE, 5, 900, 600, H, 100));       // moved 100 px
        assertEquals(SWALLOW, lift(g, 5, 900, 600, 200));
    }

    // Lifting a finger moves the mean of the rest: no tap is spoiled by it.
    @Test public void theLiftDoesNotSpoilATap() {
        FingerGestures g = land(4, 900, 500, 0);
        assertEquals(SWALLOW, g.feed(ACTION_POINTER_UP, 4, 900, 500, H, 150));
        assertEquals(SWALLOW, g.feed(ACTION_MOVE, 3, 900, 300, H, 160));
        assertEquals(TAP4, lift(g, 3, 900, 300, 200));
    }

    @Test public void threeFingersTappedIsNothing() {
        assertEquals(SWALLOW, lift(land(3, 900, 500, 0), 3, 900, 500, 200));
    }

    @Test public void sixFingersIsNothing() {
        FingerGestures g = land(5, 900, 500, 0);
        assertEquals(SWALLOW, g.feed(ACTION_POINTER_DOWN, 6, 900, 500, H, 40));
        assertEquals(SWALLOW, lift(g, 6, 900, 500, 200));
    }

    @Test public void aCancelEndsIt() {
        FingerGestures g = land(4, 900, 700, 0);
        assertEquals(SWALLOW, g.feed(ACTION_CANCEL, 4, 900, 700, H, 100));
        assertFalse(g.claimed());
    }

    @Test public void theNextTouchStartsClean() {
        FingerGestures g = land(3, 900, 700, 0);
        assertEquals(SWIPE3_UP, g.feed(ACTION_MOVE, 3, 900, 400, H, 100));
        lift(g, 3, 900, 400, 200);
        assertEquals(PASS, g.feed(ACTION_DOWN, 1, 900, 400, H, 1000));
        assertEquals(PASS, g.feed(ACTION_POINTER_DOWN, 2, 900, 400, H, 1005));
        assertEquals(CLAIM, g.feed(ACTION_POINTER_DOWN, 3, 900, 400, H, 1010));
        assertEquals(SWIPE3_DOWN, g.feed(ACTION_MOVE, 3, 900, 700, H, 1100));
    }

    @Test public void noHeightNoSwipe() {
        assertEquals(SWALLOW, land(3, 900, 700, 0).feed(ACTION_MOVE, 3, 900, 100, 0, 100));
    }

    @Test public void namesRoundTrip() {
        for (int r = SWIPE3_UP; r <= TAP5; r++) {
            assertTrue(isGesture(r));
            assertEquals(r, fromName(name(r)));
        }
        assertFalse(isGesture(SWALLOW));
        assertEquals(PASS, fromName("nonsense"));
    }
}
