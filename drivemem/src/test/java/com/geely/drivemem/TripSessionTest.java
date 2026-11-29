package com.geely.drivemem;

import com.geely.drivemem.state.CarState;
import com.geely.drivemem.state.TripSession;
import com.geely.drivemem.util.Modes;

import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;

public class TripSessionTest {

    private static void shiftFromPark(int gear, long now) {
        TripSession.onGear(null, gear, now);
    }

    @Before
    public void setUp() {
        TripSession.resetForTesting();
    }

    // CarActor's EntityBus only calls onGear() when car.gear actually
    // changed (edge-triggered, not polled) -- the car reports a gear shift
    // once, not repeatedly while sitting in the same gear. A single real
    // reading must be enough to exit park; requiring a second one (as a
    // short-lived debounce here once did) left a driver who shifted P->D
    // and never touched the selector again stuck "parked" for the whole
    // drive. Caught 2026-09-24 on a real drive.
    @Test
    public void testSingleNonParkGearReadingExitsParkImmediately() {
        long t0 = 100_000L;
        TripSession.onGear(null, Modes.DRIVE_COMFORT, t0);
        assertTrue("A single real non-P reading must start the trip", TripSession.isTripActive());
        assertFalse("CarState must report driving (not parked)", CarState.isParked());
    }

    @Test
    public void testRepeatedSameGearReadingIsANoOp() {
        // CarActor never actually redelivers the same value (see EntityBus.ingest()),
        // but onGear() must stay safe if it ever did: a second call with the
        // identical gear is not a second edge.
        long t0 = 100_000L;
        TripSession.onGear(null, Modes.DRIVE_COMFORT, t0);
        TripSession.onGear(null, Modes.DRIVE_COMFORT, t0 + 1000L);
        assertTrue(TripSession.isTripActive());
        assertFalse(CarState.isParked());
    }

    @Test
    public void testQualificationFilterBoundaries() {
        // Distance threshold: MIN_TRIP_DISTANCE_KM = 0.1 km (100 meters)
        // Duration threshold: MIN_TRIP_DRIVE_DURATION_MS = 45_000 ms (45 seconds)

        // Neither threshold met: micro-trip discarded
        assertFalse(TripSession.isQualified(0.0, 0L));
        assertFalse(TripSession.isQualified(0.05, 20_000L));
        assertFalse(TripSession.isQualified(0.099, 44_999L));
        assertFalse(TripSession.isQualified(-1.0, 30_000L));

        // Distance threshold met alone (e.g. short, fast drive)
        assertTrue(TripSession.isQualified(0.1, 0L));
        assertTrue(TripSession.isQualified(0.1, 10_000L));
        assertTrue(TripSession.isQualified(0.5, 30_000L));
        assertTrue(TripSession.isQualified(12.5, 5_000L));

        // Duration threshold met alone (e.g. slow crawling/traffic)
        assertTrue(TripSession.isQualified(0.0, 45_000L));
        assertTrue(TripSession.isQualified(0.05, 45_000L));
        assertTrue(TripSession.isQualified(0.02, 60_000L));
        assertTrue(TripSession.isQualified(0.0, 120_000L));

        // Both thresholds met
        assertTrue(TripSession.isQualified(0.1, 45_000L));
        assertTrue(TripSession.isQualified(1.5, 180_000L));
    }

