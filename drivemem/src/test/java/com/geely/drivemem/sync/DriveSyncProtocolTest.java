package com.geely.drivemem.sync;

import com.geely.drivemem.car.SyncJournal;
import com.geely.drivemem.sensors.EnergySplit;
import com.geely.drivemem.sensors.SpeedBuckets;
import com.geely.drivemem.state.CarDiary;
import com.geely.drivemem.state.DomainConfig;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Pure-JVM unit tests for {@link DriveSyncProtocol}, {@link DriveSyncRowCodec},
 * {@link DomainConfig#mergeScheduleConfigFromJson}, and the shared {@code protocol/v1/fixtures/}.
 */
public class DriveSyncProtocolTest {

    private static final String[] EXPECTED_CANONICAL_COLLECTIONS = {
        SyncJournal.COL_DAILY_STAT,
        SyncJournal.COL_TRIP,
        SyncJournal.COL_TRIP_ROUTE,
        SyncJournal.COL_TRIP_EDIT,
        SyncJournal.COL_CHARGE_SESSION,
        SyncJournal.COL_VALET_SESSION,
        SyncJournal.COL_TOLL_BOOTH,
        SyncJournal.COL_TOLL_PASSAGE,
        SyncJournal.COL_PARKING_COST,
        SyncJournal.COL_DIARY_ENTRY,
        SyncJournal.COL_HEALTH_READING
    };

    @Test
    public void normalizeBaseUrlAcceptsHttpAndHttpsAndRejectsInvalid() {
        assertEquals("http://localhost:4000",
            DriveSyncProtocol.normalizeBaseUrl("http://localhost:4000"));
        assertEquals("http://localhost:4000",
            DriveSyncProtocol.normalizeBaseUrl("  http://localhost:4000///  "));
        assertEquals("https://companion.example.com/sub",
            DriveSyncProtocol.normalizeBaseUrl("https://companion.example.com/sub/"));

        assertNull(DriveSyncProtocol.normalizeBaseUrl(null));
        assertNull(DriveSyncProtocol.normalizeBaseUrl(""));
        assertNull(DriveSyncProtocol.normalizeBaseUrl("   "));
        assertNull(DriveSyncProtocol.normalizeBaseUrl("ftp://example.com"));
        assertNull(DriveSyncProtocol.normalizeBaseUrl("javascript:alert(1)"));
        assertNull(DriveSyncProtocol.normalizeBaseUrl("http://"));
        assertNull(DriveSyncProtocol.normalizeBaseUrl("not a url"));
    }

    @Test
    public void sanitizeVehicleIdEnforcesCharsetLengthAndFallback() {
        assertEquals("EX2_01.my-car", DriveSyncProtocol.sanitizeVehicleId("  EX2_01.my-car  "));
        assertEquals("ex201", DriveSyncProtocol.sanitizeVehicleId("ex2 @#$ 01"));
        assertEquals("ex2-ihu", DriveSyncProtocol.sanitizeVehicleId(null));
        assertEquals("ex2-ihu", DriveSyncProtocol.sanitizeVehicleId("   "));
        assertEquals("ex2-ihu", DriveSyncProtocol.sanitizeVehicleId("???!!!"));

        StringBuilder tooLong = new StringBuilder();
        for (int i = 0; i < 80; i++) {
            tooLong.append('A');
        }
        String sanitized = DriveSyncProtocol.sanitizeVehicleId(tooLong.toString());
        assertEquals(64, sanitized.length());
    }

    @Test
    public void sha256HexComputesKnownVectorsAndStreamsMultiChunkFiles() throws Exception {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            DriveSyncProtocol.sha256Hex(new byte[0]));
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            DriveSyncProtocol.sha256Hex("abc".getBytes(StandardCharsets.UTF_8)));

        byte[] multiChunk = new byte[70 * 1024 + 13];
        for (int i = 0; i < multiChunk.length; i++) {
            multiChunk[i] = (byte) ((i * 31) & 0xFF);
        }
        Path tmp = Files.createTempFile("drivesync-sha-", ".bin");
        try {
            Files.write(tmp, multiChunk);
            assertEquals(
                DriveSyncProtocol.sha256Hex(multiChunk),
                DriveSyncProtocol.sha256Hex(tmp.toFile()));
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    @Test
    public void gzipAndGunzipRoundTripUtf8Payloads() throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            sb.append("{\"seq\":").append(i).append(",\"note\":\"ação \\u26a1 ").append(i).append("\"}\n");
        }
        byte[] raw = sb.toString().getBytes(StandardCharsets.UTF_8);
        byte[] gz = DriveSyncProtocol.gzip(raw);
        assertTrue(gz.length > 0 && gz.length < raw.length);
        byte[] restored = DriveSyncProtocol.gunzip(gz);
        assertArrayEquals(raw, restored);
        assertEquals(0, DriveSyncProtocol.gunzip(new byte[0]).length);
        assertEquals(0, DriveSyncProtocol.gunzip(null).length);
    }

    @Test
    public void isSyncableCollectionMatchesExactlyElevenCanonicalCollections() {
        for (String col : EXPECTED_CANONICAL_COLLECTIONS) {
            assertTrue("Expected syncable: " + col, DriveSyncProtocol.isSyncableCollection(col));
        }
        assertFalse(DriveSyncProtocol.isSyncableCollection(SyncJournal.COL_DOMAIN_CONFIG));
        assertFalse(DriveSyncProtocol.isSyncableCollection("unknown_table"));
        assertFalse(DriveSyncProtocol.isSyncableCollection(""));
        assertFalse(DriveSyncProtocol.isSyncableCollection(null));
    }

    @Test
    public void parseBatchResponseHandlesSuccessConflictMissingBlobsAndErrors() {
        DriveSyncProtocol.BatchCommitResult ok = DriveSyncProtocol.parseBatchResponse(
            200,
            "{\"committed_seq\":42,\"dataset_epoch\":\"ep-1\",\"acked_inbox_ids\":[\"m1\",\"m2\"]}");
        assertEquals(DriveSyncProtocol.BatchCommitResult.Status.OK, ok.status);
        assertEquals(200, ok.httpCode);
        assertEquals(42L, ok.committedSeq);
        assertEquals("ep-1", ok.datasetEpoch);
        assertEquals(Arrays.asList("m1", "m2"), ok.ackedInboxIds);

        DriveSyncProtocol.BatchCommitResult conflict = DriveSyncProtocol.parseBatchResponse(
            409,
            "{\"error\":\"cursor_mismatch\",\"server_dataset_epoch\":\"ep-2\",\"committed_seq\":15}");
        assertEquals(DriveSyncProtocol.BatchCommitResult.Status.CURSOR_MISMATCH, conflict.status);
        assertEquals(409, conflict.httpCode);
        assertEquals("ep-2", conflict.datasetEpoch);
        assertEquals(15L, conflict.committedSeq);

        DriveSyncProtocol.BatchCommitResult missingBlobs = DriveSyncProtocol.parseBatchResponse(
            424,
            "{\"error\":\"missing_blobs\",\"missing_blobs\":[\"deadbeef\",\"cafebabe\"]}");
        assertEquals(DriveSyncProtocol.BatchCommitResult.Status.MISSING_BLOBS, missingBlobs.status);
        assertEquals(424, missingBlobs.httpCode);
        assertEquals(Arrays.asList("deadbeef", "cafebabe"), missingBlobs.missingBlobs);

        DriveSyncProtocol.BatchCommitResult unauthorized = DriveSyncProtocol.parseBatchResponse(
            401,
            "{\"error\":\"unauthorized\"}");
        assertEquals(DriveSyncProtocol.BatchCommitResult.Status.HTTP_ERROR, unauthorized.status);
        assertEquals(401, unauthorized.httpCode);
        assertTrue(unauthorized.errorDetail.contains("401"));
    }

    @Test
    public void parseHandshakeRejectsBadVersionOrEncoding() throws Exception {
        try {
            DriveSyncProtocol.parseHandshake("");
            fail("Expected IOException for empty handshake");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("Empty"));
        }

        try {
            DriveSyncProtocol.parseHandshake("{\"protocol_version\":2,\"encoding\":\"plain\"}");
            fail("Expected IOException for unsupported protocol_version");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("protocol_version"));
        }

        try {
            DriveSyncProtocol.parseHandshake("{\"protocol_version\":1,\"encoding\":\"zstd\"}");
            fail("Expected IOException for unsupported encoding");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("encoding"));
        }
    }

    @Test
    public void goldenProtocolFixturesParseAndMatchContract() throws Exception {
        File fixturesDir = resolveFixturesDir();
        String freshJson = readUtf8(new File(fixturesDir, "sync-fresh.json"));
        DriveSyncProtocol.HandshakeResponse fresh = DriveSyncProtocol.parseHandshake(freshJson);
        assertEquals(1, fresh.protocolVersion);
        assertEquals("plain", fresh.encoding);
        assertEquals("drive-companion-demo", fresh.serverId);
        assertTrue(fresh.hasCapability(DriveSyncProtocol.CAP_BLOBS_V1));
        assertTrue(fresh.hasCapability(DriveSyncProtocol.CAP_INBOX_V1));
        assertNull(fresh.datasetEpoch);
        assertEquals(0L, fresh.committedSeq);
        assertTrue(fresh.inbox.isEmpty());

        String activeJson = readUtf8(new File(fixturesDir, "sync-active.json"));
        DriveSyncProtocol.HandshakeResponse active = DriveSyncProtocol.parseHandshake(activeJson);
        assertEquals(1000L, active.committedSeq);
        assertEquals(1, active.inbox.size());
        DriveSyncProtocol.InboxMutation mut = active.inbox.get(0);
        assertEquals("mut-9b4a8c12-11de-4a2b-8c1f-900123456789", mut.mutationId);
        assertEquals("charge.set_cost", mut.type);
        assertNotNull(mut.payload);

        String[] batchFiles = {
            "batch-append-all-collections.json",
            "batch-delete-and-ack.json",
            "batch-heartbeat.json"
        };
        for (String name : batchFiles) {
            JSONObject env = new JSONObject(readUtf8(new File(fixturesDir, name)));
            assertEquals(1, env.getInt("protocol_version"));
            assertEquals("plain", env.getString("encoding"));
            assertTrue(env.has("vehicle_state"));
            JSONArray changes = env.getJSONArray("changes");
            for (int i = 0; i < changes.length(); i++) {
                JSONObject ch = changes.getJSONObject(i);
                assertTrue(DriveSyncProtocol.isSyncableCollection(ch.getString("collection")));
            }
        }
    }

    @Test
    public void buildBatchEnvelopeFormatsAllRequiredFields() throws Exception {
        JSONObject state = new JSONObject().put("currency", "BRL");
        JSONArray changes = new JSONArray().put(new JSONObject().put("seq", 1).put("collection", "trip"));
        JSONObject env = DriveSyncProtocol.buildBatchEnvelope(
            "b-1",
            DriveSyncProtocol.MODE_APPEND,
            "ep-1",
            0L,
            1L,
            false,
            1_795_914_300_000L,
            Collections.singletonList("mut-1"),
            state,
            changes);
        assertEquals(1, env.getInt("protocol_version"));
        assertEquals("plain", env.getString("encoding"));
        assertEquals("b-1", env.getString("batch_id"));
        assertEquals("append", env.getString("mode"));
        assertEquals("ep-1", env.getString("dataset_epoch"));
        assertEquals(0L, env.getLong("base_seq"));
        assertEquals(1L, env.getLong("next_seq"));
        assertFalse(env.getBoolean("has_more"));
        assertEquals(1, env.getJSONArray("ack_inbox_ids").length());
        assertEquals("BRL", env.getJSONObject("vehicle_state").getString("currency"));
        assertEquals(1, env.getJSONArray("changes").length());
    }

    @Test
    public void rowCodecFormatsScoresEnergySplitBucketsRouteColumnsAndHeat() throws Exception {
        assertEquals(14, DriveSyncRowCodec.ROUTE_COLUMNS.length());
        assertEquals("dt_s", DriveSyncRowCodec.ROUTE_COLUMNS.getString(0));
        assertEquals("lat", DriveSyncRowCodec.ROUTE_COLUMNS.getString(1));
        assertEquals("lon", DriveSyncRowCodec.ROUTE_COLUMNS.getString(2));

        assertNull(DriveSyncRowCodec.buildScoresObject(null, null, null, null, null, null));
        JSONObject scores = DriveSyncRowCodec.buildScoresObject(92, 88, 1, null, 2, 0);
        assertNotNull(scores);
        assertEquals(92, scores.getInt("road_score"));
        assertEquals(88, scores.getInt("driver_score"));
        assertEquals(1, scores.getInt("road_bumps"));
        assertTrue(scores.isNull("hard_brakes"));
        assertEquals(2, scores.getInt("hard_accels"));
        assertEquals(0, scores.getInt("hard_corners"));

        assertNull(DriveSyncRowCodec.buildEnergySplitObject(null));
        EnergySplit split = EnergySplit.of(10.0, 10.0, 8.6234, 1.5000, 1.8, 1800.0, 0.2);
        JSONObject splitJson = DriveSyncRowCodec.buildEnergySplitObject(split);
        assertNotNull(splitJson);
        assertEquals(Math.round(split.driveKwh * 1000.0) / 1000.0,
            splitJson.getDouble("drive_kwh"), 0.0005);
        assertEquals(Math.round(split.climateKwh * 1000.0) / 1000.0,
            splitJson.getDouble("climate_kwh"), 0.0005);
        assertEquals(Math.round(split.otherKwh * 1000.0) / 1000.0,
            splitJson.getDouble("other_kwh"), 0.0005);
        assertEquals(8.623, splitJson.getDouble("motor_out_kwh"), 0.0005);
        assertEquals(1.5, splitJson.getDouble("motor_regen_kwh"), 0.0005);

        JSONArray buckets = DriveSyncRowCodec.buildSpeedBucketsArray(
            new double[]{10.126, 20.0, -5.0, 4.5},
            new double[]{14.345, 16.0, 18.5, 22.129});
        assertEquals(4, buckets.length());
        assertEquals("0-40", buckets.getJSONObject(0).getString("label"));
        assertEquals("40-80", buckets.getJSONObject(1).getString("label"));
        assertEquals("80-120", buckets.getJSONObject(2).getString("label"));
        assertEquals("120+", buckets.getJSONObject(3).getString("label"));
        assertEquals(10.13, buckets.getJSONObject(0).getDouble("distance_km"), 0.001);
        assertEquals(0.0, buckets.getJSONObject(2).getDouble("distance_km"), 0.001);
        assertEquals(22.13, buckets.getJSONObject(3).getDouble("kwh_per_100km"), 0.001);

        double[][] hourly = new double[24][SpeedBuckets.COUNT];
        hourly[8][1] = 12.345;
        hourly[8][2] = -1.0;
        JSONArray hourlyJson = DriveSyncRowCodec.buildHourlySpeedArray(hourly);
        assertEquals(24, hourlyJson.length());
        assertEquals(12.35, hourlyJson.getJSONArray(8).getDouble(1), 0.001);
        assertEquals(0.0, hourlyJson.getJSONArray(8).getDouble(2), 0.001);

        assertNull(DriveSyncRowCodec.buildHeatObject(
            null, null, null, null, null, null, null, null, null, null, null, null));
        JSONObject heat = DriveSyncRowCodec.buildHeatObject(
            18.5, 31.2, 1000L, 75.0, 3,
            1, 60_000L, 45_000L, 10_000L, 0L, 16.0, 29.0);
        assertNotNull(heat);
        assertEquals(25.0, heat.getDouble("batt_t_avg_c"), 0.001);
        assertEquals(1, heat.getInt("full_count"));
        assertEquals(60_000L, heat.getLong("full_ms"));
        assertEquals(16.0, heat.getDouble("out_t_min_c"), 0.001);
    }

    @Test
    public void domainConfigMergeScheduleConfigPreservesUntouchedFields() throws Exception {
        CarDiary.ScheduleConfig base = new CarDiary.ScheduleConfig(
            30, 14, true,
            10_000, 20_000, 12,
            20_000, 12,
            40_000, 24,
            80_000, 48,
            80_000, 48,
            12, 48);
        base.pickupMs = 1_750_000_000_000L;
        base.pickupKm = 15.0;
        Map<CarDiary.Category, int[]> extras = new LinkedHashMap<>();
        extras.put(CarDiary.Category.WASH_DETAIL, new int[]{0, 0, 14});
        base.extras = extras;

        JSONObject patch = new JSONObject();
        patch.put("balance_days", 21);
        patch.put("cold_snap_enabled", false);
        patch.put("service_km", 15_000);
        patch.put("battery_12v_months", 36);

        CarDiary.ScheduleConfig merged = DomainConfig.mergeScheduleConfigFromJson(base, patch);
        assertEquals(21, merged.balanceDays);
        assertEquals(14, merged.tirePressureDays);
        assertFalse(merged.coldSnapEnabled);
        assertEquals(10_000, merged.tireRotationKm);
        assertEquals(15_000, merged.serviceKm);
        assertEquals(12, merged.serviceMonths);
        assertEquals(40_000, merged.brakeFluidKm);
        assertEquals(24, merged.brakeFluidMonths);
        assertEquals(80_000, merged.gearOilKm);
        assertEquals(12, merged.wipersMonths);
        assertEquals(36, merged.battery12vMonths);
        assertEquals(1_750_000_000_000L, merged.pickupMs);
        assertEquals(15.0, merged.pickupKm, 0.001);
        assertArrayEquals(new int[]{0, 0, 14}, merged.extras.get(CarDiary.Category.WASH_DETAIL));
    }

    private static File resolveFixturesDir() {
        File fromRoot = new File("protocol/v1/fixtures");
        if (fromRoot.isDirectory()) {
            return fromRoot;
        }
        File fromModule = new File("../protocol/v1/fixtures");
        assertTrue("Cannot locate protocol/v1/fixtures directory", fromModule.isDirectory());
        return fromModule;
    }

    private static String readUtf8(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
