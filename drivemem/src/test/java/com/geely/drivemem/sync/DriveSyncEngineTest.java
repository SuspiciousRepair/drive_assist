package com.geely.drivemem.sync;

import com.geely.drivemem.SqliteTestDb;
import com.geely.drivemem.car.SyncJournal;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end pure-JVM tests for {@link DriveSyncEngine} and {@link HttpDriveSyncTransport}
 * against a real local {@link HttpServer} and an in-memory {@link SqliteTestDb}.
 */
public class DriveSyncEngineTest {

    private SqliteTestDb testDb;
    private Connection conn;
    private JdbcSyncStore store;
    private FakeDriveCompanionServer server;
    private HttpDriveSyncTransport transport;
    private Path tempClipFile;

    @Before
    public void setUp() throws Exception {
        testDb = new SqliteTestDb();
        testDb.createCarDbSchema();
        conn = testDb.getConnection();
        store = new JdbcSyncStore(conn);
        server = new FakeDriveCompanionServer();
        server.start();
        transport = new HttpDriveSyncTransport();
    }

    @After
    public void tearDown() throws Exception {
        if (server != null) {
            server.stop();
        }
        if (testDb != null) {
            testDb.close();
        }
        if (tempClipFile != null) {
            Files.deleteIfExists(tempClipFile);
        }
    }

    @Test
    public void freshBackfillExcludesDomainConfigUploadsBlobsAndSendsGzipHeaders() throws Exception {
        server.requiredToken = "secret-companion-tok";

        byte[] clipBytes = "FAKE-MP4-BYTES-FOR-DRIVE-SYNC".getBytes(StandardCharsets.UTF_8);
        tempClipFile = Files.createTempFile("drivesync-clip-", ".mp4");
        Files.write(tempClipFile, clipBytes);
        String clipSha = DriveSyncProtocol.sha256Hex(clipBytes);
        store.clipFilesBySha.put(clipSha, tempClipFile.toFile());

        seedSampleHistory(clipSha);
        // Deliberately insert a domain_config change row; sync outbox must omit it from changes[].
        insertSyncChange(SyncJournal.COL_DOMAIN_CONFIG, "schedule_config", SyncJournal.OP_UPSERT, 999L);

        DriveSyncProtocol.HandshakeResponse hs = DriveSyncEngine.testHandshake(
            server.baseUrl(), "EX2_TEST", "secret-companion-tok", transport);
        assertEquals("fake-companion", hs.serverId);

        long nowMs = 1_795_914_300_000L;
        DriveSyncEngine.SyncOutcome outcome = DriveSyncEngine.syncOnce(
            server.baseUrl(), "EX2_TEST", "secret-companion-tok", store, transport, nowMs);

        assertTrue("Expected sync success: " + outcome.errorDetail, outcome.ok);
        assertEquals(1, outcome.batchesSent);
        assertEquals(4, outcome.changesSent);
        assertEquals(1, outcome.blobsUploaded);
        assertEquals(0, outcome.inboxApplied);
        assertTrue(outcome.committedSeq >= 5L);

        assertEquals(Collections.singletonList(clipSha), server.putBlobShas);
        assertArrayEquals(clipBytes, server.storedBlobs.get(clipSha));

        assertEquals(1, server.receivedBatches.size());
        RecordedBatch batch = server.receivedBatches.get(0);
        assertEquals("Bearer secret-companion-tok", batch.authHeader);
        assertEquals("1", batch.versionHeader);
        assertEquals("gzip", batch.contentEncoding);
        assertEquals(batch.envelope.getString("batch_id"), batch.idempotencyKey);
        assertEquals(DriveSyncProtocol.sha256Hex(batch.uncompressedJsonBytes), batch.payloadShaHeader);
        assertEquals("append", batch.envelope.getString("mode"));
        assertEquals(0L, batch.envelope.getLong("base_seq"));

        JSONArray changes = batch.envelope.getJSONArray("changes");
        assertEquals(4, changes.length());
        Set<String> cols = new HashSet<>();
        for (int i = 0; i < changes.length(); i++) {
            String col = changes.getJSONObject(i).getString("collection");
            cols.add(col);
            assertFalse("domain_config must never appear in changes[]",
                SyncJournal.COL_DOMAIN_CONFIG.equals(col));
        }
        assertTrue(cols.contains(SyncJournal.COL_DAILY_STAT));
        assertTrue(cols.contains(SyncJournal.COL_TRIP));
        assertTrue(cols.contains(SyncJournal.COL_CHARGE_SESSION));
        assertTrue(cols.contains(SyncJournal.COL_DIARY_ENTRY));

        // Subsequent idle sync sends one heartbeat batch without duplicating data changes.
        DriveSyncEngine.SyncOutcome idle = DriveSyncEngine.syncOnce(
            server.baseUrl(), "EX2_TEST", "secret-companion-tok", store, transport, nowMs + 60_000L);
        assertTrue(idle.ok);
        assertEquals(1, idle.batchesSent);
        assertEquals(0, idle.changesSent);
        assertEquals(0, idle.blobsUploaded);
        assertEquals(2, server.receivedBatches.size());
        assertEquals(0, server.receivedBatches.get(1).envelope.getJSONArray("changes").length());
    }

