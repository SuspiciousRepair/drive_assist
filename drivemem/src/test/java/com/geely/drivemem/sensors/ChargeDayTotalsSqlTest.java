package com.geely.drivemem.sensors;

import com.geely.drivemem.SqliteTestDb;
import com.geely.drivemem.car.CarDb;

import org.junit.Test;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.Assert.*;

/** A day's charge totals count every charge, closed card or not. */
public class ChargeDayTotalsSqlTest {
    private static final long DAY = 86_400_000L;

    @Test public void closedCardStillCounts() throws Exception {
        SqliteTestDb db = new SqliteTestDb();
        db.createCarDbSchema();
        try (Statement s = db.getConnection().createStatement();
             PreparedStatement p = db.getConnection().prepareStatement(TelemetryRollup.DAY_CHARGE_TOTALS_SQL)) {
            s.execute("INSERT INTO charge_session (start_ms, end_ms, kwh, cost, dismissed) VALUES"
                + " (" + (10 * DAY + 1000) + ", " + (10 * DAY + 2000) + ", 25.8, 70.22, 1),"   // card closed
                + " (" + (10 * DAY + 5000) + ", " + (10 * DAY + 6000) + ", 11.7, 33.83, 0),"   // card open
                + " (" + (11 * DAY + 1000) + ", " + (11 * DAY + 2000) + ", 9.0, 9.0, 1)");     // next day
            p.setLong(1, 10 * DAY);
            p.setLong(2, 11 * DAY);
            ResultSet r = p.executeQuery();
            assertTrue(r.next());
            assertEquals(2, r.getInt(1));
            assertEquals(37.5, r.getDouble(2), 1e-9);
            assertEquals(104.05, r.getDouble(3), 1e-9);
        }
    }

    @Test public void upgradeMarksEveryChargeDayOnce() throws Exception {
        SqliteTestDb db = new SqliteTestDb();
        db.createCarDbSchema();
        try (Statement s = db.getConnection().createStatement()) {
            s.execute("INSERT INTO charge_session (start_ms, end_ms, dismissed) VALUES"
                + " (" + (10 * DAY + 43_200_000L) + ", " + (10 * DAY + 43_300_000L) + ", 1),"
                + " (" + (10 * DAY + 43_400_000L) + ", " + (10 * DAY + 43_500_000L) + ", 0),"  // same day
                + " (" + (20 * DAY + 43_200_000L) + ", " + (20 * DAY + 43_300_000L) + ", 1),"
                + " (0, " + (12 * DAY) + ", 1)");                                             // no real start
            s.execute("INSERT INTO dirty_date (date, marked_ms) VALUES"
                + " ((SELECT date(" + (10 * DAY + 43_200_000L) + "/1000,'unixepoch','localtime')), 1)");
            s.execute(CarDb.CHARGE_DAYS_DIRTY_SQL_V42);
            ResultSet r = s.executeQuery("SELECT COUNT(*), MIN(marked_ms) FROM dirty_date");
            assertTrue(r.next());
            assertEquals("one row per day with a charge; the 1970 row is left out", 2, r.getInt(1));
            assertTrue("marked now", r.getLong(2) > 1_000_000_000_000L);
        }
    }
}
