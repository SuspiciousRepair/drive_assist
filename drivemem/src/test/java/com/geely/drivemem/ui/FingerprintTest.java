package com.geely.drivemem.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import com.geely.drivemem.sensors.DailyStatsProvider;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The Stats page skips its 30 s redraw when the fingerprint of the new load
 * equals the one on the screen. So: same data = same number, and any change
 * deep inside = another number. */
public class FingerprintTest {
    static class Base { long startMs = 5; }
    static class Box extends Base {
        double km = 1.5;
        String label = "a";
        double[] lat = {1, 2, Double.NaN};
        List<Object> items = new ArrayList<>(Arrays.asList(1L, "x", null));
        Box inner;
        transient long note;
    }

    @Test public void sameDataInNewObjectsGivesTheSameNumber() {
        Box a = new Box(), b = new Box();
        a.inner = new Box(); b.inner = new Box();
        assertEquals(Fingerprint.of(a), Fingerprint.of(b));
    }

    @Test public void aChangeDeepInsideGivesAnotherNumber() {
        long base = Fingerprint.of(new Box());
        Box b = new Box(); b.km = 1.6;
        assertNotEquals(base, Fingerprint.of(b));
        b = new Box(); b.lat[1] = 2.1;
        assertNotEquals(base, Fingerprint.of(b));
        b = new Box(); b.items.set(1, "y");
        assertNotEquals(base, Fingerprint.of(b));
        b = new Box(); b.startMs = 6;   // a field of the parent class
        assertNotEquals(base, Fingerprint.of(b));
        b = new Box(); b.inner = new Box();
        assertNotEquals(base, Fingerprint.of(b));
    }

    @Test public void aTransientFieldDoesNotCount() {
        Box b = new Box(); b.note = 99;
        assertEquals(Fingerprint.of(new Box()), Fingerprint.of(b));
    }

    @Test public void aSkippedObjectDoesNotCount() {
        Box a = new Box(), b = new Box();
        b.items.set(1, "y");
        assertEquals(Fingerprint.ofSkipping(a.items, a), Fingerprint.ofSkipping(b.items, b));
        b.km = 9;
        assertNotEquals(Fingerprint.ofSkipping(a.items, a), Fingerprint.ofSkipping(b.items, b));
    }

    @Test public void aStatsSessionCountsByItsValues() {
        assertEquals(Fingerprint.of(trip(12.0)), Fingerprint.of(trip(12.0)));
        assertNotEquals(Fingerprint.of(trip(12.0)), Fingerprint.of(trip(12.1)));
    }

    private static DailyStatsProvider.DriveSession trip(double km) {
        return new DailyStatsProvider.DriveSession(7, 1_000_000L, 2_000_000L, km, 80, 70, 0, 0, 0, 2.0, 16.0);
    }
}