    @Test
    public void missingBlobs424TriggersUploadAndIdempotentBatchRetry() throws Exception {
        byte[] clipBytes = "CLIP-DATA-424-RETRY".getBytes(StandardCharsets.UTF_8);
        tempClipFile = Files.createTempFile("drivesync-424-", ".mp4");
        Files.write(tempClipFile, clipBytes);
        String clipSha = DriveSyncProtocol.sha256Hex(clipBytes);
        store.clipFilesBySha.put(clipSha, tempClipFile.toFile());

        seedDiaryRow("diary-424-1", 1_795_900_000_000L, "INCIDENT", "NOISE", "OPEN",
            "Rattle", clipSha);
        insertSyncChange(SyncJournal.COL_DIARY_ENTRY, "diary-424-1", SyncJournal.OP_UPSERT, 100L);
        DriveSyncStore.SyncMeta meta = new DriveSyncStore.SyncMeta(
            "ep-424", true, 0L, 0L, Collections.emptyList());
        store.saveSyncMeta(meta);

        // Simulate blob missing on batch commit despite initial HEAD 200 (e.g. concurrent server GC).
        server.datasetEpoch = "ep-424";
        server.forceHeadExistsOnce.add(clipSha);
        server.rejectBatchMissingBlobOnce = clipSha;

        DriveSyncEngine.SyncOutcome outcome = DriveSyncEngine.syncOnce(
            server.baseUrl(), "EX2_TEST", "", store, transport, 1_795_914_350_000L);

        assertTrue("Expected recovery after 424: " + outcome.errorDetail, outcome.ok);
        assertEquals(1, outcome.batchesSent);
        assertEquals(1, outcome.changesSent);
        assertEquals(1, outcome.blobsUploaded);
        assertEquals(2, server.receivedBatches.size());
        assertEquals(
            server.receivedBatches.get(0).idempotencyKey,
            server.receivedBatches.get(1).idempotencyKey);
        assertArrayEquals(clipBytes, server.storedBlobs.get(clipSha));
    }

    @Test
    public void cursorMismatch409FailsThenDifferentEpochRecoversViaReplaceEpoch() throws Exception {
        seedDiaryRow("diary-ep-1", 1_795_900_100_000L, "SERVICE", "TIRE_ROTATION", "DONE",
            "Rotation", null);
        insertSyncChange(SyncJournal.COL_DIARY_ENTRY, "diary-ep-1", SyncJournal.OP_UPSERT, 100L);

        DriveSyncStore.SyncMeta meta = new DriveSyncStore.SyncMeta(
            "client-epoch-a", true, 1L, 1_795_900_000_000L, Collections.emptyList());
        store.saveSyncMeta(meta);

        // Case 1: same epoch as client, server forces 409 cursor_mismatch.
        server.datasetEpoch = "client-epoch-a";
        server.committedSeq = 1L;
        server.forceNext409Seq = 5L;

        DriveSyncEngine.SyncOutcome mismatch = DriveSyncEngine.syncOnce(
            server.baseUrl(), "EX2_TEST", "", store, transport, 1_795_914_400_000L);
        assertFalse(mismatch.ok);
        assertNotNull(mismatch.errorDetail);
        assertTrue(mismatch.errorDetail.contains("cursor_mismatch"));

        // Case 2: server has a different dataset_epoch -> client sends replace_epoch from seq 0.
        server.datasetEpoch = "different-server-epoch";
        server.committedSeq = 5L;

        DriveSyncEngine.SyncOutcome recovered = DriveSyncEngine.syncOnce(
            server.baseUrl(), "EX2_TEST", "", store, transport, 1_795_914_450_000L);
        assertTrue("Expected replace_epoch recovery: " + recovered.errorDetail, recovered.ok);
        assertEquals(1, recovered.batchesSent);
        assertEquals(1, recovered.changesSent);
        assertTrue(server.receivedBatches.size() >= 2);
        RecordedBatch replaceBatch = server.receivedBatches.get(server.receivedBatches.size() - 1);
        assertEquals("replace_epoch", replaceBatch.envelope.getString("mode"));
        assertEquals(0L, replaceBatch.envelope.getLong("base_seq"));
        assertEquals("client-epoch-a", replaceBatch.envelope.getString("dataset_epoch"));
        assertEquals("client-epoch-a", server.datasetEpoch);
    }

