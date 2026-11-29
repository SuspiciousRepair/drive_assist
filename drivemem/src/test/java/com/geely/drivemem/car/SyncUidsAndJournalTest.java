package com.geely.drivemem.car;

import com.geely.drivemem.SqliteTestDb;
import com.geely.drivemem.util.DbMerge;

import org.junit.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class SyncUidsAndJournalTest {

    @Test
    public void uidGenerationIsDeterministicAndDistinct() {
        String a = SyncUids.newUid();
        String b = SyncUids.newUid();
        assertNotNull(a);
        assertEquals(36, a.length());
        assertNotEquals(a, b);

        String d1 = SyncUids.deterministicUid(SyncJournal.COL_TRIP, 1700000000000L, 42L);
        String d2 = SyncUids.deterministicUid(SyncJournal.COL_TRIP, 1700000000000L, 42L);
        String d3 = SyncUids.deterministicUid(SyncJournal.COL_TRIP, 1700000000000L, 43L);
        String d4 = SyncUids.deterministicUid(SyncJournal.COL_CHARGE_SESSION, 1700000000000L, 42L);
        assertEquals(d1, d2);
        assertNotEquals(d1, d3);
        assertNotEquals(d1, d4);
    }

    @Test
    public void backfillViaSqlIsIdempotentAndSchemaEnforcesPartialUniqueUid() throws Exception {
        SqliteTestDb testDb = new SqliteTestDb();
        try {
            testDb.createCarDbSchema();
            Connection conn = testDb.getConnection();
            DbMerge.Sql sql = jdbcSql(conn);

            sql.exec("INSERT INTO trip (id, start_ms, end_ms) VALUES (1, 1000, 2000), (2, 3000, 4000)");
            int first = SyncUids.backfillViaSql(sql, "trip", SyncJournal.COL_TRIP, "start_ms");
            int second = SyncUids.backfillViaSql(sql, "trip", SyncJournal.COL_TRIP, "start_ms");
            assertEquals(2, first);
            assertEquals(0, second);

            String uid1 = queryString(conn, "SELECT uid FROM trip WHERE id = 1");
            assertEquals(SyncUids.deterministicUid(SyncJournal.COL_TRIP, 1000L, 1L), uid1);

            // Partial unique index rejects duplicate non-null UIDs
            try {
                sql.exec("INSERT INTO trip (start_ms, end_ms, uid) VALUES (5000, 6000, ?)", uid1);
                fail("Expected unique uid constraint failure");
            } catch (SQLException expected) {
                assertTrue(expected.getMessage() != null && expected.getMessage().contains("UNIQUE"));
            }

            // Multiple NULL uid rows remain permitted before backfill
            sql.exec("INSERT INTO trip (start_ms, end_ms, uid) VALUES (7000, 8000, NULL), (9000, 9500, NULL)");
            assertEquals(4L, sql.queryLong("SELECT COUNT(*) FROM trip"));

            // sync_change sequence + dirty_date primary key replace
            sql.exec("INSERT INTO sync_change (collection, uid, op, updated_ms) VALUES (?, ?, ?, ?)",
                SyncJournal.COL_TRIP, uid1, SyncJournal.OP_UPSERT, 100L);
            sql.exec("INSERT INTO sync_change (collection, uid, op, updated_ms) VALUES (?, ?, ?, ?)",
                SyncJournal.COL_TRIP, uid1, SyncJournal.OP_DELETE, 200L);
            assertEquals(2L, sql.queryLong("SELECT MAX(seq) FROM sync_change"));

            sql.exec("INSERT OR REPLACE INTO dirty_date (date, marked_ms) VALUES ('2026-11-10', 100)");
            sql.exec("INSERT OR REPLACE INTO dirty_date (date, marked_ms) VALUES ('2026-11-10', 500)");
            assertEquals(1L, sql.queryLong("SELECT COUNT(*) FROM dirty_date"));
            assertEquals(500L, sql.queryLong("SELECT marked_ms FROM dirty_date WHERE date = '2026-11-10'"));
        } finally {
            testDb.close();
        }
    }

    @Test
    public void formatLocalDateRespectsTimezone() {
        // 2026-11-15 01:30:00Z -> still 2026-11-14 in UTC-3
        long utcMs = 1794706200000L;
        assertEquals("2026-11-15", SyncJournal.formatLocalDate(utcMs, ZoneId.of("UTC")));
        assertEquals("2026-11-14", SyncJournal.formatLocalDate(utcMs, ZoneId.of("America/Sao_Paulo")));
    }

    private static String queryString(Connection conn, String q) throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(q)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static DbMerge.Sql jdbcSql(Connection conn) {
        return new DbMerge.Sql() {
            @Override
            public void exec(String sql, Object... args) throws Exception {
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    for (int i = 0; i < args.length; i++) {
                        ps.setObject(i + 1, args[i]);
                    }
                    ps.executeUpdate();
                }
            }

            @Override
            public long queryLong(String sql, Object... args) throws Exception {
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    for (int i = 0; i < args.length; i++) {
                        ps.setObject(i + 1, args[i]);
                    }
                    try (ResultSet rs = ps.executeQuery()) {
                        return rs.next() ? rs.getLong(1) : 0L;
                    }
                }
            }

            @Override
            public List<String> columns(String schema, String table) throws Exception {
                List<String> out = new ArrayList<>();
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("PRAGMA " + schema + ".table_info(" + table + ")")) {
                    while (rs.next()) {
                        out.add(rs.getString(2));
                    }
                }
                return out;
            }
        };
    }
}
