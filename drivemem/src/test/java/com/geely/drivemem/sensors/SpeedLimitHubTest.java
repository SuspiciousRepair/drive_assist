package com.geely.drivemem.sensors;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class SpeedLimitHubTest {

    /** Limit 60 south of -23.59, none north of it. */
    private static final SpeedLimitHub.Lookup ROAD = (lat, lon, bearing) -> lat < -23.59 ? 60 : 0;

    @Test public void foundLimitIsShown() {
        SpeedLimitHub.Tracker t = new SpeedLimitHub.Tracker();
        assertEquals(60, t.update(ROAD, -23.60, -46.6, 50, 0, 5));
    }

    @Test public void slowOrInaccurateFixesKeepTheValue() {
        SpeedLimitHub.Tracker t = new SpeedLimitHub.Tracker();
        t.update(ROAD, -23.60, -46.6, 50, 0, 5);
        // Stopped at a light, far past the road's end: heading is noise, keep.
        assertEquals(60, t.update(ROAD, -23.50, -46.6, 2, 0, 5));
        // A bad fix near the last match does not clear it either.
        assertEquals(60, t.update(ROAD, -23.6005, -46.6, 50, 0, 80));
        assertEquals(60, t.update(ROAD, -23.6005, -46.6, 50, 0, Double.NaN));
    }

    @Test public void shortGapKeepsTheLastLimitLongGapClearsIt() {
        SpeedLimitHub.Tracker t = new SpeedLimitHub.Tracker();
        t.update(ROAD, -23.5901, -46.6, 50, 0, 5);
        // ~100 m on, no road found: still 60.
        assertEquals(60, t.update(ROAD, -23.5892, -46.6, 50, 0, 5));
        // ~300 m from the last match: none.
        assertEquals(0, t.update(ROAD, -23.5874, -46.6, 50, 0, 5));
        // And it stays none until a road is found again.
        assertEquals(0, t.update(ROAD, -23.5875, -46.6, 50, 0, 5));
        assertEquals(60, t.update(ROAD, -23.6, -46.6, 50, 0, 5));
    }

    @Test public void noTileYetBehavesLikeNoRoad() {
        SpeedLimitHub.Tracker t = new SpeedLimitHub.Tracker();
        assertEquals(0, t.update(null, -23.6, -46.6, 50, 0, 5));
        t.update(ROAD, -23.6, -46.6, 50, 0, 5);
        assertEquals(60, t.update(null, -23.6, -46.6, 50, 0, 5));
    }

    @Test public void newRoadReplacesTheOldLimit() {
        SpeedLimitHub.Tracker t = new SpeedLimitHub.Tracker();
        t.update(ROAD, -23.6, -46.6, 50, 0, 5);
        // Another road must win two fixes in a row.
        assertEquals(60, t.update((la, lo, b) -> 90, -23.6, -46.6, 50, 0, 5));
        assertEquals(90, t.update((la, lo, b) -> 90, -23.6, -46.6, 50, 0, 5));
    }

    @Test public void nameGoesWithTheLimit() {
        SpeedLimitHub.Lookup named = new SpeedLimitHub.Lookup() {
            @Override public int limitAt(double la, double lo, double b) { return la < -23.59 ? 60 : 0; }
            @Override public String nameAt(double la, double lo, double b) { return la < -23.59 ? "Rua A" : null; }
        };
        SpeedLimitHub.Tracker t = new SpeedLimitHub.Tracker();
        t.update(named, -23.5901, -46.6, 50, 0, 5);
        assertEquals("Rua A", t.name());
        // Kept with the limit over a short gap, gone with it.
        t.update(named, -23.5892, -46.6, 50, 0, 5);
        assertEquals("Rua A", t.name());
        t.update(named, -23.5874, -46.6, 50, 0, 5);
        assertEquals(null, t.name());
    }

    @Test public void aTurnDropsTheKeptLimitAtOnce() {
        SpeedLimitHub.Tracker t = new SpeedLimitHub.Tracker();
        t.update(ROAD, -23.5901, -46.6, 50, 0, 5);          // north on the road
        // ~100 m on, no road found, still going north: kept.
        assertEquals(60, t.update(ROAD, -23.5892, -46.6, 50, 10, 5));
        // Same place, turned east (a T onto a road with no limit): gone.
        assertEquals(0, t.update(ROAD, -23.5892, -46.6, 50, 90, 5));
        assertEquals(null, t.name());
    }

    @Test public void unknownHeadingKeepsTheOldRule() {
        SpeedLimitHub.Tracker t = new SpeedLimitHub.Tracker();
        t.update(ROAD, -23.5901, -46.6, 50, Double.NaN, 5);
        assertEquals(60, t.update(ROAD, -23.5892, -46.6, 50, 90, 5));
    }

    @Test public void resetClearsTheLimit() {
        SpeedLimitHub.Tracker t = new SpeedLimitHub.Tracker();
        t.update(ROAD, -23.6, -46.6, 50, 0, 5);
        t.reset();
        assertEquals(0, t.update(ROAD, -23.6, -46.6, 2, 0, 5));
    }

    /** A T: the left arm (50, "Left") lies west of lon -46.6, the right arm
     * (40, "Right") east of it. A fix just after a right turn is old and
     * still lies on the left arm's side; the place 2 s on is on the right. */
    @Test public void afterATurnTheRoadAheadWins() {
        SpeedLimitHub.Lookup tee = new SpeedLimitHub.Lookup() {
            @Override public int limitAt(double la, double lo, double b) { return lo < -46.6 ? 50 : 40; }
            @Override public String nameAt(double la, double lo, double b) { return lo < -46.6 ? "Left" : "Right"; }
        };
        SpeedLimitHub.Tracker t = new SpeedLimitHub.Tracker();
        // 5 m west of the junction, heading east at 30 km/h: 2 s on is ~17 m east.
        assertEquals(40, t.update(tee, -23.6, -46.60005, 30, 90, 5));
        assertEquals("Right", t.name());
    }

    @Test public void nothingAheadFallsBackToTheFix() {
        // Road ends just north of the car: the fix's own road still shows.
        SpeedLimitHub.Tracker t = new SpeedLimitHub.Tracker();
        assertEquals(60, t.update(ROAD, -23.59005, -46.6, 50, 0, 5));
    }

    @Test public void aheadIsSpeedTimesTwoSeconds() {
        double[] p = SpeedLimitHub.Tracker.ahead(-23.6, -46.6, 36, 0);
        assertEquals(20.0, LocationHub.distanceM(-23.6, -46.6, p[0], p[1]), 0.5);
        assertEquals(-46.6, p[1], 1e-9);
        double[] same = SpeedLimitHub.Tracker.ahead(-23.6, -46.6, 36, Double.NaN);
        assertEquals(-23.6, same[0], 0);
    }

    @Test public void twoRoadsSideBySideDoNotFlap() {
        SpeedLimitHub.Tracker t = new SpeedLimitHub.Tracker();
        SpeedLimitHub.Lookup express = (la, lo, b) -> 90, local = (la, lo, b) -> 60;
        t.update(express, -23.6, -46.6, 50, 0, 5);
        // The other carriageway wins one fix now and then: nothing changes.
        assertEquals(90, t.update(local, -23.6, -46.6, 50, 0, 5));
        assertEquals(90, t.update(express, -23.6, -46.6, 50, 0, 5));
        assertEquals(90, t.update(local, -23.6, -46.6, 50, 0, 5));
        assertEquals(90, t.update(express, -23.6, -46.6, 50, 0, 5));
    }

    @Test public void aPoorFixFarFromTheLastMatchClearsTheLimit() {
        SpeedLimitHub.Tracker t = new SpeedLimitHub.Tracker();
        t.update(ROAD, -23.6, -46.6, 50, 0, 5);
        // Near: kept. ~1 km on with a poor fix (a tunnel's end): gone.
        assertEquals(60, t.update(ROAD, -23.6005, -46.6, 50, 0, 80));
        assertEquals(0, t.update(ROAD, -23.61, -46.6, 50, 0, 80));
    }
}