    @Test
    public void level2InboxMutationsMutateSqliteAndAreAcknowledged() throws Exception {
        exec("INSERT INTO charge_session (start_ms, end_ms, soc_start, soc_end, kwh, cost, dismissed, uid, updated_ms) "
            + "VALUES (1795900000000, 1795903600000, 30, 80, 24.5, NULL, 0, 'chg-uid-1', 1795903600000)");
        seedDiaryRow("diary-open-1", 1_795_901_000_000L, "ISSUE", "NOISE", "OPEN",
            "Wind whistle", null);
        seedDiaryRow("diary-del-1", 1_795_902_000_000L, "NOTE", "OTHER", "OPEN",
            "Temporary note", null);
        insertSyncChange(SyncJournal.COL_CHARGE_SESSION, "chg-uid-1", SyncJournal.OP_UPSERT, 1L);
        insertSyncChange(SyncJournal.COL_DIARY_ENTRY, "diary-open-1", SyncJournal.OP_UPSERT, 2L);
        insertSyncChange(SyncJournal.COL_DIARY_ENTRY, "diary-del-1", SyncJournal.OP_UPSERT, 3L);

        DriveSyncStore.SyncMeta meta = new DriveSyncStore.SyncMeta(
            "ep-inbox", true, 3L, 1_795_902_000_000L, Collections.emptyList());
        store.saveSyncMeta(meta);
        server.datasetEpoch = "ep-inbox";
        server.committedSeq = 3L;

        long nowMs = 1_795_914_500_000L;
        server.inboxMutations.add(new JSONObject()
            .put("mutation_id", "mut-1")
            .put("encoding", "plain")
            .put("type", "charge.set_cost")
            .put("created_ms", nowMs - 5000L)
            .put("payload", new JSONObject().put("charge_uid", "chg-uid-1").put("cost", 48.75)));
        server.inboxMutations.add(new JSONObject()
            .put("mutation_id", "mut-2")
            .put("encoding", "plain")
            .put("type", "diary.upsert")
            .put("created_ms", nowMs - 4000L)
            .put("payload", new JSONObject()
                .put("uid", "diary-new-1")
                .put("ts_ms", 1_795_910_000_000L)
                .put("kind", "SERVICE")
                .put("category", "CABIN_FILTER")
                .put("status", "DONE")
                .put("cost", 120.0)
                .put("title", "Replaced cabin filter")));
        server.inboxMutations.add(new JSONObject()
            .put("mutation_id", "mut-3")
            .put("encoding", "plain")
            .put("type", "diary.resolve")
            .put("created_ms", nowMs - 3000L)
            .put("payload", new JSONObject().put("uid", "diary-open-1").put("status", "RESOLVED")));
        server.inboxMutations.add(new JSONObject()
            .put("mutation_id", "mut-4")
            .put("encoding", "plain")
            .put("type", "diary.delete")
            .put("created_ms", nowMs - 2000L)
            .put("payload", new JSONObject().put("uid", "diary-del-1")));
        server.inboxMutations.add(new JSONObject()
            .put("mutation_id", "mut-5")
            .put("encoding", "plain")
            .put("type", "trip_edit.create")
            .put("created_ms", nowMs - 1000L)
            .put("payload", new JSONObject()
                .put("uid", "te-uid-1")
                .put("kind", "SPLIT")
                .put("start_ms", 1_795_890_000_000L)
                .put("end_ms", 1_795_891_800_000L)));

        DriveSyncEngine.SyncOutcome outcome = DriveSyncEngine.syncOnce(
            server.baseUrl(), "EX2_TEST", "", store, transport, nowMs);

        assertTrue("Expected inbox sync success: " + outcome.errorDetail, outcome.ok);
        assertEquals(5, outcome.inboxApplied);
        assertEquals(5, server.ackedInboxIds.size());
        assertTrue(server.inboxMutations.isEmpty());
        assertTrue(store.readSyncMeta().pendingAckIds.isEmpty());

        assertEquals(48.75, queryDouble("SELECT cost FROM charge_session WHERE uid = 'chg-uid-1'"), 0.001);
        assertEquals("Replaced cabin filter",
            queryString("SELECT title FROM diary_event WHERE uuid = 'diary-new-1'"));
        assertEquals("RESOLVED",
            queryString("SELECT status FROM diary_event WHERE uuid = 'diary-open-1'"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM diary_event WHERE uuid = 'diary-del-1'"));
        assertEquals("SPLIT",
            queryString("SELECT kind FROM trip_edit WHERE uid = 'te-uid-1'"));
    }

    private void seedSampleHistory(String clipSha) throws SQLException {
        exec("INSERT INTO daily_stat (date, first_odo_km, last_odo_km, trip_count, charge_count, "
            + "charge_kwh, net_kwh, updated_ms) VALUES ('2026-11-28', 18400.0, 18422.6, 1, 1, "
            + "15.0, 4.2, 1795900000000)");
        insertSyncChange(SyncJournal.COL_DAILY_STAT, "2026-11-28", SyncJournal.OP_UPSERT, 10L);

        exec("INSERT INTO trip (start_ms, end_ms, odo_start_km, odo_end_km, distance_km, net_kwh, "
            + "uid, updated_ms) VALUES (1795890000000, 1795891800000, 18400.0, 18422.6, 22.6, 4.2, "
            + "'trip-uid-1', 1795891800000)");
        insertSyncChange(SyncJournal.COL_TRIP, "trip-uid-1", SyncJournal.OP_UPSERT, 20L);

        exec("INSERT INTO charge_session (start_ms, end_ms, soc_start, soc_end, kwh, cost, dismissed, "
            + "uid, updated_ms) VALUES (1795892000000, 1795895600000, 40, 80, 15.0, 22.5, 0, "
            + "'charge-uid-1', 1795895600000)");
        insertSyncChange(SyncJournal.COL_CHARGE_SESSION, "charge-uid-1", SyncJournal.OP_UPSERT, 30L);

        seedDiaryRow("diary-uid-1", 1_795_899_000_000L, "NOISE", "NOISE", "OPEN",
            "Suspension thump", clipSha);
        insertSyncChange(SyncJournal.COL_DIARY_ENTRY, "diary-uid-1", SyncJournal.OP_UPSERT, 40L);
    }

    private void seedDiaryRow(String uid, long tsMs, String kind, String category,
                              String status, String title, String clipSha) throws SQLException {
        String metaJson = clipSha != null ? "{\"clip_sha256\":\"" + clipSha + "\"}" : null;
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO diary_event (uuid, ts_ms, kind, category, status, title, meta_json, updated_ms) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, uid);
            ps.setLong(2, tsMs);
            ps.setString(3, kind);
            ps.setString(4, category);
            ps.setString(5, status);
            ps.setString(6, title);
            if (metaJson != null) {
                ps.setString(7, metaJson);
            } else {
                ps.setNull(7, Types.VARCHAR);
            }
            ps.setLong(8, tsMs);
            ps.executeUpdate();
        }
    }

