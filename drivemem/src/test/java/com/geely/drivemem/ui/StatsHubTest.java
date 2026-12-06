package com.geely.drivemem.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import com.geely.drivemem.sensors.ChargePeriodSummary;
import com.geely.drivemem.sensors.DailyStatsProvider;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/** The hub sends a key only when its value is not equal to the last one.
 * So each part of today's page must be equal for equal data, and must
 * differ only when its own data differs: then only that card is drawn. */
public class StatsHubTest {
    private static final int DAY = 0, CHARGING = 1, SESSIONS = 2, MAP = 3;

    @Test public void theSameDataReadTwiceChangesNoPart() {
        StatsHub.Part[] a = StatsHub.parts(day(10.0, 2.0, 12.0));
        StatsHub.Part[] b = StatsHub.parts(day(10.0, 2.0, 12.0));
        for (int i = 0; i < a.length; i++) assertEquals(StatsHub.KEYS[i], a[i], b[i]);
    }

    @Test public void moreKmChangesTheDayPartOnly() {
        StatsHub.Part[] a = StatsHub.parts(day(10.0, 2.0, 12.0));
        StatsHub.Part[] b = StatsHub.parts(day(10.4, 2.0, 12.0));
        assertNotEquals(a[DAY], b[DAY]);
        assertEquals(a[CHARGING], b[CHARGING]);
        assertEquals(a[SESSIONS], b[SESSIONS]);
        assertEquals(a[MAP], b[MAP]);
    }

    @Test public void moreChargeChangesTheChargingPartOnly() {
        StatsHub.Part[] a = StatsHub.parts(day(10.0, 2.0, 12.0));
        StatsHub.Part[] b = StatsHub.parts(day(10.0, 2.5, 12.0));
        assertEquals(a[DAY], b[DAY]);
        assertNotEquals(a[CHARGING], b[CHARGING]);
        assertEquals(a[SESSIONS], b[SESSIONS]);
        assertEquals(a[MAP], b[MAP]);
    }

    @Test public void aChangedTripChangesTheSessionsPart() {
        StatsHub.Part[] a = StatsHub.parts(day(10.0, 2.0, 12.0));
        StatsHub.Part[] b = StatsHub.parts(day(10.0, 2.0, 12.3));
        assertNotEquals(a[SESSIONS], b[SESSIONS]);
        assertEquals(a[CHARGING], b[CHARGING]);
        assertEquals(a[MAP], b[MAP]);
    }

    @Test public void aNewDayChangesEveryPart() {
        DailyStatsView.Loaded next = day(10.0, 2.0, 12.0);
        next.date = "2026-12-06";
        StatsHub.Part[] a = StatsHub.parts(day(10.0, 2.0, 12.0));
        StatsHub.Part[] b = StatsHub.parts(next);
        for (int i = 0; i < a.length; i++) assertNotEquals(StatsHub.KEYS[i], a[i], b[i]);
    }

    private static DailyStatsView.Loaded day(double dayKm, double chargeKwh, double tripKm) {
        List<DailyStatsProvider.DaySession> sessions = new ArrayList<>();
        sessions.add(new DailyStatsProvider.DriveSession(
            7, 1_000_000L, 2_000_000L, tripKm, 80, 70, 0, 0, 0, 2.0, 16.0));
        DailyStatsView.Loaded l = new DailyStatsView.Loaded();
        l.date = "2026-12-05";
        l.ov = new DailyStatsProvider.DayOverview("2026-12-05", "Saturday", dayKm, 2.0, 16.0,
            0, 0, 0, 80, 70, 70, 80, 20, 30, 25, 0, 0, sessions);
        l.chargeSummary = new ChargePeriodSummary();
        l.chargeSummary.acKwh = chargeKwh;
        return l;
    }
}