    @Test
    public void testDrivingDurationAccumulationAcrossSegments() {
        long t0 = 100_000L;
        // Shift Park -> Drive: initial trip start
        shiftFromPark(Modes.DRIVE_COMFORT, t0);
        assertTrue(TripSession.isTripActive());
        assertEquals(t0, TripSession.getActiveTripStartMs());
        assertFalse(TripSession.isParkGraceScheduled());

        // Drive for 25 seconds
        long t1 = t0 + 25_000L;
        assertEquals(25_000L, TripSession.getDrivingDurationMs(t1));

        // Shift Drive -> Park: enters 75s debounce grace period
        TripSession.onGear(null, Modes.GEAR_PARK_ADAPTED, t1);
        assertTrue("Trip must remain active during park grace period", TripSession.isTripActive());
        assertTrue("Park grace timer must be scheduled", TripSession.isParkGraceScheduled());
        assertEquals(25_000L, TripSession.getDrivingDurationMs());

        // 15 seconds spent in Park (at gate / driveway)
        long t2 = t1 + 15_000L;
        // Driving duration must NOT accumulate while parked
        assertEquals(25_000L, TripSession.getDrivingDurationMs(t2));

        // Shift Park -> Drive within grace period (e.g. gate opened)
        shiftFromPark(Modes.DRIVE_SPORT, t2);
        assertTrue(TripSession.isTripActive());
        assertFalse("Grace timer must be cancelled when shifting back to Drive", TripSession.isParkGraceScheduled());
        assertEquals("Trip start time must be preserved when stitching segments", t0, TripSession.getActiveTripStartMs());

        // Drive for another 25 seconds
        long t3 = t2 + 25_000L;
        assertEquals(50_000L, TripSession.getDrivingDurationMs(t3));

        // Shift Drive -> Park again
        TripSession.onGear(null, Modes.GEAR_PARK_ADAPTED, t3);
        assertTrue(TripSession.isTripActive());
        assertTrue(TripSession.isParkGraceScheduled());
        // Total driving duration = 25s + 25s = 50s
        assertEquals(50_000L, TripSession.getDrivingDurationMs());

        // Park grace period expires after 75s (t3 + 75_000)
        long t4 = t3 + TripSession.PARK_GRACE_PERIOD_MS;
        boolean qualified = TripSession.finalizeTrip(null, t4);
        assertTrue("50s cumulative driving duration must qualify trip", qualified);
        assertFalse("Trip must be inactive after finalization", TripSession.isTripActive());
        assertFalse(TripSession.isParkGraceScheduled());
    }

    // Owner, 2026-11-29: a trip is saved at the shift to Park, so it can be
    // opened and edited during the 75 s grace. Driving again inside the
    // grace takes the saved row back and the same trip goes on.
    @Test
    public void tripIsSavedAtParkAndTakenBackWhenDrivingResumes() {
        long[] c = TripSession.countingStoreForTesting();
        long t0 = 100_000L;
        shiftFromPark(Modes.DRIVE_COMFORT, t0);
        TripSession.setTestCurrentOdoKm(1002.0);
        TripSession.setTripStateForTesting(true, t0, 1000.0, 0L, 1L);

        long t1 = t0 + 300_000L;
        TripSession.onGear(null, Modes.GEAR_PARK_ADAPTED, t1);
        assertEquals("saved at the shift to Park", 1, c[0]);
        assertEquals("it ends at the shift to Park", t1, c[2]);
        assertTrue(TripSession.isTripWaiting());
        assertFalse("its row is in car.db: not an open trip for the readers", TripSession.isTripActive());
        assertTrue(TripSession.hasOpenTrip());
        assertTrue(TripSession.isParkGraceScheduled());

        long t2 = t1 + 20_000L;
        shiftFromPark(Modes.DRIVE_SPORT, t2);
        assertEquals("the saved row is taken back", 1, c[1]);
        assertFalse(TripSession.isTripWaiting());
        assertTrue(TripSession.isTripActive());
        assertEquals("same trip goes on", t0, TripSession.getActiveTripStartMs());

        long t3 = t2 + 60_000L;
        TripSession.onGear(null, Modes.GEAR_PARK_ADAPTED, t3);
        assertEquals(2, c[0]);
        assertEquals(t3, c[2]);

        assertTrue(TripSession.finalizeTrip(null, t3 + TripSession.PARK_GRACE_PERIOD_MS));
        assertEquals("the end of the grace writes nothing new", 2, c[0]);
        assertFalse(TripSession.hasOpenTrip());
        assertFalse(TripSession.isTripWaiting());
    }

