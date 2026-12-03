package com.geely.drivemem.controls;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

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

    private static final int LIGHT = 0x20150101, DARK = SunSchedule.THEME_DARK, SCHED = SunSchedule.THEME_SCHEDULE;

    @Test public void aDarkPlaceSetsTheCarToDarkAndLightSetsItBack() {
        // Into the garage: the car is on its schedule.
        assertEquals(Integer.valueOf(DARK), SunSchedule.themeWrite(true, false, SCHED));
        assertTrue(SunSchedule.oursAfter(true, false, SCHED));
        // Still in the garage: nothing more to write.
        assertNull(SunSchedule.themeWrite(true, true, DARK));
        assertTrue(SunSchedule.oursAfter(true, true, DARK));
        // Out again: the schedule goes back.
        assertEquals(Integer.valueOf(SCHED), SunSchedule.themeWrite(false, true, DARK));
        assertFalse(SunSchedule.oursAfter(false, true, DARK));
    }

    @Test public void theDriversOwnLightOrDarkIsNeverChanged() {
        // The car is on fixed Dark or fixed Light: a dark place writes nothing.
        assertNull(SunSchedule.themeWrite(true, false, DARK));
        assertFalse(SunSchedule.oursAfter(true, false, DARK));
        assertNull(SunSchedule.themeWrite(true, false, LIGHT));
        assertFalse(SunSchedule.oursAfter(true, false, LIGHT));
        // Light comes back and the Dark is not ours: it stays.
        assertNull(SunSchedule.themeWrite(false, false, DARK));
        // The driver picked Light while our Dark was on: it stays, the mark goes.
        assertNull(SunSchedule.themeWrite(false, true, LIGHT));
        assertNull(SunSchedule.themeWrite(true, true, LIGHT));
        assertFalse(SunSchedule.oursAfter(true, true, LIGHT));
    }

    @Test public void darkHoursOfTheSchedule() {
        // Light at 05:13, dark at 18:42.
        assertTrue(SunSchedule.inDarkHours("05:13", "18:42", 2 * 60));
        assertFalse(SunSchedule.inDarkHours("05:13", "18:42", 5 * 60 + 13));
        assertFalse(SunSchedule.inDarkHours("05:13", "18:42", 12 * 60));
        assertTrue(SunSchedule.inDarkHours("05:13", "18:42", 18 * 60 + 42));
        assertTrue(SunSchedule.inDarkHours("05:13", "18:42", 23 * 60));
        // Dark time before the light time on the clock (dark 01:00, light 09:00).
        assertTrue(SunSchedule.inDarkHours("09:00", "01:00", 3 * 60));
        assertFalse(SunSchedule.inDarkHours("09:00", "01:00", 12 * 60));
        // Not two clock times: not known, so not dark.
        assertFalse(SunSchedule.inDarkHours(null, "18:42", 0));
        assertFalse(SunSchedule.inDarkHours("5:13", "18:42", 0));
    }
}
