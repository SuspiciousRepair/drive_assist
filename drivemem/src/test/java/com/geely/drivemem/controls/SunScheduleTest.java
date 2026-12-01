package com.geely.drivemem.controls;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/** The place the sun times are worked out for, as kept between starts. */
public class SunScheduleTest {
    @Test public void thePlaceIsKeptCoarse() {
        assertEquals("-23.6,-46.6", SunSchedule.placeText(-23.5505, -46.6333));
        assertEquals("51.5,-0.1", SunSchedule.placeText(51.5074, -0.1278));
    }

    @Test public void theKeptPlaceReadsBack() {
        assertArrayEquals(new double[]{-23.6, -46.6},
            SunSchedule.parsePlace(SunSchedule.placeText(-23.5505, -46.6333)), 1e-9);
    }

    @Test public void theCarsTimesReadBack() {
        assertArrayEquals(new String[]{"06:30", "18:00"}, SunSchedule.parseTimes("06:30,18:00"));
    }

    @Test public void brokenTimesAreNoTimes() {
        assertNull(SunSchedule.parseTimes(null));
        assertNull(SunSchedule.parseTimes("null,null"));
        assertNull(SunSchedule.parseTimes("06:30,null"));
        assertNull(SunSchedule.parseTimes("6:30,18:00"));
        assertNull(SunSchedule.parseTimes("06:30,24:00"));
        assertNull(SunSchedule.parseTimes("06:30;18:00"));
        assertNull(SunSchedule.parseTimes("06-30,18:00"));
    }

    @Test public void aBrokenPlaceIsNoPlace() {
        assertNull(SunSchedule.parsePlace(null));
        assertNull(SunSchedule.parsePlace(""));
        assertNull(SunSchedule.parsePlace("-23.6"));
        assertNull(SunSchedule.parsePlace("abc,def"));
        assertNull(SunSchedule.parsePlace("95.0,10.0"));
        assertNull(SunSchedule.parsePlace("10.0,190.0"));
    }

    @Test public void withLightTheSunsTimesStand() {
        String[] sun = {"05:13", "18:40"};
        assertArrayEquals(sun, SunSchedule.withCamera(sun, false));
    }

    @Test public void aDarkPlaceLeavesNoLightPartOfTheDay() {
        assertArrayEquals(new String[]{"05:13", "05:14"},
            SunSchedule.withCamera(new String[]{"05:13", "18:40"}, true));
        assertArrayEquals(new String[]{"05:59", "06:00"},
            SunSchedule.withCamera(new String[]{"05:59", "18:40"}, true));
        assertArrayEquals(new String[]{"23:59", "00:00"},
            SunSchedule.withCamera(new String[]{"23:59", "18:40"}, true));
    }
}