    // An edit during the grace ends the trip: driving again is a new trip.
    @Test
    public void editDuringGraceEndsTheTrip() {
        long[] c = TripSession.countingStoreForTesting();
        long t0 = 100_000L;
        shiftFromPark(Modes.DRIVE_COMFORT, t0);
        TripSession.setTestCurrentOdoKm(1002.0);
        TripSession.setTripStateForTesting(true, t0, 1000.0, 0L, 1L);
        long t1 = t0 + 300_000L;
        TripSession.onGear(null, Modes.GEAR_PARK_ADAPTED, t1);
        assertTrue(TripSession.isTripWaiting());

        TripSession.endWaitingTrip(null);
        assertFalse(TripSession.hasOpenTrip());
        assertFalse(TripSession.isParkGraceScheduled());

        long t2 = t1 + 10_000L;
        shiftFromPark(Modes.DRIVE_SPORT, t2);
        assertEquals("the edited row stays", 0, c[1]);
        assertEquals(1, c[0]);
        assertEquals("a new trip", t2, TripSession.getActiveTripStartMs());
    }

    // A move too short to keep is not saved at Park: the grace decides, as before.
    @Test
    public void shortMoveIsNotSavedAtPark() {
        long[] c = TripSession.countingStoreForTesting();
        long t0 = 100_000L;
        shiftFromPark(Modes.DRIVE_COMFORT, t0);
        TripSession.setTestCurrentOdoKm(1000.0);
        TripSession.setTripStateForTesting(true, t0, 1000.0, 0L, 1L);
        TripSession.onGear(null, Modes.GEAR_PARK_ADAPTED, t0 + 8_000L);
        assertEquals(0, c[0]);
        assertFalse(TripSession.isTripWaiting());
        assertTrue(TripSession.isTripActive());
    }

    @Test
    public void testSplitTripDuringParkGraceStartsFreshNextTripOnNextEdge() {
        // Guards the fix for a real bug: Valet turned on while parked, then
        // driven with Valet forgotten on, then a brief stop (inside the 75s
        // Park grace) to turn Valet back off, then driving continued. Without
        // ValetSession.stop() splitting the open trip at that stop, the next
        // gear-out-of-park below would stitch onto the SAME trip (asserted
        // in testDrivingDurationAccumulationAcrossSegments) -- and the daily
        // view hides any trip whose start_ms falls inside the Valet interval,
        // so the driving done AFTER turning Valet off would vanish too.
        long t0 = 100_000L;
        shiftFromPark(Modes.DRIVE_COMFORT, t0);
        assertTrue(TripSession.isTripActive());

        long t1 = t0 + 25_000L;
        TripSession.onGear(null, Modes.GEAR_PARK_ADAPTED, t1); // brief stop
        assertTrue("Trip must still be open during the park grace", TripSession.isTripActive());
        assertTrue(TripSession.isParkGraceScheduled());

        // ValetSession.stop() calls splitTrip() right here, before the grace
        // period would otherwise let it merge with what comes next. Parked at
        // this instant, so -- unlike the still-driving case below -- no new
        // trip should open immediately; the next Park->Drive edge does that.
        TripSession.setTestCurrentOdoKm(1000.5);
        TripSession.setTripStateForTesting(true, t0, 1000.0, 25_000L, 1L);
        TripSession.splitTrip(null, t1);
        assertFalse("Trip must be closed, not left open", TripSession.isTripActive());
        assertFalse(TripSession.isParkGraceScheduled());

        // Driving resumes, still well inside what would have been the old
        // 75s grace window.
        long t2 = t1 + 10_000L;
        shiftFromPark(Modes.DRIVE_SPORT, t2);
        assertTrue(TripSession.isTripActive());
        assertEquals("A brand-new trip must start, not reuse the old start time",
            t2, TripSession.getActiveTripStartMs());
    }

    @Test
    public void testSplitTripWhileDrivingOpensFreshTripImmediately() {
        // Valet can also be turned off while genuinely still driving (easy to
        // forget it was left on). Here there is no upcoming Park->Drive edge
        // to start the next trip -- unlike the park-grace case above, splitTrip()
        // must open the new trip itself, right away, or the rest of the drive
        // goes completely untracked until the car eventually parks.
        long t0 = 200_000L;
        shiftFromPark(Modes.DRIVE_COMFORT, t0);
        assertTrue(TripSession.isTripActive());

        long t1 = t0 + 40_000L; // still driving, no Park edge in between
        TripSession.setTestCurrentOdoKm(2000.4);
        TripSession.setTripStateForTesting(true, t0, 2000.0, 40_000L, 1L);
        boolean qualified = TripSession.splitTrip(null, t1);
        assertTrue("40s/0.4km leg must qualify and be written out", qualified);

        assertTrue("A fresh trip must open immediately -- still driving, "
            + "no gear edge will ever arrive to do it", TripSession.isTripActive());
        assertEquals(t1, TripSession.getActiveTripStartMs());
        assertEquals(0L, TripSession.getDrivingDurationMs(t1));

        // Driving continues to accumulate normally on the new trip.
        long t2 = t1 + 15_000L;
        assertEquals(15_000L, TripSession.getDrivingDurationMs(t2));
    }

