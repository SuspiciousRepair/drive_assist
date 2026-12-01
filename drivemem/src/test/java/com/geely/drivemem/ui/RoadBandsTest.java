package com.geely.drivemem.ui;

import org.junit.Test;

import static org.junit.Assert.*;

public class RoadBandsTest {
    private static final double NA = Double.NaN;

    @Test public void noRoughnessAtAllMeansNoRoadColours() {
        assertNull(RoadBands.values(new double[]{NA, NA}, new double[]{NA, NA}, new double[]{50, 50}));
        assertNull(RoadBands.values(new double[0], new double[0], new double[0]));
    }

    @Test public void eachPointGetsItsBandAndGapsStayNoData() {
        double[] v = RoadBands.values(
            new double[]{0.2, NA, 2.0, 0.2},
            new double[]{0.5, NA, 2.0, 5.0},
            new double[]{60, 60, 60, 60});
        assertEquals("smooth", 0, RouteGeometry.band(v[0], RoadBands.LIMITS));
        assertEquals("no data", 4, RouteGeometry.band(v[1], RoadBands.LIMITS));
        assertEquals("rough: score 38", 3, RouteGeometry.band(v[2], RoadBands.LIMITS));
        assertEquals("a bump strike", 3, RouteGeometry.band(v[3], RoadBands.LIMITS));
    }

    @Test public void oneLabelPerBand() {
        assertEquals(RoadBands.LIMITS.length + 1, RoadBands.LABELS.length);
    }
}