    private void insertSyncChange(String collection, String uid, String op, long updatedMs)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO sync_change (collection, uid, op, updated_ms) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, collection);
            ps.setString(2, uid);
            ps.setString(3, op);
            ps.setLong(4, updatedMs);
            ps.executeUpdate();
        }
    }

    private void exec(String sql) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private long queryLong(String sql) throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }

    private double queryDouble(String sql) throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getDouble(1) : Double.NaN;
        }
    }

    private String queryString(String sql) throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    /** JDBC implementation of {@link DriveSyncStore} backed by {@link SqliteTestDb}. */
    private static final class JdbcSyncStore implements DriveSyncStore {
        final Connection conn;
        final Map<String, File> clipFilesBySha = new HashMap<>();

        JdbcSyncStore(Connection conn) {
            this.conn = conn;
        }

        @Override
        public SyncMeta readSyncMeta() {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT value_json FROM domain_config WHERE key = 'sync_state'");
                 ResultSet rs = ps.executeQuery()) {
                return rs.next() ? SyncMeta.fromJson(rs.getString(1)) : SyncMeta.empty();
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public void saveSyncMeta(SyncMeta meta) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT OR REPLACE INTO domain_config (key, value_json, updated_ms) VALUES ('sync_state', ?, ?)")) {
                ps.setString(1, meta.toJson());
                ps.setLong(2, System.currentTimeMillis());
                ps.executeUpdate();
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public void seedFullHistoryIfNeeded() {
            SyncMeta meta = readSyncMeta();
            if (!meta.seededBaseline) {
                meta.seededBaseline = true;
                saveSyncMeta(meta);
            }
        }

        @Override
        public OutboxSlice readOutboxSlice(
                long afterSeq, int maxRecords, int maxBytes, boolean includeBlobs) {
            try {
                Map<String, OutboxRow> coalesced = new LinkedHashMap<>();
                long scannedMaxSeq = afterSeq;
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT seq, collection, uid, op, updated_ms FROM sync_change "
                            + "WHERE seq > ? ORDER BY seq ASC LIMIT ?")) {
                    ps.setLong(1, afterSeq);
                    ps.setInt(2, maxRecords * 3);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            long seq = rs.getLong(1);
                            String col = rs.getString(2);
                            String uid = rs.getString(3);
                            String op = rs.getString(4);
                            long upd = rs.getLong(5);
                            scannedMaxSeq = seq;
                            if (!DriveSyncProtocol.isSyncableCollection(col)) {
                                continue;
                            }
                            coalesced.put(col + "\0" + uid, new OutboxRow(seq, col, uid, op, upd));
                        }
                    }
                }
                JSONArray changes = new JSONArray();
                Map<String, File> blobs = new LinkedHashMap<>();
                long nextSeq = afterSeq;
                boolean stoppedEarly = false;
                for (OutboxRow row : coalesced.values()) {
                    if (changes.length() >= maxRecords) {
                        stoppedEarly = true;
                        break;
                    }
                    nextSeq = Math.max(nextSeq, row.seq);
                    JSONObject ch = new JSONObject();
                    ch.put("seq", row.seq);
                    ch.put("collection", row.collection);
                    ch.put("uid", row.uid);
                    ch.put("op", row.op);
                    ch.put("updated_ms", row.updatedMs);
                    if (SyncJournal.OP_UPSERT.equals(row.op)) {
                        JSONObject record = loadRecordJson(row.collection, row.uid, includeBlobs, blobs);
                        if (record == null) {
                            continue;
                        }
                        ch.put("record", record);
                    }
                    changes.put(ch);
                }
                if (!stoppedEarly) {
                    nextSeq = Math.max(nextSeq, scannedMaxSeq);
                }
                boolean hasMore = stoppedEarly;
                return new OutboxSlice(afterSeq, nextSeq, hasMore, changes, blobs);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        private JSONObject loadRecordJson(
                String collection, String uid, boolean includeBlobs, Map<String, File> blobs)
                throws Exception {
            if (SyncJournal.COL_DAILY_STAT.equals(collection)) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT date, first_odo_km, last_odo_km, trip_count, charge_count, charge_kwh, net_kwh "
                            + "FROM daily_stat WHERE date = ?")) {
                    ps.setString(1, uid);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            return null;
                        }
                        return new JSONObject()
                            .put("date", rs.getString(1))
                            .put("first_odo_km", rs.getDouble(2))
                            .put("last_odo_km", rs.getDouble(3))
                            .put("trip_count", rs.getInt(4))
                            .put("charge_count", rs.getInt(5))
                            .put("charge_kwh", rs.getDouble(6))
                            .put("net_kwh", rs.getDouble(7));
                    }
                }
            }
            if (SyncJournal.COL_TRIP.equals(collection)) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT start_ms, end_ms, distance_km, net_kwh FROM trip WHERE uid = ?")) {
                    ps.setString(1, uid);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            return null;
                        }
                        return new JSONObject()
                            .put("start_ms", rs.getLong(1))
                            .put("end_ms", rs.getLong(2))
                            .put("distance_km", rs.getDouble(3))
                            .put("net_kwh", rs.getDouble(4));
                    }
                }
            }
            if (SyncJournal.COL_CHARGE_SESSION.equals(collection)) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT start_ms, end_ms, soc_start, soc_end, kwh, cost FROM charge_session WHERE uid = ?")) {
                    ps.setString(1, uid);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            return null;
                        }
                        JSONObject o = new JSONObject()
                            .put("start_ms", rs.getLong(1))
                            .put("end_ms", rs.getLong(2))
                            .put("soc_start_pct", rs.getInt(3))
                            .put("soc_end_pct", rs.getInt(4))
                            .put("kwh", rs.getDouble(5));
                        double cost = rs.getDouble(6);
                        o.put("cost", rs.wasNull() ? JSONObject.NULL : Double.valueOf(cost));
                        return o;
                    }
                }
            }
            if (SyncJournal.COL_DIARY_ENTRY.equals(collection)) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT ts_ms, kind, category, status, title, meta_json FROM diary_event WHERE uuid = ?")) {
                    ps.setString(1, uid);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            return null;
                        }
                        JSONObject o = new JSONObject()
                            .put("ts_ms", rs.getLong(1))
                            .put("kind", rs.getString(2))
                            .put("category", rs.getString(3))
                            .put("status", rs.getString(4))
                            .put("title", rs.getString(5));
                        String metaStr = rs.getString(6);
                        if (metaStr != null) {
                            JSONObject metaObj = new JSONObject(metaStr);
                            String sha = metaObj.optString("clip_sha256", "");
                            if (includeBlobs && !sha.isEmpty() && clipFilesBySha.containsKey(sha)) {
                                blobs.put(sha, clipFilesBySha.get(sha));
                                o.put("clip", new JSONObject().put("sha256", sha).put("mime", "video/mp4"));
                            }
                        }
                        return o;
                    }
                }
            }
            if (SyncJournal.COL_TRIP_EDIT.equals(collection)) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT kind, start_ms, end_ms, created_ms FROM trip_edit WHERE uid = ?")) {
                    ps.setString(1, uid);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            return null;
                        }
                        return new JSONObject()
                            .put("kind", rs.getString(1))
                            .put("start_ms", rs.getLong(2))
                            .put("end_ms", rs.getLong(3))
                            .put("created_ms", rs.getLong(4));
                    }
                }
            }
            return null;
        }

        @Override
        public JSONObject buildVehicleState(long nowMs) {
            try {
                return new JSONObject()
                    .put("vin_suffix", "TEST01")
                    .put("model", "Geely EX2 (Test)")
                    .put("app_version", "test")
                    .put("db_version", 41)
                    .put("timezone", "UTC")
                    .put("currency", "BRL")
                    .put("captured_ms", nowMs)
                    .put("live", new JSONObject().put("parked", true).put("is_charging", false));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public boolean applyInboxMutation(DriveSyncProtocol.InboxMutation m, long nowMs) {
            if (m == null || m.payload == null) {
                return false;
            }
            JSONObject p = m.payload;
            try {
                switch (m.type) {
                    case "charge.set_cost": {
                        try (PreparedStatement ps = conn.prepareStatement(
                                "UPDATE charge_session SET cost = ?, updated_ms = ? WHERE uid = ?")) {
                            ps.setDouble(1, p.getDouble("cost"));
                            ps.setLong(2, nowMs);
                            ps.setString(3, p.getString("charge_uid"));
                            int rows = ps.executeUpdate();
                            if (rows > 0) {
                                recordLocalChange(SyncJournal.COL_CHARGE_SESSION,
                                    p.getString("charge_uid"), SyncJournal.OP_UPSERT, nowMs);
                                return true;
                            }
                            return false;
                        }
                    }
                    case "diary.upsert": {
                        String uid = p.getString("uid");
                        try (PreparedStatement ps = conn.prepareStatement(
                                "INSERT OR REPLACE INTO diary_event "
                                    + "(uuid, ts_ms, kind, category, status, cost, title, updated_ms) "
                                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
                            ps.setString(1, uid);
                            ps.setLong(2, p.getLong("ts_ms"));
                            ps.setString(3, p.getString("kind"));
                            ps.setString(4, p.getString("category"));
                            ps.setString(5, p.getString("status"));
                            if (p.has("cost") && !p.isNull("cost")) {
                                ps.setDouble(6, p.getDouble("cost"));
                            } else {
                                ps.setNull(6, Types.REAL);
                            }
                            ps.setString(7, p.optString("title", null));
                            ps.setLong(8, nowMs);
                            ps.executeUpdate();
                        }
                        recordLocalChange(SyncJournal.COL_DIARY_ENTRY, uid, SyncJournal.OP_UPSERT, nowMs);
                        return true;
                    }
                    case "diary.resolve": {
                        String uid = p.getString("uid");
                        try (PreparedStatement ps = conn.prepareStatement(
                                "UPDATE diary_event SET status = ?, updated_ms = ? WHERE uuid = ?")) {
                            ps.setString(1, p.getString("status"));
                            ps.setLong(2, nowMs);
                            ps.setString(3, uid);
                            if (ps.executeUpdate() > 0) {
                                recordLocalChange(SyncJournal.COL_DIARY_ENTRY, uid, SyncJournal.OP_UPSERT, nowMs);
                                return true;
                            }
                            return false;
                        }
                    }
                    case "diary.delete": {
                        String uid = p.getString("uid");
                        try (PreparedStatement ps = conn.prepareStatement(
                                "DELETE FROM diary_event WHERE uuid = ?")) {
                            ps.setString(1, uid);
                            ps.executeUpdate();
                        }
                        recordLocalChange(SyncJournal.COL_DIARY_ENTRY, uid, SyncJournal.OP_DELETE, nowMs);
                        return true;
                    }
                    case "trip_edit.create": {
                        String uid = p.getString("uid");
                        try (PreparedStatement ps = conn.prepareStatement(
                                "INSERT OR REPLACE INTO trip_edit "
                                    + "(uid, kind, start_ms, end_ms, created_ms, updated_ms) "
                                    + "VALUES (?, ?, ?, ?, ?, ?)")) {
                            ps.setString(1, uid);
                            ps.setString(2, p.getString("kind"));
                            ps.setLong(3, p.getLong("start_ms"));
                            ps.setLong(4, p.getLong("end_ms"));
                            ps.setLong(5, p.optLong("created_ms", nowMs));
                            ps.setLong(6, nowMs);
                            ps.executeUpdate();
                        }
                        recordLocalChange(SyncJournal.COL_TRIP_EDIT, uid, SyncJournal.OP_UPSERT, nowMs);
                        return true;
                    }
                    default:
                        return false;
                }
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        private void recordLocalChange(String col, String uid, String op, long updatedMs)
                throws SQLException {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO sync_change (collection, uid, op, updated_ms) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, col);
                ps.setString(2, uid);
                ps.setString(3, op);
                ps.setLong(4, updatedMs);
                ps.executeUpdate();
            }
        }

        private static final class OutboxRow {
            final long seq;
            final String collection;
            final String uid;
            final String op;
            final long updatedMs;

            OutboxRow(long seq, String collection, String uid, String op, long updatedMs) {
                this.seq = seq;
                this.collection = collection;
                this.uid = uid;
                this.op = op;
                this.updatedMs = updatedMs;
            }
        }
    }

    private static final class RecordedBatch {
        final String authHeader;
        final String versionHeader;
        final String contentEncoding;
        final String payloadShaHeader;
        final String idempotencyKey;
        final byte[] uncompressedJsonBytes;
        final JSONObject envelope;

        RecordedBatch(String authHeader, String versionHeader, String contentEncoding,
                      String payloadShaHeader, String idempotencyKey,
                      byte[] uncompressedJsonBytes, JSONObject envelope) {
            this.authHeader = authHeader;
            this.versionHeader = versionHeader;
            this.contentEncoding = contentEncoding;
            this.payloadShaHeader = payloadShaHeader;
            this.idempotencyKey = idempotencyKey;
            this.uncompressedJsonBytes = uncompressedJsonBytes;
            this.envelope = envelope;
        }
    }

    /** Embedded fake DriveCompanion HTTP/1.1 server on 127.0.0.1 ephemeral port (Android-SDK safe). */
    private static final class FakeDriveCompanionServer {
        private ServerSocket serverSocket;
        private Thread acceptThread;
        private volatile boolean running;
        String requiredToken;
        String datasetEpoch;
        long committedSeq;
        long forceNext409Seq = -1L;
        String rejectBatchMissingBlobOnce;
        final Set<String> forceHeadExistsOnce = new HashSet<>();
        final Map<String, byte[]> storedBlobs = new HashMap<>();
        final List<String> putBlobShas = new CopyOnWriteArrayList<>();
        final List<RecordedBatch> receivedBatches = new CopyOnWriteArrayList<>();
        final List<JSONObject> inboxMutations = new CopyOnWriteArrayList<>();
        final List<String> ackedInboxIds = new CopyOnWriteArrayList<>();

        void start() throws IOException {
            serverSocket = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
            running = true;
            acceptThread = new Thread(this::acceptLoop, "fake-companion-http");
            acceptThread.setDaemon(true);
            acceptThread.start();
        }

        void stop() {
            running = false;
            if (serverSocket != null) {
                try {
                    serverSocket.close();
                } catch (IOException ignored) {
                    // ignore
                }
            }
            if (acceptThread != null) {
                try {
                    acceptThread.join(1000L);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        String baseUrl() {
            return "http://127.0.0.1:" + serverSocket.getLocalPort();
        }

        private void acceptLoop() {
            while (running) {
                try {
                    Socket sock = serverSocket.accept();
                    handleSocket(sock);
                } catch (IOException e) {
                    if (!running) {
                        break;
                    }
                }
            }
        }

        private void handleSocket(Socket sock) throws IOException {
            try (Socket s = sock) {
                InputStream in = s.getInputStream();
                OutputStream out = s.getOutputStream();
                String reqLine = readLine(in);
                if (reqLine == null || reqLine.isEmpty()) {
                    return;
                }
                String[] parts = reqLine.split(" ");
                if (parts.length < 2) {
                    sendJson(out, 400, "{\"error\":\"bad_request\"}");
                    return;
                }
                String method = parts[0];
                String path = URI.create(parts[1]).getPath();
                Map<String, String> headers = new HashMap<>();
                while (true) {
                    String line = readLine(in);
                    if (line == null || line.isEmpty()) {
                        break;
                    }
                    int colon = line.indexOf(':');
                    if (colon > 0) {
                        String k = line.substring(0, colon).trim().toLowerCase(Locale.US);
                        String v = line.substring(colon + 1).trim();
                        headers.put(k, v);
                    }
                }
                int contentLen = 0;
                String lenHdr = headers.get("content-length");
                if (lenHdr != null && !lenHdr.isEmpty()) {
                    contentLen = Integer.parseInt(lenHdr);
                }
                byte[] body = contentLen > 0 ? readExactly(in, contentLen) : new byte[0];

                try {
                    if (requiredToken != null && !requiredToken.isEmpty()) {
                        String auth = headers.get(DriveSyncProtocol.HEADER_AUTHORIZATION.toLowerCase(Locale.US));
                        if (!("Bearer " + requiredToken).equals(auth)) {
                            sendJson(out, 401, "{\"error\":\"unauthorized\"}");
                            return;
                        }
                    }
                    if ("GET".equals(method) && path.endsWith("/sync")) {
                        handleHandshake(out);
                    } else if (path.contains("/blobs/")) {
                        String sha = path.substring(path.indexOf("/blobs/") + "/blobs/".length());
                        handleBlob(out, method, sha, body);
                    } else if ("POST".equals(method) && path.endsWith("/batches")) {
                        handleBatch(out, headers, body);
                    } else {
                        sendJson(out, 404, "{\"error\":\"not_found\"}");
                    }
                } catch (Exception e) {
                    sendJson(out, 500, "{\"error\":\"" + e.getMessage() + "\"}");
                }
            }
        }

        private void handleHandshake(OutputStream out) throws Exception {
            JSONArray caps = new JSONArray()
                .put(DriveSyncProtocol.CAP_BLOBS_V1)
                .put(DriveSyncProtocol.CAP_INBOX_V1);
            JSONArray inboxArr = new JSONArray();
            for (JSONObject m : inboxMutations) {
                inboxArr.put(m);
            }
            JSONObject resp = new JSONObject()
                .put("protocol_version", 1)
                .put("encoding", "plain")
                .put("server_id", "fake-companion")
                .put("server_time_ms", System.currentTimeMillis())
                .put("capabilities", caps)
                .put("dataset_epoch", datasetEpoch != null ? datasetEpoch : JSONObject.NULL)
                .put("committed_seq", committedSeq)
                .put("max_batch_records", 250)
                .put("max_batch_bytes", 2_097_152)
                .put("inbox", inboxArr);
            sendJson(out, 200, resp.toString());
        }

        private void handleBlob(OutputStream out, String method, String sha, byte[] body)
                throws IOException {
            if ("HEAD".equals(method)) {
                boolean exists = storedBlobs.containsKey(sha) || forceHeadExistsOnce.remove(sha);
                sendHead(out, exists ? 200 : 404);
                return;
            }
            if ("PUT".equals(method)) {
                if (!sha.equals(DriveSyncProtocol.sha256Hex(body))) {
                    sendJson(out, 400, "{\"error\":\"sha256_mismatch\"}");
                    return;
                }
                storedBlobs.put(sha, body);
                putBlobShas.add(sha);
                sendJson(out, 201, "{\"sha256\":\"" + sha + "\"}");
                return;
            }
            sendJson(out, 405, "{\"error\":\"method_not_allowed\"}");
        }

        private void handleBatch(
                OutputStream out, Map<String, String> headers, byte[] rawBody) throws Exception {
            String enc = headers.get("content-encoding");
            byte[] plainBytes = "gzip".equalsIgnoreCase(enc)
                ? DriveSyncProtocol.gunzip(rawBody) : rawBody;
            JSONObject env = new JSONObject(new String(plainBytes, StandardCharsets.UTF_8));
            receivedBatches.add(new RecordedBatch(
                headers.get(DriveSyncProtocol.HEADER_AUTHORIZATION.toLowerCase(Locale.US)),
                headers.get(DriveSyncProtocol.HEADER_VERSION.toLowerCase(Locale.US)),
                enc,
                headers.get(DriveSyncProtocol.HEADER_PAYLOAD_SHA256.toLowerCase(Locale.US)),
                headers.get(DriveSyncProtocol.HEADER_IDEMPOTENCY_KEY.toLowerCase(Locale.US)),
                plainBytes,
                env));

            if (forceNext409Seq >= 0L) {
                long conflictSeq = forceNext409Seq;
                forceNext409Seq = -1L;
                JSONObject err = new JSONObject()
                    .put("error", "cursor_mismatch")
                    .put("server_dataset_epoch", datasetEpoch != null ? datasetEpoch : JSONObject.NULL)
                    .put("committed_seq", conflictSeq);
                sendJson(out, 409, err.toString());
                return;
            }

            if (rejectBatchMissingBlobOnce != null) {
                String missing = rejectBatchMissingBlobOnce;
                rejectBatchMissingBlobOnce = null;
                JSONObject err = new JSONObject()
                    .put("error", "missing_blobs")
                    .put("missing_blobs", new JSONArray().put(missing));
                sendJson(out, 424, err.toString());
                return;
            }

            String mode = env.getString("mode");
            String reqEpoch = env.getString("dataset_epoch");
            long baseSeq = env.getLong("base_seq");
            long nextSeq = env.getLong("next_seq");
            if (DriveSyncProtocol.MODE_REPLACE_EPOCH.equals(mode)) {
                datasetEpoch = reqEpoch;
                committedSeq = nextSeq;
            } else {
                if (datasetEpoch == null) {
                    datasetEpoch = reqEpoch;
                } else if (!datasetEpoch.equals(reqEpoch) || baseSeq != committedSeq) {
                    JSONObject err = new JSONObject()
                        .put("error", "cursor_mismatch")
                        .put("server_dataset_epoch", datasetEpoch)
                        .put("committed_seq", committedSeq);
                    sendJson(out, 409, err.toString());
                    return;
                }
                committedSeq = nextSeq;
            }

            JSONArray ackArr = env.optJSONArray("ack_inbox_ids");
            List<String> acked = new ArrayList<>();
            if (ackArr != null) {
                for (int i = 0; i < ackArr.length(); i++) {
                    String id = ackArr.getString(i);
                    acked.add(id);
                    ackedInboxIds.add(id);
                }
                inboxMutations.removeIf(m -> acked.contains(m.optString("mutation_id", "")));
            }

            JSONObject resp = new JSONObject()
                .put("committed_seq", committedSeq)
                .put("dataset_epoch", datasetEpoch)
                .put("acked_inbox_ids", new JSONArray(acked));
            sendJson(out, 200, resp.toString());
        }

        private static String readLine(InputStream in) throws IOException {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            int b;
            boolean sawAny = false;
            while ((b = in.read()) != -1) {
                sawAny = true;
                if (b == '\n') {
                    break;
                }
                if (b != '\r') {
                    buf.write(b);
                }
            }
            return sawAny ? new String(buf.toByteArray(), StandardCharsets.US_ASCII) : null;
        }

        private static byte[] readExactly(InputStream in, int len) throws IOException {
            byte[] data = new byte[len];
            int off = 0;
            while (off < len) {
                int n = in.read(data, off, len - off);
                if (n < 0) {
                    throw new EOFException("Unexpected EOF after " + off + " of " + len + " bytes");
                }
                off += n;
            }
            return data;
        }

        private static void sendHead(OutputStream out, int code) throws IOException {
            String hdr = "HTTP/1.1 " + code + " " + statusText(code) + "\r\n"
                + "Content-Length: 0\r\n"
                + "Connection: close\r\n\r\n";
            out.write(hdr.getBytes(StandardCharsets.US_ASCII));
            out.flush();
        }

        private static void sendJson(OutputStream out, int code, String json) throws IOException {
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            String hdr = "HTTP/1.1 " + code + " " + statusText(code) + "\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
            out.write(hdr.getBytes(StandardCharsets.US_ASCII));
            out.write(bytes);
            out.flush();
        }

        private static String statusText(int code) {
            switch (code) {
                case 200: return "OK";
                case 201: return "Created";
                case 400: return "Bad Request";
                case 401: return "Unauthorized";
                case 404: return "Not Found";
                case 405: return "Method Not Allowed";
                case 409: return "Conflict";
                case 424: return "Failed Dependency";
                default: return "Status";
            }
        }
    }
}