    @Test
    public void testMicroTripDiscardedBelowThresholds() {
        long t0 = 50_000L;
        // Park -> Drive
        shiftFromPark(Modes.DRIVE_ECO, t0);
        assertTrue(TripSession.isTripActive());

        // Move vehicle for only 8 seconds (e.g. reparking 5 meters)
        long t1 = t0 + 8_000L;
        TripSession.onGear(null, Modes.GEAR_PARK_ADAPTED, t1);
        assertTrue(TripSession.isTripActive());
        assertTrue(TripSession.isParkGraceScheduled());
        assertEquals(8_000L, TripSession.getDrivingDurationMs());

        // Simulate odometer showing 0 distance
        TripSession.setTestCurrentOdoKm(1234.0);
        TripSession.setTripStateForTesting(true, t0, 1234.0, 8_000L, 1L);

        // 75s grace period expires
        boolean qualified = TripSession.finalizeTrip(null, t1 + TripSession.PARK_GRACE_PERIOD_MS);
        assertFalse("8s driving and 0 distance must be discarded", qualified);
        assertFalse("Trip must be reset and inactive", TripSession.isTripActive());
        assertEquals(0L, TripSession.getActiveTripStartMs());
    }

    @Test
    public void testShortDriveQualifiesByDistance() {
        long t0 = 10_000L;
        shiftFromPark(Modes.DRIVE_COMFORT, t0);

        // Drive for only 20 seconds, but 300 meters (0.3 km)
        long t1 = t0 + 20_000L;
        TripSession.onGear(null, Modes.GEAR_PARK_ADAPTED, t1);
        assertEquals(20_000L, TripSession.getDrivingDurationMs());

        TripSession.setTestCurrentOdoKm(500.3);
        TripSession.setTripStateForTesting(true, t0, 500.0, 20_000L, 1L);

        boolean qualified = TripSession.finalizeTrip(null, t1 + TripSession.PARK_GRACE_PERIOD_MS);
        assertTrue("0.3 km drive must qualify even if duration < 45s", qualified);
        assertFalse(TripSession.isTripActive());
    }

    @Test
    public void testManeuveringGearTogglesDoNotTriggerParkEdge() {
        long t0 = 1_000L;
        // Park -> Drive
        shiftFromPark(Modes.DRIVE_COMFORT, t0);
        assertTrue(TripSession.isTripActive());

        // Shift D -> R (gear 3 or anything != Modes.GEAR_PARK_ADAPTED)
        int reverseGear = 3;
        TripSession.onGear(null, reverseGear, t0 + 5_000L);
        assertFalse("D -> R is not a park edge; grace timer must not be scheduled",
            TripSession.isParkGraceScheduled());
        assertTrue(TripSession.isTripActive());

        // Shift R -> D
        TripSession.onGear(null, Modes.DRIVE_SPORT, t0 + 10_000L);
        assertFalse(TripSession.isParkGraceScheduled());
        assertTrue(TripSession.isTripActive());
        assertEquals(10_000L, TripSession.getDrivingDurationMs(t0 + 10_000L));
    }

    @Test
    public void testNegativeClockJumpClampedToZero() {
        long t0 = 100_000L;
        shiftFromPark(Modes.DRIVE_COMFORT, t0);

        // Clock goes backwards (e.g. NTP sync)
        long tEarlier = t0 - 5_000L;
        TripSession.onGear(null, Modes.GEAR_PARK_ADAPTED, tEarlier);
        assertEquals("Negative interval must clamp to 0", 0L, TripSession.getDrivingDurationMs());
    }

