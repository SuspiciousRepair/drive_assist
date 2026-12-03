package com.geely.drivemem.state;

import com.geely.drivemem.SqliteTestDb;

import org.junit.Test;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.Assert.*;

/** Saving a charge's price sets that day's charge_cost from every charge of the day. */
public class ChargeDayCostSqlTest {
    private static final long DAY = 86_400_000L;
    private static final long NOON = 10 * DAY + 43_200_000L;

    @Test public void closedCardStillCounts() throws Exception {
        SqliteTestDb db = new SqliteTestDb();
        db.createCarDbSchema();
        try (Statement s = db.getConnection().createStatement();
             PreparedStatement p = db.getConnection().prepareStatement(ChargeSession.DAY_CHARGE_COST_SQL)) {
            s.execute("INSERT INTO charge_session (start_ms, end_ms, cost, dismissed) VALUES"
                + " (" + NOON + ", " + (NOON + 1000) + ", 70.22, 1),"           // card closed
                + " (" + (NOON + 5000) + ", " + (NOON + 6000) + ", 1.96, 0),"   // card open
                + " (" + (NOON + 2 * DAY) + ", " + (NOON + 2 * DAY + 1000) + ", 9.0, 1)");  // other day
            s.execute("INSERT INTO daily_stat (date, first_odo_km, last_odo_km, charge_cost) VALUES"
                + " ((SELECT date(" + NOON + "/1000,'unixepoch','localtime')), 1, 2, 0)");
            ResultSet d = s.executeQuery("SELECT date FROM daily_stat");
            assertTrue(d.next());
            String day = d.getString(1);
            p.setLong(1, 123L);
            p.setString(2, day);
            p.executeUpdate();
            ResultSet r = s.executeQuery("SELECT charge_cost, updated_ms FROM daily_stat");
            assertTrue(r.next());
            assertEquals(72.18, r.getDouble(1), 1e-9);
            assertEquals(123L, r.getLong(2));
        }
    }
}
