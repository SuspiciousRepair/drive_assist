package com.geely.drivemem.controls;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** "It is dark around the car", from the cameras' light level. The levels
 * are the ones measured on the car on 2026-11-30. */
public class LightGateTest {
    private static final int DAY = 100, GARAGE = 64, NIGHT = 42;

    /** Readings of one level every 5 s for `seconds`; returns the new time. */
    private static long run(LightGate g, int level, long from, int seconds) {
        long t = from;
        for (int i = 0; i < seconds / 5; i++) { t += 5_000; g.update(level, t); }
        return t;
    }

    @Test public void nothingIsKnownBeforeTheFirstReading() {
        LightGate g = new LightGate();
        assertFalse(g.dark(1_000));
        assertTrue(g.stale(1_000));
        assertEquals(-1, g.level());
    }

    @Test public void daylightIsNotDark() {
        LightGate g = new LightGate();
        long t = run(g, DAY, 0, 600);
        assertFalse(g.dark(t));
    }

    @Test public void aGarageIsDarkAfterAMinute() {
        LightGate g = new LightGate();
        long t = run(g, DAY, 0, 120);
        t = run(g, GARAGE, t, 60);
        assertFalse("59 s is too soon", g.dark(t));
        assertTrue("the change is told once", g.update(GARAGE, t += 5_000));
        assertTrue(g.dark(t));
        assertFalse(g.update(GARAGE, t += 5_000));
    }

    @Test public void aBridgeDoesNotMakeItDark() {
        LightGate g = new LightGate();
        long t = run(g, DAY, 0, 60);
        for (int i = 0; i < 20; i++) {
            t = run(g, NIGHT, t, 30);      // the longest burst seen was 27 s
            t = run(g, DAY, t, 10);
        }
        assertFalse(g.dark(t));
    }

    @Test public void leavingTheGarageIsLightAfterTwentySeconds() {
        LightGate g = new LightGate();
        long t = run(g, GARAGE, 0, 120);
        assertTrue(g.dark(t));
        t = run(g, DAY, t, 20);
        assertTrue("19 s is too soon", g.dark(t));
        assertTrue(g.update(DAY, t += 5_000));
        assertFalse(g.dark(t));
    }

    @Test public void aLevelBetweenTheLimitsChangesNothing() {
        LightGate g = new LightGate();
        long t = run(g, 75, 0, 600);
        assertFalse(g.dark(t));
        t = run(g, GARAGE, t, 120);
        t = run(g, 75, t, 600);
        assertTrue(g.dark(t));
    }

    @Test public void aStreetLampAtNightDoesNotMakeItLight() {
        LightGate g = new LightGate();
        long t = run(g, NIGHT, 0, 120);
        for (int i = 0; i < 20; i++) {
            t = run(g, 90, t, 20);
            t = run(g, NIGHT, t, 20);
        }
        assertTrue(g.dark(t));
    }

    @Test public void noReadingsForAWhileIsNotDark() {
        LightGate g = new LightGate();
        long t = run(g, NIGHT, 0, 120);
        assertTrue(g.dark(t));
        assertTrue(g.dark(t + LightGate.STALE_MS));
        assertFalse(g.dark(t + LightGate.STALE_MS + 1));
        assertTrue(g.stale(t + LightGate.STALE_MS + 1));
    }

    @Test public void afterAGapTheWaitStartsAgain() {
        LightGate g = new LightGate();
        long t = run(g, NIGHT, 0, 120);
        t += 3_600_000;                    // the car slept
        g.update(NIGHT, t);
        assertFalse(g.dark(t));
        t = run(g, NIGHT, t, 60);
        assertTrue(g.dark(t));
    }

    @Test public void resetForgetsEveryReading() {
        LightGate g = new LightGate();
        for (long t = 0; t <= LightGate.DARK_HOLD_MS; t += 5_000L) g.update(30, t);
        assertTrue(g.dark(LightGate.DARK_HOLD_MS));
        g.reset();
        assertFalse(g.dark(LightGate.DARK_HOLD_MS));
        assertTrue(g.stale(LightGate.DARK_HOLD_MS));
        assertEquals(-1, g.level());
    }
}
