package com.geely.drivemem.sensors;

import com.geely.drivemem.SqliteTestDb;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.Assert.assertEquals;

/** Real SQLite tests for sensor_event schema, attention queries, bounded retention
 * pruning (preserving labeled and Diary-linked rows), and Diary unlink behavior. */
public class SensorEventSqlTest {

    private SqliteTestDb db;
    private Connection conn;

    @Before public void setUp() throws Exception {
        db = new SqliteTestDb();
        conn = db.getConnection();
        db.createCarDbSchema();
    }

    @After public void tearDown() throws Exception {
        db.close();
    }

    private void insertEvent(String uuid, long tsMs, String pred, String userLabel,
                             int reviewed, Long diaryId) throws Exception {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO sensor_event (uuid, ts_ms, source, predicted_label, user_label, "
                + "reviewed, diary_entry_id, peak_z_g, peak_x_g, peak_y_g, updated_ms) "
                + "VALUES (?, ?, 'IMU', ?, ?, ?, ?, 0.9, -0.2, 0.1, ?)")) {
            ps.setString(1, uuid);
            ps.setLong(2, tsMs);
            ps.setString(3, pred);
            if (userLabel != null) {
                ps.setString(4, userLabel);
            } else {
                ps.setNull(4, java.sql.Types.VARCHAR);
            }
            ps.setInt(5, reviewed);
            if (diaryId != null) {
                ps.setLong(6, diaryId);
            } else {
                ps.setNull(6, java.sql.Types.INTEGER);
            }
            ps.setLong(7, tsMs);
            ps.executeUpdate();
        }
    }

    private long queryLong(String sql) throws Exception {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }

    @Test public void attentionCountOnlyIncludesUnreviewedAttentionWorthyEvents() throws Exception {
        long t = 1_800_000_000_000L;
        // Counted: unreviewed SHARP_BUMP, SUDDEN_JOLT, EMERGENCY_BRAKE
        insertEvent("e1", t + 1000, "SHARP_BUMP", null, 0, null);
        insertEvent("e2", t + 2000, "SUDDEN_JOLT", null, 0, null);
        insertEvent("e3", t + 3000, "EMERGENCY_BRAKE", null, 0, null);
        // Not counted: routine HARD_BRAKE, NORMAL_DRIVING, SPEED_BUMP
        insertEvent("e4", t + 4000, "HARD_BRAKE", null, 0, null);
        insertEvent("e5", t + 5000, "SPEED_BUMP", null, 0, null);
        insertEvent("e6", t + 6000, "NORMAL_DRIVING", null, 0, null);
        // Not counted: already reviewed, already labeled, or already in Diary
        insertEvent("e7", t + 7000, "SHARP_BUMP", null, 1, null);
        insertEvent("e8", t + 8000, "POSSIBLE_IMPACT", "REAL_IMPACT", 0, null);
        insertEvent("e9", t + 9000, "POSSIBLE_IMPACT", null, 0, 42L);

        assertEquals(3L, queryLong(SensorEventStore.COUNT_ATTENTION_SQL));
    }

    @Test public void boundedRetentionPrunesUnlabeledRowsButPreservesLabeledAndDiaryLinked() throws Exception {
        long now = 1_800_000_000_000L;
        long oldTs = now - (40L * 86_400_000L);
        long cutoff = now - SensorEventStore.UNLABELED_RETENTION_MS;

        // Old rows: one unlabeled (should prune), one labeled (keep), one Diary-linked (keep)
        insertEvent("old-unlabeled", oldTs, "SHARP_BUMP", null, 0, null);
        insertEvent("old-labeled", oldTs + 1000, "SHARP_BUMP", "POTHOLE_BUMP", 1, null);
        insertEvent("old-diary", oldTs + 2000, "POSSIBLE_IMPACT", null, 1, 7L);

        // Recent unlabeled rows exceeding a small cap (say cap = 3)
        for (int i = 0; i < 5; i++) {
            insertEvent("recent-" + i, now - (5 - i) * 1000L, "HARD_BRAKE", null, 0, null);
        }

        try (PreparedStatement ps = conn.prepareStatement(SensorEventStore.PRUNE_UNLABELED_AGE_SQL)) {
            ps.setLong(1, cutoff);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = conn.prepareStatement(SensorEventStore.PRUNE_UNLABELED_CAP_SQL)) {
            ps.setInt(1, 3);
            ps.executeUpdate();
        }

        assertEquals(0L, queryLong("SELECT COUNT(*) FROM sensor_event WHERE uuid = 'old-unlabeled'"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM sensor_event WHERE uuid = 'old-labeled'"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM sensor_event WHERE uuid = 'old-diary'"));
        assertEquals(3L, queryLong("SELECT COUNT(*) FROM sensor_event WHERE user_label IS NULL AND diary_entry_id IS NULL"));
        assertEquals(5L, queryLong("SELECT COUNT(*) FROM sensor_event"));
    }

    @Test public void unlinkDiaryEntryClearsFkWithoutDeletingSensorEvent() throws Exception {
        long t = 1_800_000_000_000L;
        insertEvent("linked-1", t, "POSSIBLE_IMPACT", "REAL_IMPACT", 1, 99L);
        insertEvent("linked-2", t + 1000, "SHARP_BUMP", null, 1, 100L);

        try (PreparedStatement ps = conn.prepareStatement(SensorEventStore.UNLINK_DIARY_ENTRY_SQL)) {
            ps.setLong(1, t + 5000);
            ps.setLong(2, 99L);
            ps.executeUpdate();
        }

        assertEquals(1L, queryLong("SELECT COUNT(*) FROM sensor_event WHERE uuid = 'linked-1' AND diary_entry_id IS NULL"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM sensor_event WHERE uuid = 'linked-2' AND diary_entry_id = 100"));
    }
}