    @Test
    public void testDuplicateParkEventsIgnored() {
        TripSession.onGear(null, Modes.GEAR_PARK_ADAPTED, 1000L);
        assertFalse(TripSession.isTripActive());
        assertFalse(TripSession.isParkGraceScheduled());

        TripSession.onGear(null, Modes.GEAR_PARK_ADAPTED, 2000L);
        assertFalse(TripSession.isTripActive());
        assertFalse(TripSession.isParkGraceScheduled());
    }

    // ---- replayAscentDescent: the crash-recovery ascent/descent replay ----
    // (reconstructs from telemetry_sample after a restart mid-trip — see the
    // 2026-09-12 lost-session incident TripSession's own header comment on
    // PREF_OPEN_START_MS describes)

    private static Object[] row(Integer gear, Double altitude) {
        return new Object[]{gear, altitude};
    }

    @Test
    public void testReplayAscentDescentClimbAndDescend() {
        Object[][] rows = {
            row(Modes.DRIVE_COMFORT, 100.0),
            row(Modes.DRIVE_COMFORT, 110.0),  // +10 climb
            row(Modes.DRIVE_COMFORT, 108.0),  // -2, within noise band: ignored, reference unmoved
            row(Modes.DRIVE_COMFORT, 95.0),   // -15 from 110 (unmoved reference): descend
        };
        double[] ad = TripSession.replayAscentDescent(rows);
        assertEquals(10.0, ad[0], 1e-9);
        assertEquals(15.0, ad[1], 1e-9);
    }

    @Test
    public void testReplayAscentDescentIgnoresNoiseBand() {
        Object[][] rows = {
            row(Modes.DRIVE_COMFORT, 50.0),
            row(Modes.DRIVE_COMFORT, 52.0),   // +2: within 3m noise band
            row(Modes.DRIVE_COMFORT, 49.0),   // -3 from original 50 reference (still unmoved): within band (not < -3)
        };
        double[] ad = TripSession.replayAscentDescent(rows);
        assertEquals(0.0, ad[0], 1e-9);
        assertEquals(0.0, ad[1], 1e-9);
    }

    @Test
    public void testReplayAscentDescentSkipsParkedSamplesWithoutResettingReference() {
        Object[][] rows = {
            row(Modes.DRIVE_COMFORT, 100.0),
            row(Modes.GEAR_PARK_ADAPTED, 250.0),  // parked: ignored entirely, even though altitude jumped
            row(Modes.DRIVE_COMFORT, 112.0),      // +12 from the pre-park reference (100), not from 250
        };
        double[] ad = TripSession.replayAscentDescent(rows);
        assertEquals(12.0, ad[0], 1e-9);
        assertEquals(0.0, ad[1], 1e-9);
    }

    @Test
    public void testReplayAscentDescentSkipsNullGearAndAltitude() {
        Object[][] rows = {
            row(Modes.DRIVE_COMFORT, 100.0),
            row(null, 200.0),
            row(Modes.DRIVE_COMFORT, null),
            row(Modes.DRIVE_COMFORT, 130.0),  // +30 from 100 (nulls skipped, reference unmoved)
        };
        double[] ad = TripSession.replayAscentDescent(rows);
        assertEquals(30.0, ad[0], 1e-9);
        assertEquals(0.0, ad[1], 1e-9);
    }

    private static Object[] row(Integer gear, Double altitude, Double odoKm) {
        return new Object[]{gear, altitude, odoKm};
    }

    @Test
    public void testReplayAscentDescentSkipsAGpsJumpAndTheWayBack() {
        // 2026-11-23: GPS height went up 150 m with the car stopped, then
        // came back. Neither step is a climb.
        Object[][] rows = {
            row(Modes.DRIVE_COMFORT, 783.0, 7069.5),
            row(Modes.DRIVE_COMFORT, 933.0, 7069.5),
            row(Modes.DRIVE_COMFORT, 820.0, 7069.6),
            row(Modes.DRIVE_COMFORT, 812.0, 7069.6),   // -8: a real step from 820
        };
        double[] ad = TripSession.replayAscentDescent(rows);
        assertEquals(0.0, ad[0], 1e-9);
        assertEquals(8.0, ad[1], 1e-9);
    }

