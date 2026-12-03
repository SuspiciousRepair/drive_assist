package com.geely.drivemem.sensors;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class SpeedLimitIndexTest {

    private static Map<String, String> tags(String... kv) {
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    /** Small test town, about 1 km across, near São Paulo:
     * A: two-way, 60, runs north at lon -46.600.
     * B: one-way motorway, 100, runs north at lon -46.590.
     * C: two-way, 80 going east, 50 going west, at lat -23.580.
     * D: no limit.
     * E: one-way against its point order (oneway=-1), 30, so only westbound. */
    private static SpeedLimitIndex town() {
        SpeedLimitIndex.Builder b = new SpeedLimitIndex.Builder();
        b.onWay(tags("highway", "primary", "maxspeed", "60"),
            new double[]{-23.600, -23.595, -23.590}, new double[]{-46.600, -46.600, -46.600});
        b.onWay(tags("highway", "motorway", "maxspeed", "100"),
            new double[]{-23.600, -23.590}, new double[]{-46.590, -46.590});
        b.onWay(tags("highway", "secondary", "maxspeed:forward", "80", "maxspeed:backward", "50"),
            new double[]{-23.580, -23.580}, new double[]{-46.600, -46.590});
        b.onWay(tags("highway", "tertiary"),
            new double[]{-23.575, -23.575}, new double[]{-46.600, -46.590});
        b.onWay(tags("highway", "tertiary", "maxspeed", "30", "oneway", "-1"),
            new double[]{-23.570, -23.570}, new double[]{-46.600, -46.590});
        return b.build();
    }

    @Test public void parsesOsmMaxspeedValues() {
        assertEquals(80, SpeedLimitIndex.parseMaxspeed("80"));
        assertEquals(80, SpeedLimitIndex.parseMaxspeed(" 80 km/h"));
        assertEquals(60, SpeedLimitIndex.parseMaxspeed("60kmh"));
        assertEquals(80, SpeedLimitIndex.parseMaxspeed("50 mph"));
        assertEquals(0, SpeedLimitIndex.parseMaxspeed("BR:urban"));
        assertEquals(0, SpeedLimitIndex.parseMaxspeed("none"));
        assertEquals(0, SpeedLimitIndex.parseMaxspeed("walk"));
        assertEquals(0, SpeedLimitIndex.parseMaxspeed("signals"));
        assertEquals(0, SpeedLimitIndex.parseMaxspeed("60;80"));
        assertEquals(0, SpeedLimitIndex.parseMaxspeed("2"));
        assertEquals(0, SpeedLimitIndex.parseMaxspeed("999"));
        assertEquals(0, SpeedLimitIndex.parseMaxspeed(""));
        assertEquals(0, SpeedLimitIndex.parseMaxspeed(null));
    }

    @Test public void onewayFollowsOsmDefaults() {
        assertEquals(1, SpeedLimitIndex.onewayOf(tags("highway", "motorway")));
        assertEquals(1, SpeedLimitIndex.onewayOf(tags("highway", "motorway_link")));
        assertEquals(0, SpeedLimitIndex.onewayOf(tags("highway", "motorway", "oneway", "no")));
        assertEquals(1, SpeedLimitIndex.onewayOf(tags("highway", "primary", "junction", "roundabout")));
        assertEquals(1, SpeedLimitIndex.onewayOf(tags("highway", "primary", "oneway", "yes")));
        assertEquals(-1, SpeedLimitIndex.onewayOf(tags("highway", "primary", "oneway", "-1")));
        assertEquals(0, SpeedLimitIndex.onewayOf(tags("highway", "primary")));
    }

    @Test public void twoWayRoadGivesItsLimitBothWays() {
        SpeedLimitIndex idx = town();
        // About 5 m east of road A.
        assertEquals(60, idx.limitAt(-23.597, -46.59995, 0));
        assertEquals(60, idx.limitAt(-23.597, -46.59995, 180));
        assertEquals(60, idx.limitAt(-23.597, -46.59995, 15));
        assertEquals(60, idx.limitAt(-23.597, -46.59995, Double.NaN));
    }

    @Test public void crossingHeadingIsNotOnTheRoad() {
        assertEquals(0, town().limitAt(-23.597, -46.59995, 90));
    }

    @Test public void tooFarFromAnyRoadGivesNone() {
        SpeedLimitIndex idx = town();
        // About 40 m west of road A.
        assertEquals(0, idx.limitAt(-23.597, -46.6004, 0));
        // Between A and B, ~500 m from each.
        assertEquals(0, idx.limitAt(-23.597, -46.595, 0));
    }

    @Test public void onewayMotorwayOnlyAlongItsDirection() {
        SpeedLimitIndex idx = town();
        assertEquals(100, idx.limitAt(-23.597, -46.59005, 0));
        assertEquals(0, idx.limitAt(-23.597, -46.59005, 180));
        assertEquals(100, idx.limitAt(-23.597, -46.59005, Double.NaN));
    }

    @Test public void forwardAndBackwardLimitsFollowTheHeading() {
        SpeedLimitIndex idx = town();
        assertEquals(80, idx.limitAt(-23.58004, -46.595, 90));
        assertEquals(50, idx.limitAt(-23.58004, -46.595, 270));
        // Heading unknown and the two differ: no answer.
        assertEquals(0, idx.limitAt(-23.58004, -46.595, Double.NaN));
    }

    @Test public void reverseOnewayOnlyAgainstItsPointOrder() {
        SpeedLimitIndex idx = town();
        assertEquals(30, idx.limitAt(-23.57004, -46.595, 270));
        assertEquals(0, idx.limitAt(-23.57004, -46.595, 90));
    }

    @Test public void roadWithoutLimitIsLeftOut() {
        SpeedLimitIndex idx = town();
        assertEquals(4, idx.wayCount());
        assertEquals(0, idx.limitAt(-23.57504, -46.595, 90));
    }

    @Test public void nearestRoadWins() {
        SpeedLimitIndex.Builder b = new SpeedLimitIndex.Builder();
        // Two parallel two-way roads 20 m apart (~0.0002 deg of longitude).
        b.onWay(tags("maxspeed", "40"), new double[]{-23.60, -23.59}, new double[]{-46.6000, -46.6000});
        b.onWay(tags("maxspeed", "90"), new double[]{-23.60, -23.59}, new double[]{-46.5998, -46.5998});
        SpeedLimitIndex idx = b.build();
        assertEquals(40, idx.limitAt(-23.595, -46.59995, 0));
        assertEquals(90, idx.limitAt(-23.595, -46.59985, 0));
    }

    @Test public void builderDropsMissingPointsAndShortWays() {
        SpeedLimitIndex.Builder b = new SpeedLimitIndex.Builder();
        b.onWay(tags("maxspeed", "70"), new double[]{Double.NaN, -23.60, -23.59, Double.NaN},
            new double[]{Double.NaN, -46.60, -46.60, Double.NaN});
        b.onWay(tags("maxspeed", "70"), new double[]{-23.50, Double.NaN}, new double[]{-46.50, Double.NaN});
        SpeedLimitIndex idx = b.build();
        assertEquals(1, idx.wayCount());
        assertEquals(2, idx.pointCount());
        assertEquals(70, idx.limitAt(-23.595, -46.60003, 0));
    }

    @Test public void manyWaysGrowTheArrays() {
        SpeedLimitIndex.Builder b = new SpeedLimitIndex.Builder();
        for (int i = 0; i < 1000; i++) {
            double lon = -46.6 + i * 0.001;
            b.onWay(tags("maxspeed", String.valueOf(10 + i % 100)),
                new double[]{-23.60, -23.599, -23.598}, new double[]{lon, lon, lon});
        }
        SpeedLimitIndex idx = b.build();
        assertEquals(1000, idx.wayCount());
        assertEquals(3000, idx.pointCount());
        assertEquals(10 + 777 % 100, idx.limitAt(-23.5985, -46.6 + 777 * 0.001, 0));
    }

    @Test public void fileRoundTripKeepsEveryAnswer() throws IOException {
        SpeedLimitIndex idx = town();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        idx.write(new DataOutputStream(bo));
        SpeedLimitIndex back = SpeedLimitIndex.read(new DataInputStream(new ByteArrayInputStream(bo.toByteArray())));
        assertEquals(idx.wayCount(), back.wayCount());
        assertEquals(idx.pointCount(), back.pointCount());
        assertEquals(60, back.limitAt(-23.597, -46.59995, 0));
        assertEquals(0, back.limitAt(-23.597, -46.59005, 180));
        assertEquals(50, back.limitAt(-23.58004, -46.595, 270));
        assertEquals(30, back.limitAt(-23.57004, -46.595, 270));
    }

    @Test public void readRejectsAnotherFile() {
        try {
            SpeedLimitIndex.read(new DataInputStream(new ByteArrayInputStream(new byte[]{1, 2, 3, 4, 0, 0, 0, 0})));
            fail();
        } catch (IOException expected) {
            // ok
        }
    }

    @Test public void roadNamesComeWithTheLimitAndSurviveTheFile() throws IOException {
        SpeedLimitIndex.Builder b = new SpeedLimitIndex.Builder();
        b.onWay(tags("highway", "primary", "maxspeed", "60", "name", "Avenida Paulista", "ref", "X-1"),
            new double[]{-23.600, -23.590}, new double[]{-46.600, -46.600});
        b.onWay(tags("highway", "motorway", "maxspeed", "100", "ref", "SP-348"),
            new double[]{-23.600, -23.590}, new double[]{-46.590, -46.590});
        b.onWay(tags("highway", "secondary", "maxspeed", "50"),
            new double[]{-23.580, -23.580}, new double[]{-46.600, -46.590});
        // Same name twice: kept once in the file.
        b.onWay(tags("highway", "primary", "maxspeed", "60", "name", "Avenida Paulista"),
            new double[]{-23.570, -23.560}, new double[]{-46.600, -46.600});
        SpeedLimitIndex idx = b.build();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        idx.write(new DataOutputStream(bo));
        SpeedLimitIndex back = SpeedLimitIndex.read(new DataInputStream(new ByteArrayInputStream(bo.toByteArray())));
        for (SpeedLimitIndex i : new SpeedLimitIndex[]{idx, back}) {
            assertEquals("Avenida Paulista", i.nameAt(-23.597, -46.59995, 0));
            assertEquals("SP-348", i.nameAt(-23.597, -46.59005, 0));       // number when no name
            assertEquals(null, i.nameAt(-23.58004, -46.595, 90));          // neither
            assertEquals(null, i.nameAt(-23.597, -46.595, 0));             // no road
            assertEquals("Avenida Paulista", i.nameAt(-23.565, -46.59995, 0));
        }
    }

    @Test public void aRoadWhoseEndTheCarPassedDoesNotCount() {
        // A T: street L ends at the junction (-23.59, -46.600) from the west;
        // street R starts there going east. The car turned right onto R.
        SpeedLimitIndex.Builder b = new SpeedLimitIndex.Builder();
        b.onWay(tags("highway", "secondary", "maxspeed", "40", "name", "L"),
            new double[]{-23.590, -23.590}, new double[]{-46.610, -46.600});
        b.onWay(tags("highway", "secondary", "maxspeed", "60", "name", "R"),
            new double[]{-23.590, -23.590}, new double[]{-46.600, -46.590});
        SpeedLimitIndex idx = b.build();
        // 15 m east of the junction, 6 m off R (GPS): L's end is not the road.
        double lat = -23.590 + 6 / 110_540.0, lon = -46.600 + 15 / (111_320.0 * Math.cos(Math.toRadians(23.59)));
        assertEquals("R", idx.nameAt(lat, lon, 90));
        assertEquals(60, idx.limitAt(lat, lon, 90));
        // With R not in the data, L does not take its place either.
        SpeedLimitIndex.Builder onlyL = new SpeedLimitIndex.Builder();
        onlyL.onWay(tags("highway", "secondary", "maxspeed", "40", "name", "L"),
            new double[]{-23.590, -23.590}, new double[]{-46.610, -46.600});
        assertEquals(0, onlyL.build().limitAt(lat, lon, 90));
        // A few metres past the end (GPS noise at a road's end) still counts.
        double near = -46.600 + 5 / (111_320.0 * Math.cos(Math.toRadians(23.59)));
        assertEquals(40, onlyL.build().limitAt(-23.590, near, 90));
    }

    @Test public void queryAsksTheCoarseTileOnly() {
        String q = SpeedLimitIndex.overpassQuery("-23.5,-46.5");
        assertTrue(q, q.contains("(-23.5100,-46.5100,-22.9900,-45.9900)"));
        assertTrue(q, q.contains("[\"maxspeed\"]"));
        assertTrue(q, q.contains("[\"maxspeed:forward\"]"));
        assertTrue(q, q.contains("[\"maxspeed:backward\"]"));
        assertTrue(q, q.endsWith("out tags geom;"));
    }
}
