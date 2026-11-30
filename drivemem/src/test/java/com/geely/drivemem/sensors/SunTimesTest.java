package com.geely.drivemem.sensors;

import org.junit.Test;

import java.util.TimeZone;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Sunrise and sunset, and the two times the car's schedule gets from them. */
public class SunTimesTest {
    private static final TimeZone UTC = TimeZone.getTimeZone("UTC");
    private static final TimeZone SP = TimeZone.getTimeZone("America/Sao_Paulo");
    private static final long MIN = 60_000L;
    private static final double SP_LAT = -23.55, SP_LON = -46.63;

    /** 2024-06-21 00:00 UTC. */
    private static final long JUN21_2024 = 1718928000000L;
    /** 2024-12-21 00:00 UTC. */
    private static final long DEC21_2024 = 1734739200000L;
    /** 2026-11-30 00:00 UTC. */
    private static final long NOV30_2026 = 1795996800000L;

    private static long[] day(long utcMs, double lat, double lon) {
        return SunTimes.riseSet(SunTimes.solarDay(utcMs, lon), lat, lon);
    }

    private static void near(String what, long wantMs, long gotMs) {
        assertTrue(what + " off by " + (gotMs - wantMs) / 1000 + " s", Math.abs(gotMs - wantMs) <= 3 * MIN);
    }

    @Test public void londonAtMidsummerMatchesTheAlmanac() {
        long[] rs = day(JUN21_2024 + 12 * 60 * MIN, 51.5074, -0.1278);
        near("sunrise", JUN21_2024 + (3 * 60 + 43) * MIN, rs[0]);    // 04:43 BST
        near("sunset", JUN21_2024 + (20 * 60 + 21) * MIN, rs[1]);    // 21:21 BST
    }

    @Test public void newYorkAtMidwinterMatchesTheAlmanac() {
        long[] rs = day(DEC21_2024 + 17 * 60 * MIN, 40.7128, -74.0060);
        near("sunrise", DEC21_2024 + (12 * 60 + 17) * MIN, rs[0]);   // 07:17 EST
        near("sunset", DEC21_2024 + (21 * 60 + 32) * MIN, rs[1]);    // 16:32 EST
    }

    @Test public void sydneyIsOnTheOtherSideOfTheDayAndTheYear() {
        long[] rs = day(DEC21_2024 + 2 * 60 * MIN, -33.8688, 151.2093);
        near("sunrise", DEC21_2024 - (5 * 60 + 19) * MIN, rs[0]);    // 05:41 AEDT
        near("sunset", DEC21_2024 + (9 * 60 + 5) * MIN, rs[1]);      // 20:05 AEDT
    }

    @Test public void noSunriseOrSunsetInThePolarSummer() {
        assertNull(day(JUN21_2024 + 12 * 60 * MIN, 69.65, 18.96));
        assertNull(SunTimes.schedule(JUN21_2024 + 12 * 60 * MIN, 69.65, 18.96, UTC));
    }

    @Test public void aPlaceThatIsNotAPlaceGivesNothing() {
        long noon = NOV30_2026 + 15 * 60 * MIN;
        assertNull(SunTimes.schedule(noon, Double.NaN, SP_LON, SP));
        assertNull(SunTimes.schedule(noon, SP_LAT, 200.0, SP));
        assertNull(SunTimes.schedule(noon, SP_LAT, SP_LON, null));
    }

    @Test public void byDayTheMorningSunriseStaysAndTheNextSunsetIsSet() {
        // 12:00 in Sao Paulo
        String[] s = SunTimes.schedule(NOV30_2026 + 15 * 60 * MIN, SP_LAT, SP_LON, SP);
        assertArrayEquals(new String[]{"05:12", "18:40"}, s);
    }

    @Test public void byNightTheLastSunsetStaysAndTheNextSunriseIsSet() {
        // 23:00 in Sao Paulo: the sunrise is tomorrow's
        String[] s = SunTimes.schedule(NOV30_2026 + 26 * 60 * MIN, SP_LAT, SP_LON, SP);
        assertNotNull(s);
        assertEquals("18:40", s[1]);
        assertEquals("05:12", s[0]);
    }

    /** The car reads: light when light start < now < dark start, both on
     * today's date. The two times must give the sun's own answer at every
     * minute of two days, so the screen never flips back at an edge. */
    @Test public void theCarsOwnRuleAgreesWithTheSunAtEveryMinute() {
        for (long t = NOV30_2026; t < NOV30_2026 + 48 * 60 * MIN; t += MIN) {
            String[] s = SunTimes.schedule(t, SP_LAT, SP_LON, SP);
            assertNotNull(s);
            int light = minutes(s[0]), dark = minutes(s[1]);
            int now = minutes(SunTimes.hhmm(t, SP));
            boolean carDay = light < dark ? (light < now && now < dark) : (dark > now || now >= light);
            long[] today = day(t, SP_LAT, SP_LON);
            boolean sunUp = t >= today[0] && t < today[1];
            // The minute that holds an edge may read either way: seconds are cut.
            boolean atEdge = now == light || now == dark;
            if (!atEdge) assertEquals("at " + SunTimes.hhmm(t, SP) + " with " + s[0] + "/" + s[1], sunUp, carDay);
        }
    }

    @Test public void aSunsetAfterMidnightStillWorks() {
        // Oslo, 2024-06-22 01:00 local: night, between a 22:45 sunset and a 03:55 sunrise
        String[] s = SunTimes.schedule(JUN21_2024 + 23 * 60 * MIN, 59.91, 10.75, TimeZone.getTimeZone("Europe/Oslo"));
        assertNotNull(s);
        assertTrue(s[0], s[0].startsWith("03:5"));
        assertTrue(s[1], s[1].startsWith("22:4"));
    }

    @Test public void clockTextHasTwoDigitsEach() {
        assertEquals("00:00", SunTimes.hhmm(NOV30_2026, UTC));
        assertEquals("09:05", SunTimes.hhmm(NOV30_2026 + (9 * 60 + 5) * MIN + 59_000L, UTC));
    }

    private static int minutes(String hhmm) {
        return Integer.parseInt(hhmm.substring(0, 2)) * 60 + Integer.parseInt(hhmm.substring(3));
    }
}