    @Test
    public void testReplayAscentDescentKeepsALongClimb() {
        // +197 m over 3.4 km (a tunnel): 6 %, a road.
        Object[][] rows = {
            row(Modes.DRIVE_COMFORT, 50.0, 100.0),
            row(Modes.DRIVE_COMFORT, 247.0, 103.4),
        };
        double[] ad = TripSession.replayAscentDescent(rows);
        assertEquals(197.0, ad[0], 1e-9);
    }

    @Test
    public void testReplayAscentDescentWithoutOdometerCountsAsBefore() {
        Object[][] rows = {
            row(Modes.DRIVE_COMFORT, 783.0, null),
            row(Modes.DRIVE_COMFORT, 933.0, 7069.5),
        };
        double[] ad = TripSession.replayAscentDescent(rows);
        assertEquals(150.0, ad[0], 1e-9);
    }

    @Test
    public void testReplayAscentDescentSkipsTheWarmUp() {
        // The first 90 s: GPS height still settling, 75 m too high.
        long start = 1_000_000L;
        Object[][] rows = {
            new Object[]{Modes.DRIVE_COMFORT, 816.0, 100.0, start + 5_000L},
            new Object[]{Modes.DRIVE_COMFORT, 760.0, 100.4, start + 60_000L},
            new Object[]{Modes.DRIVE_COMFORT, 742.0, 100.8, start + 95_000L},
            new Object[]{Modes.DRIVE_COMFORT, 750.0, 101.2, start + 125_000L},
        };
        double[] ad = TripSession.replayAscentDescent(rows, start);
        assertEquals(8.0, ad[0], 1e-9);
        assertEquals(0.0, ad[1], 1e-9);
    }

    @Test
    public void testReplayAscentDescentEmpty() {
        double[] ad = TripSession.replayAscentDescent(new Object[0][]);
        assertEquals(0.0, ad[0], 1e-9);
        assertEquals(0.0, ad[1], 1e-9);
    }

    // ---- replayDrivingMs: the driving time of a trip recovered after a restart ----

    private static final long D = Modes.DRIVE_COMFORT, P = Modes.GEAR_PARK_ADAPTED;

    private static long[] at(long sec, long gear) {
        return new long[]{sec * 1000, gear};
    }

    @Test
    public void testReplayDrivingCountsTheWholeDriveAndTheRestart() {
        long[][] rows = {at(30, D), at(60, D), at(90, D)};
        // 90 s of samples, then 10 s with the app down.
        assertEquals(100_000L, TripSession.replayDrivingMs(0, 100_000L, rows));
    }

    @Test
    public void testReplayDrivingLeavesOutTheTimeInPark() {
        long[][] rows = {at(30, D), at(60, P), at(90, P), at(120, D), at(150, D)};
        // 0-60 driving, 60-120 in Park, 120-160 driving.
        assertEquals(100_000L, TripSession.replayDrivingMs(0, 160_000L, rows));
    }

    @Test
    public void testReplayDrivingLeavesOutALongHole() {
        long[][] rows = {at(30, D), at(30 + 2 * 3600, D)};
        // The car slept for two hours with the trip open: not driving time.
        assertEquals(40_000L, TripSession.replayDrivingMs(0, (40 + 2 * 3600) * 1000L, rows));
    }

    @Test
    public void testReplayDrivingRowWithNoGearKeepsTheGearBefore() {
        long[][] rows = {at(30, P), at(60, TripSession.GEAR_UNKNOWN), at(90, D), at(120, TripSession.GEAR_UNKNOWN)};
        // 0-30 driving, 30-90 in Park (the unknown row stays parked), 90-150 driving.
        assertEquals(90_000L, TripSession.replayDrivingMs(0, 150_000L, rows));
    }

    @Test
    public void testReplayDrivingWithNoSamples() {
        assertEquals(60_000L, TripSession.replayDrivingMs(0, 60_000L, new long[0][]));
        assertEquals(0L, TripSession.replayDrivingMs(0, 3_600_000L, new long[0][]));
    }

    @Test
    public void testReplayDrivingStoppedInParkWhenTheAppDied() {
        long[][] rows = {at(30, D), at(60, P)};
        assertEquals(60_000L, TripSession.replayDrivingMs(0, 90_000L, rows));
    }
}
