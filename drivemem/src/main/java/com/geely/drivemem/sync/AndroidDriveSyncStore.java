package com.geely.drivemem.sync;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;

import com.geely.drivemem.BuildConfig;
import com.geely.drivemem.car.CarActor;
import com.geely.drivemem.car.CarDb;
import com.geely.drivemem.car.EntityBus;
import com.geely.drivemem.car.SyncJournal;
import com.geely.drivemem.car.TelemetryTick;
import com.geely.drivemem.net.MqttReporter;
import com.geely.drivemem.sensors.Aux12vMonitor;
import com.geely.drivemem.sensors.BatteryUse;
import com.geely.drivemem.sensors.DailyStatsProvider;
import com.geely.drivemem.sensors.EnergySplit;
import com.geely.drivemem.sensors.SpeedBuckets;
import com.geely.drivemem.state.CarDiary;
import com.geely.drivemem.state.CarState;
import com.geely.drivemem.state.ChargeSession;
import com.geely.drivemem.state.DomainConfig;
import com.geely.drivemem.state.ParkingCost;
import com.geely.drivemem.state.TollTracker;
import com.geely.drivemem.state.TripEditStore;
import com.geely.drivemem.state.TripSession;
import com.geely.drivemem.state.ValetSession;
import com.geely.drivemem.util.DiaryClipTrimmer;
import com.geely.drivemem.util.Prefs;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TimeZone;

/**
 * Android {@link DriveSyncStore} backed by {@link CarDb}, {@link DomainConfig}, {@link Prefs},
 * {@link CarActor}, and {@link DiaryClipTrimmer}.
 */
public final class AndroidDriveSyncStore implements DriveSyncStore {
    private static final String TAG = "DriveSync";
    private static final String KEY_SYNC_STATE = "sync_state";

    private final Context app;

    public AndroidDriveSyncStore(Context ctx) {
        this.app = ctx.getApplicationContext();
    }

    @Override
    public SyncMeta readSyncMeta() {
        String raw = DomainConfig.readString(CarDb.get(app).db(), KEY_SYNC_STATE);
        return SyncMeta.fromJson(raw);
    }

    @Override
    public void saveSyncMeta(SyncMeta meta) {
        if (meta == null) {
            return;
        }
        final String json = meta.toJson();
        final long now = System.currentTimeMillis();
        CarDb.get(app).writeTxSync(db -> {
            DomainConfig.putJson(db, KEY_SYNC_STATE, json, now);
            return Boolean.TRUE;
        });
    }

    @Override
    public void seedFullHistoryIfNeeded() {
        SyncMeta meta = readSyncMeta();
        if (meta.seededBaseline) {
            return;
        }
        CarDb.get(app).writeTxSync(db -> {
            SyncMeta current = SyncMeta.fromJson(DomainConfig.readString(db, KEY_SYNC_STATE));
            if (current.seededBaseline) {
                return Boolean.TRUE;
            }
            seedCollection(db, SyncJournal.COL_DAILY_STAT,
                "SELECT date, COALESCE(updated_ms, 0) FROM daily_stat ORDER BY date ASC");
            seedCollection(db, SyncJournal.COL_TRIP,
                "SELECT uid, COALESCE(updated_ms, COALESCE(end_ms, start_ms)) FROM trip "
                    + "WHERE end_ms IS NOT NULL AND uid IS NOT NULL ORDER BY start_ms ASC");
            seedCollection(db, SyncJournal.COL_TRIP_ROUTE,
                "SELECT t.uid, COALESCE(t.updated_ms, COALESCE(t.end_ms, t.start_ms)) "
                    + "FROM trip t WHERE t.end_ms IS NOT NULL AND t.uid IS NOT NULL "
                    + "AND EXISTS (SELECT 1 FROM trip_point p WHERE p.trip_id = t.id) "
                    + "ORDER BY t.start_ms ASC");
            seedCollection(db, SyncJournal.COL_TRIP_EDIT,
                "SELECT uid, COALESCE(updated_ms, created_ms) FROM trip_edit "
                    + "WHERE uid IS NOT NULL ORDER BY id ASC");
            seedCollection(db, SyncJournal.COL_CHARGE_SESSION,
                "SELECT uid, COALESCE(updated_ms, end_ms) FROM charge_session "
                    + "WHERE uid IS NOT NULL ORDER BY start_ms ASC");
            seedCollection(db, SyncJournal.COL_VALET_SESSION,
                "SELECT uid, COALESCE(updated_ms, COALESCE(end_ms, start_ms)) FROM valet_session "
                    + "WHERE end_ms IS NOT NULL AND uid IS NOT NULL ORDER BY start_ms ASC");
            seedCollection(db, SyncJournal.COL_TOLL_BOOTH,
                "SELECT uuid, COALESCE(updated_ms, 0) FROM toll_booth WHERE uuid IS NOT NULL ORDER BY id ASC");
            seedCollection(db, SyncJournal.COL_TOLL_PASSAGE,
                "SELECT uuid, ts_ms FROM toll_passage WHERE uuid IS NOT NULL ORDER BY ts_ms ASC");
            seedCollection(db, SyncJournal.COL_PARKING_COST,
                "SELECT uuid, COALESCE(updated_ms, start_ms) FROM parking_cost "
                    + "WHERE uuid IS NOT NULL ORDER BY start_ms ASC");
            seedCollection(db, SyncJournal.COL_DIARY_ENTRY,
                "SELECT uuid, COALESCE(updated_ms, ts_ms) FROM diary_event "
                    + "WHERE uuid IS NOT NULL ORDER BY ts_ms ASC, id ASC");
            seedCollection(db, SyncJournal.COL_HEALTH_READING,
                "SELECT uid, COALESCE(updated_ms, ts_ms) FROM battery_health_reading "
                    + "WHERE uid IS NOT NULL ORDER BY ts_ms ASC");
            seedCollection(db, SyncJournal.COL_HEALTH_READING,
                "SELECT uid, COALESCE(updated_ms, ts_ms) FROM aux_12v_reading "
                    + "WHERE uid IS NOT NULL ORDER BY ts_ms ASC");

            current.seededBaseline = true;
            DomainConfig.putJson(db, KEY_SYNC_STATE, current.toJson(), System.currentTimeMillis());
            return Boolean.TRUE;
        });
    }

    private static void seedCollection(SQLiteDatabase db, String collection, String query) {
        try (Cursor c = db.rawQuery(query, null)) {
            while (c.moveToNext()) {
                String uid = c.getString(0);
                long upd = c.isNull(1) ? 0L : c.getLong(1);
                if (uid == null || uid.isEmpty()) {
                    continue;
                }
                if (!hasPendingOrExistingChange(db, collection, uid)) {
                    SyncJournal.recordUpsert(db, collection, uid, upd);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "seedCollection " + collection + ": " + t);
        }
    }

    private static boolean hasPendingOrExistingChange(
            SQLiteDatabase db, String collection, String uid) {
        try (Cursor c = db.rawQuery(
                "SELECT 1 FROM sync_change WHERE collection = ? AND uid = ? LIMIT 1",
                new String[]{collection, uid})) {
            return c.moveToFirst();
        }
    }

    @Override
    public OutboxSlice readOutboxSlice(
            long afterSeq, int maxRecords, int maxBytes, boolean includeBlobs) {
        SQLiteDatabase db = CarDb.get(app).db();
        int scanLimit = Math.max(maxRecords * 3, maxRecords + 50);
        Map<String, OutboxRow> coalesced = new LinkedHashMap<>();
        long maxScannedSeq = afterSeq;
        boolean hitScanLimit = false;
        int scannedRows = 0;

        try (Cursor c = db.rawQuery(
                "SELECT seq, collection, uid, op, updated_ms FROM sync_change "
                    + "WHERE seq > ? ORDER BY seq ASC LIMIT ?",
                new String[]{String.valueOf(afterSeq), String.valueOf(scanLimit)})) {
            while (c.moveToNext()) {
                scannedRows++;
                long seq = c.getLong(0);
                String col = c.getString(1);
                String uid = c.getString(2);
                String op = c.getString(3);
                long upd = c.getLong(4);
                maxScannedSeq = seq;
                if (!DriveSyncProtocol.isSyncableCollection(col)
                        || uid == null || uid.isEmpty()) {
                    continue;
                }
                String key = col + "\0" + uid;
                coalesced.put(key, new OutboxRow(seq, col, uid, op, upd));
                if (coalesced.size() >= maxRecords * 2) {
                    hitScanLimit = true;
                    break;
                }
            }
        }
        if (scannedRows >= scanLimit) {
            hitScanLimit = true;
        }

        JSONArray changes = new JSONArray();
        Map<String, File> referencedBlobs = new LinkedHashMap<>();
        long committedSeq = afterSeq;
        int estBytes = 0;
        boolean stoppedEarly = false;

        for (OutboxRow row : coalesced.values()) {
            if (changes.length() >= maxRecords) {
                stoppedEarly = true;
                break;
            }
            JSONObject item = materializeChange(db, row, referencedBlobs, includeBlobs);
            if (item == null) {
                committedSeq = Math.max(committedSeq, row.seq);
                continue;
            }
            int itemBytes = item.toString().getBytes(StandardCharsets.UTF_8).length;
            if (changes.length() > 0 && estBytes + itemBytes > maxBytes) {
                stoppedEarly = true;
                break;
            }
            changes.put(item);
            estBytes += itemBytes;
            committedSeq = row.seq;
        }

        if (!stoppedEarly) {
            committedSeq = Math.max(committedSeq, maxScannedSeq);
        }
        boolean hasMore = stoppedEarly || hitScanLimit;
        if (!hasMore && maxScannedSeq > committedSeq) {
            committedSeq = maxScannedSeq;
        }
        if (hasMore) {
            try (Cursor more = db.rawQuery(
                    "SELECT 1 FROM sync_change WHERE seq > ? LIMIT 1",
                    new String[]{String.valueOf(committedSeq)})) {
                hasMore = more.moveToFirst();
            }
        }
        return new OutboxSlice(afterSeq, committedSeq, hasMore, changes, referencedBlobs);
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

    private JSONObject materializeChange(
            SQLiteDatabase db,
            OutboxRow row,
            Map<String, File> referencedBlobs,
            boolean includeBlobs) {
        try {
            JSONObject item = new JSONObject();
            item.put("seq", row.seq);
            item.put("collection", row.collection);
            item.put("uid", row.uid);
            item.put("updated_ms", Math.max(0L, row.updatedMs));

            if (SyncJournal.OP_DELETE.equals(row.op)) {
                item.put("op", SyncJournal.OP_DELETE);
                return item;
            }

            JSONObject data = buildRecordData(
                db, row.collection, row.uid, referencedBlobs, includeBlobs);
            if (data == null) {
                item.put("op", SyncJournal.OP_DELETE);
                return item;
            }
            item.put("op", SyncJournal.OP_UPSERT);
            item.put("data", data);
            return item;
        } catch (JSONException e) {
            Log.w(TAG, "materializeChange " + row.collection + "/" + row.uid + ": " + e);
            return null;
        }
    }

    private JSONObject buildRecordData(
            SQLiteDatabase db,
            String collection,
            String uid,
            Map<String, File> referencedBlobs,
            boolean includeBlobs) throws JSONException {
        switch (collection) {
            case SyncJournal.COL_DAILY_STAT:
                return buildDailyStat(db, uid);
            case SyncJournal.COL_TRIP:
                return buildTrip(db, uid);
            case SyncJournal.COL_TRIP_ROUTE:
                return buildTripRoute(db, uid);
            case SyncJournal.COL_TRIP_EDIT:
                return buildTripEdit(db, uid);
            case SyncJournal.COL_CHARGE_SESSION:
                return buildChargeSession(db, uid);
            case SyncJournal.COL_VALET_SESSION:
                return buildValetSession(db, uid);
            case SyncJournal.COL_TOLL_BOOTH:
                return buildTollBooth(db, uid);
            case SyncJournal.COL_TOLL_PASSAGE:
                return buildTollPassage(db, uid);
            case SyncJournal.COL_PARKING_COST:
                return buildParkingCost(db, uid);
            case SyncJournal.COL_DIARY_ENTRY:
                return buildDiaryEntry(db, uid, referencedBlobs, includeBlobs);
            case SyncJournal.COL_HEALTH_READING:
                return buildHealthReading(db, uid);
            default:
                return null;
        }
    }

    private JSONObject buildDailyStat(SQLiteDatabase db, String dateStr) throws JSONException {
        String todayStr = LocalDate.now(ZoneId.systemDefault()).toString();
        try (Cursor c = db.rawQuery(
                "SELECT date, first_odo_km, last_odo_km, first_battery_pct, last_battery_pct, "
                    + "min_battery_pct, max_battery_pct, avg_speed_kmh, max_speed_kmh, "
                    + "min_temp_c, avg_temp_c, max_temp_c, ascent_m, descent_m, "
                    + "trip_count, driving_minutes, charge_count, charge_kwh, charge_cost, "
                    + "discharge_kwh, regen_kwh, net_kwh, energy_source, "
                    + "batt_t_min, batt_t_max, batt_t_max_ms, batt_t_sum, batt_t_n, "
                    + "full_n, full_ms, full_longest_ms, below10_ms, below20_ms, "
                    + "out_t_min, out_t_max, moving_ms "
                    + "FROM daily_stat WHERE date = ?",
                new String[]{dateStr})) {
            if (!c.moveToFirst()) {
                return null;
            }
            double firstOdo = c.getDouble(1);
            double lastOdo = c.getDouble(2);
            double distKm = Math.max(0.0, lastOdo - firstOdo);
            Integer firstBatt = c.isNull(3) ? null : c.getInt(3);
            Integer lastBatt = c.isNull(4) ? null : c.getInt(4);

            JSONObject obj = new JSONObject();
            obj.put("date", dateStr);
            obj.put("frozen", dateStr.compareTo(todayStr) < 0);
            obj.put("first_odo_km", firstOdo);
            obj.put("last_odo_km", lastOdo);
            obj.put("distance_km", distKm);
            DriveSyncRowCodec.putNullableInt(obj, "first_battery_pct", firstBatt);
            DriveSyncRowCodec.putNullableInt(obj, "last_battery_pct", lastBatt);
            DriveSyncRowCodec.putNullableInt(obj, "min_battery_pct", c.isNull(5) ? null : c.getInt(5));
            DriveSyncRowCodec.putNullableInt(obj, "max_battery_pct", c.isNull(6) ? null : c.getInt(6));
            DriveSyncRowCodec.putNullableNumber(obj, "avg_speed_kmh", c.isNull(7) ? null : c.getDouble(7));
            DriveSyncRowCodec.putNullableNumber(obj, "max_speed_kmh", c.isNull(8) ? null : c.getDouble(8));
            DriveSyncRowCodec.putNullableNumber(obj, "driving_minutes", c.isNull(15) ? null : c.getDouble(15));
            Double movingMin = c.isNull(35) ? null : (c.getLong(35) / 60_000.0);
            DriveSyncRowCodec.putNullableNumber(obj, "moving_minutes", movingMin);
            DriveSyncRowCodec.putNullableNumber(obj, "min_temp_c", c.isNull(9) ? null : c.getDouble(9));
            DriveSyncRowCodec.putNullableNumber(obj, "avg_temp_c", c.isNull(10) ? null : c.getDouble(10));
            DriveSyncRowCodec.putNullableNumber(obj, "max_temp_c", c.isNull(11) ? null : c.getDouble(11));
            obj.put("ascent_m", c.getDouble(12));
            obj.put("descent_m", c.getDouble(13));
            obj.put("trip_count", Math.max(0, c.getInt(14)));
            obj.put("charge_count", Math.max(0, c.getInt(16)));
            obj.put("charge_kwh", c.getDouble(17));
            obj.put("charge_cost", c.getDouble(18));
            obj.put("discharge_kwh", c.getDouble(19));
            obj.put("regen_kwh", c.getDouble(20));
            obj.put("net_kwh", c.getDouble(21));
            DriveSyncRowCodec.putNullableString(obj, "energy_source", c.isNull(22) ? null : c.getString(22));

            long dayStartMs = LocalDate.parse(dateStr).atStartOfDay(ZoneId.systemDefault())
                .toInstant().toEpochMilli();
            long dayEndMs = LocalDate.parse(dateStr).plusDays(1).atStartOfDay(ZoneId.systemDefault())
                .toInstant().toEpochMilli();
            double usedPct = BatteryUse.ofDay(db, dateStr, dayStartMs, dayEndMs,
                firstBatt != null ? firstBatt : -1, lastBatt != null ? lastBatt : -1);
            obj.put("used_pct", usedPct > 0.0 ? usedPct : JSONObject.NULL);

            if (hasRawSamplesForDay(db, dayStartMs, dayEndMs)) {
                DailyStatsProvider.HourlySpeedData hourly =
                    DailyStatsProvider.getHourlySpeedData(app, dateStr);
                obj.put("hourly_speed_km", DriveSyncRowCodec.buildHourlySpeedArray(hourly.km));

                DailyStatsProvider.SpeedBucket[] buckets =
                    DailyStatsProvider.getSpeedBucketEfficiency(app, dateStr);
                double[] dKm = new double[SpeedBuckets.COUNT];
                double[] eff = new double[SpeedBuckets.COUNT];
                for (int i = 0; i < Math.min(SpeedBuckets.COUNT, buckets.length); i++) {
                    dKm[i] = buckets[i].distanceKm;
                    eff[i] = buckets[i].kwh100km;
                }
                obj.put("speed_buckets", DriveSyncRowCodec.buildSpeedBucketsArray(dKm, eff));
            } else {
                obj.put("hourly_speed_km", JSONObject.NULL);
                obj.put("speed_buckets", JSONObject.NULL);
            }

            JSONObject heat = DriveSyncRowCodec.buildHeatObject(
                c.isNull(23) ? null : c.getDouble(23),
                c.isNull(24) ? null : c.getDouble(24),
                c.isNull(25) ? null : c.getLong(25),
                c.isNull(26) ? null : c.getDouble(26),
                c.isNull(27) ? null : c.getInt(27),
                c.isNull(28) ? null : c.getInt(28),
                c.isNull(29) ? null : c.getLong(29),
                c.isNull(30) ? null : c.getLong(30),
                c.isNull(31) ? null : c.getLong(31),
                c.isNull(32) ? null : c.getLong(32),
                c.isNull(33) ? null : c.getDouble(33),
                c.isNull(34) ? null : c.getDouble(34));
            obj.put("heat", heat != null ? heat : JSONObject.NULL);
            return obj;
        }
    }

    private static boolean hasRawSamplesForDay(SQLiteDatabase db, long startMs, long endMs) {
        try (Cursor c = db.rawQuery(
                "SELECT 1 FROM telemetry_sample WHERE ts_ms >= ? AND ts_ms < ? LIMIT 1",
                new String[]{String.valueOf(startMs), String.valueOf(endMs)})) {
            return c.moveToFirst();
        }
    }

    private JSONObject buildTrip(SQLiteDatabase db, String uid) throws JSONException {
        try (Cursor c = db.rawQuery(
                "SELECT t.id, t.start_ms, t.end_ms, t.duration_s, t.moving_s, t.distance_km, "
                    + "t.odo_start_km, t.odo_end_km, t.soc_start_pct, t.soc_end_pct, "
                    + "t.soc_raw_start_pct, t.soc_raw_end_pct, t.max_speed_kmh, t.avg_temp_c, "
                    + "t.ascent_m, t.descent_m, t.spent_kwh, t.regen_kwh, t.net_kwh, "
                    + "t.estimated_net_kwh, t.energy_source, t.can_net_kwh, t.drive_spent_kwh, "
                    + "t.drive_regen_kwh, t.climate_raw_kwh, t.climate_on_s, t.fan_kwh, "
                    + "t.road_score, t.driver_score, t.road_bumps, t.hard_brakes, "
                    + "t.hard_accels, t.hard_corners "
                    + "FROM trip t WHERE t.uid = ?",
                new String[]{uid})) {
            if (!c.moveToFirst() || c.isNull(2)) {
                return null;
            }
            long tripId = c.getLong(0);
            long startMs = c.getLong(1);
            long endMs = c.getLong(2);
            long durationS = c.isNull(3)
                ? Math.max(0L, (endMs - startMs) / 1000L) : Math.max(0L, c.getLong(3));
            Double odoStart = c.isNull(6) ? null : c.getDouble(6);
            Double odoEnd = c.isNull(7) ? null : c.getDouble(7);
            double distanceKm;
            if (!c.isNull(5)) {
                distanceKm = Math.max(0.0, c.getDouble(5));
            } else if (odoStart != null && odoEnd != null && odoEnd >= odoStart) {
                distanceKm = odoEnd - odoStart;
            } else {
                distanceKm = 0.0;
            }

            boolean inValet = false;
            try (Cursor vc = db.rawQuery(
                    "SELECT 1 FROM valet_session v WHERE ? >= v.start_ms "
                        + "AND ? < COALESCE(v.end_ms, 9223372036854775807) LIMIT 1",
                    new String[]{String.valueOf(startMs), String.valueOf(startMs)})) {
                inValet = vc.moveToFirst();
            }

            JSONObject obj = new JSONObject();
            obj.put("start_ms", startMs);
            obj.put("end_ms", endMs);
            obj.put("duration_s", durationS);
            DriveSyncRowCodec.putNullableLong(obj, "moving_s", c.isNull(4) ? null : Math.max(0L, c.getLong(4)));
            obj.put("in_valet", inValet);
            obj.put("distance_km", distanceKm);
            DriveSyncRowCodec.putNullableNumber(obj, "odo_start_km", odoStart);
            DriveSyncRowCodec.putNullableNumber(obj, "odo_end_km", odoEnd);
            DriveSyncRowCodec.putNullableInt(obj, "soc_start_pct", c.isNull(8) ? null : c.getInt(8));
            DriveSyncRowCodec.putNullableInt(obj, "soc_end_pct", c.isNull(9) ? null : c.getInt(9));
            DriveSyncRowCodec.putNullableNumber(obj, "soc_raw_start_pct", c.isNull(10) ? null : c.getDouble(10));
            DriveSyncRowCodec.putNullableNumber(obj, "soc_raw_end_pct", c.isNull(11) ? null : c.getDouble(11));
            DriveSyncRowCodec.putNullableNumber(obj, "max_speed_kmh", c.isNull(12) ? null : c.getDouble(12));
            DriveSyncRowCodec.putNullableNumber(obj, "avg_temp_c", c.isNull(13) ? null : c.getDouble(13));
            DriveSyncRowCodec.putNullableNumber(obj, "ascent_m", c.isNull(14) ? null : c.getDouble(14));
            DriveSyncRowCodec.putNullableNumber(obj, "descent_m", c.isNull(15) ? null : c.getDouble(15));
            DriveSyncRowCodec.putNullableNumber(obj, "spent_kwh", c.isNull(16) ? null : c.getDouble(16));
            DriveSyncRowCodec.putNullableNumber(obj, "regen_kwh", c.isNull(17) ? null : c.getDouble(17));
            Double netKwh = c.isNull(18) ? null : c.getDouble(18);
            DriveSyncRowCodec.putNullableNumber(obj, "net_kwh", netKwh);
            DriveSyncRowCodec.putNullableNumber(obj, "estimated_net_kwh", c.isNull(19) ? null : c.getDouble(19));
            DriveSyncRowCodec.putNullableString(obj, "energy_source", c.isNull(20) ? null : c.getString(20));

            JSONArray segArr = new JSONArray();
            try (Cursor sc = db.rawQuery(
                    "SELECT start_ms, end_ms, source, net_kwh FROM trip_energy_segment "
                        + "WHERE trip_id = ? ORDER BY start_ms ASC",
                    new String[]{String.valueOf(tripId)})) {
                while (sc.moveToNext()) {
                    JSONObject seg = new JSONObject();
                    seg.put("start_ms", sc.getLong(0));
                    seg.put("end_ms", sc.getLong(1));
                    seg.put("source", sc.getString(2));
                    seg.put("net_kwh", sc.getDouble(3));
                    segArr.put(seg);
                }
            }
            obj.put("energy_segments", segArr.length() > 0 ? segArr : JSONObject.NULL);

            if (!c.isNull(21) && netKwh != null) {
                EnergySplit split = EnergySplit.of(
                    netKwh.doubleValue(),
                    c.getDouble(21),
                    c.isNull(22) ? 0.0 : c.getDouble(22),
                    c.isNull(23) ? 0.0 : c.getDouble(23),
                    c.isNull(24) ? 0.0 : c.getDouble(24),
                    c.isNull(25) ? 0.0 : c.getDouble(25),
                    c.isNull(26) ? 0.0 : c.getDouble(26));
                obj.put("energy_split", DriveSyncRowCodec.buildEnergySplitObject(split));
            } else {
                obj.put("energy_split", JSONObject.NULL);
            }

            JSONObject scores = DriveSyncRowCodec.buildScoresObject(
                c.isNull(27) ? null : c.getInt(27),
                c.isNull(28) ? null : c.getInt(28),
                c.isNull(29) ? null : c.getInt(29),
                c.isNull(30) ? null : c.getInt(30),
                c.isNull(31) ? null : c.getInt(31),
                c.isNull(32) ? null : c.getInt(32));
            obj.put("scores", scores != null ? scores : JSONObject.NULL);
            return obj;
        }
    }

    private JSONObject buildTripRoute(SQLiteDatabase db, String tripUid) throws JSONException {
        long tripId;
        long t0Ms;
        long endMs;
        try (Cursor tc = db.rawQuery(
                "SELECT id, start_ms, end_ms FROM trip WHERE uid = ?",
                new String[]{tripUid})) {
            if (!tc.moveToFirst() || tc.isNull(2)) {
                return null;
            }
            tripId = tc.getLong(0);
            t0Ms = tc.getLong(1);
            endMs = tc.getLong(2);
        }

        JSONArray points = new JSONArray();
        try (Cursor pc = db.rawQuery(
                "SELECT ts_ms, lat, lon, alt_m, speed_kmh, bearing, accuracy_m, "
                    + "drive_mode, regen_mode, power_kw, spent_kwh, regen_kwh, "
                    + "road_rms_z, road_peak_z FROM trip_point WHERE trip_id = ? ORDER BY ts_ms ASC",
                new String[]{String.valueOf(tripId)})) {
            while (pc.moveToNext()) {
                JSONArray row = new JSONArray();
                long dtSec = Math.max(0L, (pc.getLong(0) - t0Ms) / 1000L);
                row.put(dtSec);
                row.put(pc.getDouble(1));
                row.put(pc.getDouble(2));
                row.put(pc.isNull(3) ? JSONObject.NULL : pc.getDouble(3));
                row.put(pc.isNull(4) ? JSONObject.NULL : pc.getDouble(4));
                row.put(pc.isNull(5) ? JSONObject.NULL : pc.getDouble(5));
                row.put(pc.isNull(6) ? JSONObject.NULL : pc.getDouble(6));
                row.put(pc.isNull(7) ? JSONObject.NULL : pc.getInt(7));
                row.put(pc.isNull(8) ? JSONObject.NULL : pc.getInt(8));
                row.put(pc.isNull(9) ? JSONObject.NULL : pc.getDouble(9));
                row.put(pc.isNull(10) ? JSONObject.NULL : pc.getDouble(10));
                row.put(pc.isNull(11) ? JSONObject.NULL : pc.getDouble(11));
                row.put(pc.isNull(12) ? JSONObject.NULL : pc.getDouble(12));
                row.put(pc.isNull(13) ? JSONObject.NULL : pc.getDouble(13));
                points.put(row);
            }
        }

        JSONArray stops = new JSONArray();
        try (Cursor sc = db.rawQuery(
                "SELECT start_ms, end_ms FROM park_session "
                    + "WHERE end_ms IS NOT NULL AND start_ms >= ? AND end_ms <= ? ORDER BY start_ms ASC",
                new String[]{String.valueOf(t0Ms), String.valueOf(endMs)})) {
            while (sc.moveToNext()) {
                JSONObject stop = new JSONObject();
                stop.put("start_ms", sc.getLong(0));
                stop.put("end_ms", sc.getLong(1));
                stops.put(stop);
            }
        }

        JSONObject obj = new JSONObject();
        obj.put("trip_uid", tripUid);
        obj.put("t0_ms", t0Ms);
        obj.put("columns", DriveSyncRowCodec.ROUTE_COLUMNS);
        obj.put("points", points);
        obj.put("park_stops", stops);
        return obj;
    }

    private JSONObject buildTripEdit(SQLiteDatabase db, String uid) throws JSONException {
        try (Cursor c = db.rawQuery(
                "SELECT e.kind, t.uid, e.start_ms, e.end_ms, e.created_ms "
                    + "FROM trip_edit e LEFT JOIN trip t ON t.id = e.trip_id WHERE e.uid = ?",
                new String[]{uid})) {
            if (!c.moveToFirst()) {
                return null;
            }
            JSONObject obj = new JSONObject();
            obj.put("kind", c.getString(0));
            DriveSyncRowCodec.putNullableString(obj, "trip_uid", c.isNull(1) ? null : c.getString(1));
            obj.put("start_ms", c.getLong(2));
            obj.put("end_ms", c.getLong(3));
            obj.put("created_ms", c.getLong(4));
            return obj;
        }
    }

    private JSONObject buildChargeSession(SQLiteDatabase db, String uid) throws JSONException {
        try (Cursor c = db.rawQuery(
                "SELECT start_ms, end_ms, soc_start, soc_end, kwh, kwh_battery, avg_power_w, "
                    + "max_charge_v, samples, odo_start_km, cost, dismissed, lat, lon, curve_json "
                    + "FROM charge_session WHERE uid = ?",
                new String[]{uid})) {
            if (!c.moveToFirst()) {
                return null;
            }
            JSONObject obj = new JSONObject();
            obj.put("start_ms", c.getLong(0));
            obj.put("end_ms", c.getLong(1));
            obj.put("soc_start_pct", c.isNull(2) ? 0 : c.getInt(2));
            obj.put("soc_end_pct", c.isNull(3) ? 0 : c.getInt(3));
            obj.put("kwh", c.isNull(4) ? 0.0 : c.getDouble(4));
            DriveSyncRowCodec.putNullableNumber(obj, "kwh_battery", c.isNull(5) ? null : c.getDouble(5));
            Double avgPowerKw = c.isNull(6) ? null : (c.getDouble(6) / 1000.0);
            DriveSyncRowCodec.putNullableNumber(obj, "avg_power_kw", avgPowerKw);
            Double maxV = c.isNull(7) ? null : c.getDouble(7);
            DriveSyncRowCodec.putNullableNumber(obj, "max_charge_v", maxV);
            Boolean isDcfc = maxV != null ? Boolean.valueOf(ChargeSession.isDcfc(maxV.doubleValue())) : null;
            DriveSyncRowCodec.putNullableBoolean(obj, "is_dcfc", isDcfc);
            DriveSyncRowCodec.putNullableInt(obj, "samples", c.isNull(8) ? null : c.getInt(8));
            DriveSyncRowCodec.putNullableNumber(obj, "odo_start_km", c.isNull(9) ? null : c.getDouble(9));
            DriveSyncRowCodec.putNullableNumber(obj, "cost", c.isNull(10) ? null : c.getDouble(10));
            obj.put("dismissed", c.getInt(11) != 0);
            DriveSyncRowCodec.putNullableNumber(obj, "lat", c.isNull(12) ? null : c.getDouble(12));
            DriveSyncRowCodec.putNullableNumber(obj, "lon", c.isNull(13) ? null : c.getDouble(13));

            String curveRaw = c.isNull(14) ? null : c.getString(14);
            if (curveRaw != null && !curveRaw.isEmpty()) {
                try {
                    obj.put("curve", new JSONObject(curveRaw));
                } catch (JSONException ignored) {
                    obj.put("curve", JSONObject.NULL);
                }
            } else {
                obj.put("curve", JSONObject.NULL);
            }
            return obj;
        }
    }

    private JSONObject buildValetSession(SQLiteDatabase db, String uid) throws JSONException {
        try (Cursor c = db.rawQuery(
                "SELECT start_ms, end_ms, start_odo_km, end_odo_km, start_soc, end_soc, "
                    + "max_speed_kmh, max_power_kw, road_score, driver_score, road_bumps, "
                    + "hard_brakes, hard_accels, hard_corners FROM valet_session WHERE uid = ?",
                new String[]{uid})) {
            if (!c.moveToFirst() || c.isNull(1)) {
                return null;
            }
            JSONObject obj = new JSONObject();
            obj.put("start_ms", c.getLong(0));
            obj.put("end_ms", c.getLong(1));
            DriveSyncRowCodec.putNullableNumber(obj, "start_odo_km", c.isNull(2) ? null : c.getDouble(2));
            DriveSyncRowCodec.putNullableNumber(obj, "end_odo_km", c.isNull(3) ? null : c.getDouble(3));
            DriveSyncRowCodec.putNullableInt(obj, "start_soc_pct", c.isNull(4) ? null : c.getInt(4));
            DriveSyncRowCodec.putNullableInt(obj, "end_soc_pct", c.isNull(5) ? null : c.getInt(5));
            DriveSyncRowCodec.putNullableNumber(obj, "max_speed_kmh", c.isNull(6) ? null : c.getDouble(6));
            DriveSyncRowCodec.putNullableNumber(obj, "max_power_kw", c.isNull(7) ? null : c.getDouble(7));
            JSONObject scores = DriveSyncRowCodec.buildScoresObject(
                c.isNull(8) ? null : c.getInt(8),
                c.isNull(9) ? null : c.getInt(9),
                c.isNull(10) ? null : c.getInt(10),
                c.isNull(11) ? null : c.getInt(11),
                c.isNull(12) ? null : c.getInt(12),
                c.isNull(13) ? null : c.getInt(13));
            obj.put("scores", scores != null ? scores : JSONObject.NULL);
            return obj;
        }
    }

    private JSONObject buildTollBooth(SQLiteDatabase db, String uuid) throws JSONException {
        try (Cursor c = db.rawQuery(
                "SELECT source, external_id, name, operator, kind, lat, lon, radius_m, "
                    + "bearing_deg, bearing_tol_deg, charge_raw, catalog_price, user_price, "
                    + "check_date, enabled, updated_ms FROM toll_booth WHERE uuid = ?",
                new String[]{uuid})) {
            if (!c.moveToFirst()) {
                return null;
            }
            JSONObject obj = new JSONObject();
            obj.put("source", c.getString(0));
            DriveSyncRowCodec.putNullableString(obj, "external_id", c.isNull(1) ? null : c.getString(1));
            obj.put("name", c.getString(2));
            DriveSyncRowCodec.putNullableString(obj, "operator", c.isNull(3) ? null : c.getString(3));
            obj.put("kind", c.getString(4));
            obj.put("lat", c.getDouble(5));
            obj.put("lon", c.getDouble(6));
            DriveSyncRowCodec.putNullableNumber(obj, "radius_m", c.isNull(7) ? null : c.getDouble(7));
            DriveSyncRowCodec.putNullableNumber(obj, "bearing_deg", c.isNull(8) ? null : c.getDouble(8));
            DriveSyncRowCodec.putNullableNumber(obj, "bearing_tol_deg", c.isNull(9) ? null : c.getDouble(9));
            DriveSyncRowCodec.putNullableString(obj, "charge_raw", c.isNull(10) ? null : c.getString(10));
            DriveSyncRowCodec.putNullableNumber(obj, "catalog_price", c.isNull(11) ? null : c.getDouble(11));
            DriveSyncRowCodec.putNullableNumber(obj, "user_price", c.isNull(12) ? null : c.getDouble(12));
            DriveSyncRowCodec.putNullableString(obj, "check_date", c.isNull(13) ? null : c.getString(13));
            obj.put("enabled", c.getInt(14) != 0);
            obj.put("updated_ms", c.getLong(15));
            return obj;
        }
    }

    private JSONObject buildTollPassage(SQLiteDatabase db, String uuid) throws JSONException {
        try (Cursor c = db.rawQuery(
                "SELECT t.uid, b.uuid, p.ts_ms, p.lat, p.lon, p.speed_kmh, p.booth_name, "
                    + "p.booth_kind, p.cost, p.dismissed, p.source "
                    + "FROM toll_passage p "
                    + "LEFT JOIN trip t ON t.id = p.trip_id "
                    + "LEFT JOIN toll_booth b ON b.id = p.booth_id "
                    + "WHERE p.uuid = ?",
                new String[]{uuid})) {
            if (!c.moveToFirst()) {
                return null;
            }
            JSONObject obj = new JSONObject();
            DriveSyncRowCodec.putNullableString(obj, "trip_uid", c.isNull(0) ? null : c.getString(0));
            DriveSyncRowCodec.putNullableString(obj, "booth_uid", c.isNull(1) ? null : c.getString(1));
            obj.put("ts_ms", c.getLong(2));
            obj.put("lat", c.getDouble(3));
            obj.put("lon", c.getDouble(4));
            DriveSyncRowCodec.putNullableNumber(obj, "speed_kmh", c.isNull(5) ? null : c.getDouble(5));
            obj.put("booth_name", c.getString(6));
            obj.put("booth_kind", c.getString(7));
            DriveSyncRowCodec.putNullableNumber(obj, "cost", c.isNull(8) ? null : c.getDouble(8));
            obj.put("dismissed", c.getInt(9) != 0);
            obj.put("source", c.getString(10));
            return obj;
        }
    }

    private JSONObject buildParkingCost(SQLiteDatabase db, String uuid) throws JSONException {
        try (Cursor c = db.rawQuery(
                "SELECT p.start_ms, p.end_ms, v.uid, p.cost, p.place_name, p.kind, p.note, "
                    + "p.lat, p.lon, p.updated_ms "
                    + "FROM parking_cost p LEFT JOIN valet_session v ON v.id = p.valet_id "
                    + "WHERE p.uuid = ?",
                new String[]{uuid})) {
            if (!c.moveToFirst()) {
                return null;
            }
            JSONObject obj = new JSONObject();
            obj.put("start_ms", c.getLong(0));
            DriveSyncRowCodec.putNullableLong(obj, "end_ms", c.isNull(1) ? null : c.getLong(1));
            DriveSyncRowCodec.putNullableString(obj, "valet_uid", c.isNull(2) ? null : c.getString(2));
            obj.put("cost", c.getDouble(3));
            DriveSyncRowCodec.putNullableString(obj, "place_name", c.isNull(4) ? null : c.getString(4));
            obj.put("kind", c.getString(5));
            DriveSyncRowCodec.putNullableString(obj, "note", c.isNull(6) ? null : c.getString(6));
            DriveSyncRowCodec.putNullableNumber(obj, "lat", c.isNull(7) ? null : c.getDouble(7));
            DriveSyncRowCodec.putNullableNumber(obj, "lon", c.isNull(8) ? null : c.getDouble(8));
            obj.put("updated_ms", c.getLong(9));
            return obj;
        }
    }

    private JSONObject buildDiaryEntry(
            SQLiteDatabase db,
            String uuid,
            Map<String, File> referencedBlobs,
            boolean includeBlobs) throws JSONException {
        try (Cursor c = db.rawQuery(
                "SELECT d.ts_ms, d.kind, d.category, d.status, d.odo_km, d.outside_temp_c, "
                    + "d.lat, d.lon, d.cost, d.title, d.note, d.tags, p.uuid, d.clip_name, d.meta_json "
                    + "FROM diary_event d LEFT JOIN diary_event p ON p.id = d.parent_id "
                    + "WHERE d.uuid = ?",
                new String[]{uuid})) {
            if (!c.moveToFirst()) {
                return null;
            }
            JSONObject obj = new JSONObject();
            obj.put("ts_ms", c.getLong(0));
            obj.put("kind", c.getString(1));
            obj.put("category", c.getString(2));
            obj.put("status", c.getString(3));
            DriveSyncRowCodec.putNullableNumber(obj, "odo_km", c.isNull(4) ? null : c.getDouble(4));
            DriveSyncRowCodec.putNullableNumber(obj, "outside_temp_c", c.isNull(5) ? null : c.getDouble(5));
            DriveSyncRowCodec.putNullableNumber(obj, "lat", c.isNull(6) ? null : c.getDouble(6));
            DriveSyncRowCodec.putNullableNumber(obj, "lon", c.isNull(7) ? null : c.getDouble(7));
            DriveSyncRowCodec.putNullableNumber(obj, "cost", c.isNull(8) ? null : c.getDouble(8));
            DriveSyncRowCodec.putNullableString(obj, "title", c.isNull(9) ? null : c.getString(9));
            DriveSyncRowCodec.putNullableString(obj, "note", c.isNull(10) ? null : c.getString(10));
            DriveSyncRowCodec.putNullableString(obj, "tags", c.isNull(11) ? null : c.getString(11));
            DriveSyncRowCodec.putNullableString(obj, "parent_uid", c.isNull(12) ? null : c.getString(12));

            String clipName = c.isNull(13) ? null : c.getString(13);
            DriveSyncRowCodec.putNullableString(obj, "clip_name", clipName);
            String sha = null;
            Long clipBytes = null;
            if (includeBlobs && clipName != null && !clipName.isEmpty()) {
                File f = DiaryClipTrimmer.resolveClip(app, clipName);
                if (f != null && f.isFile()) {
                    try {
                        sha = DriveSyncProtocol.sha256Hex(f);
                        clipBytes = Long.valueOf(f.length());
                        referencedBlobs.put(sha, f);
                    } catch (IOException e) {
                        Log.w(TAG, "clip hash failed for " + clipName + ": " + e);
                    }
                }
            }
            DriveSyncRowCodec.putNullableString(obj, "clip_blob_sha256", sha);
            DriveSyncRowCodec.putNullableLong(obj, "clip_bytes", clipBytes);

            String metaRaw = c.isNull(14) ? null : c.getString(14);
            if (metaRaw != null && !metaRaw.isEmpty()) {
                try {
                    obj.put("meta", new JSONObject(metaRaw));
                } catch (JSONException ignored) {
                    obj.put("meta", JSONObject.NULL);
                }
            } else {
                obj.put("meta", JSONObject.NULL);
            }
            return obj;
        }
    }

    private JSONObject buildHealthReading(SQLiteDatabase db, String uid) throws JSONException {
        try (Cursor c = db.rawQuery(
                "SELECT ts_ms, odo_km, voltage_v, phase, dcdc_active, dcdc_amps, "
                    + "outside_temp_c, parked_hours, source FROM aux_12v_reading WHERE uid = ?",
                new String[]{uid})) {
            if (c.moveToFirst()) {
                JSONObject obj = new JSONObject();
                obj.put("metric", "aux_12v");
                obj.put("ts_ms", c.getLong(0));
                DriveSyncRowCodec.putNullableNumber(obj, "odo_km", c.isNull(1) ? null : c.getDouble(1));
                DriveSyncRowCodec.putNullableNumber(obj, "voltage_v", c.isNull(2) ? null : c.getDouble(2));
                DriveSyncRowCodec.putNullableString(obj, "phase", c.isNull(3) ? null : c.getString(3));
                Boolean dcdc = c.isNull(4) ? null : Boolean.valueOf(c.getInt(4) != 0);
                DriveSyncRowCodec.putNullableBoolean(obj, "dcdc_active", dcdc);
                DriveSyncRowCodec.putNullableNumber(obj, "dcdc_amps", c.isNull(5) ? null : c.getDouble(5));
                DriveSyncRowCodec.putNullableNumber(obj, "outside_temp_c", c.isNull(6) ? null : c.getDouble(6));
                DriveSyncRowCodec.putNullableNumber(obj, "parked_hours", c.isNull(7) ? null : c.getDouble(7));
                obj.put("soh_pct", JSONObject.NULL);
                obj.put("source", c.getString(8));
                return obj;
            }
        }
        try (Cursor c = db.rawQuery(
                "SELECT ts_ms, odo_km, soh_pct, source FROM battery_health_reading WHERE uid = ?",
                new String[]{uid})) {
            if (c.moveToFirst()) {
                JSONObject obj = new JSONObject();
                obj.put("metric", "hv_soh");
                obj.put("ts_ms", c.getLong(0));
                DriveSyncRowCodec.putNullableNumber(obj, "odo_km", c.isNull(1) ? null : c.getDouble(1));
                obj.put("voltage_v", JSONObject.NULL);
                obj.put("phase", JSONObject.NULL);
                obj.put("dcdc_active", JSONObject.NULL);
                obj.put("dcdc_amps", JSONObject.NULL);
                obj.put("outside_temp_c", JSONObject.NULL);
                obj.put("parked_hours", JSONObject.NULL);
                obj.put("soh_pct", c.getDouble(2));
                obj.put("source", c.getString(3));
                return obj;
            }
        }
        return null;
    }

    @Override
    public JSONObject buildVehicleState(long nowMs) {
        try {
            SQLiteDatabase db = CarDb.get(app).db();
            JSONObject vs = new JSONObject();
            vs.put("vin_suffix", MqttReporter.getClientSuffix());
            vs.put("model", MqttReporter.getDeviceName() + " (IHU629G)");
            vs.put("app_version", BuildConfig.VERSION_NAME);
            vs.put("app_version_code", BuildConfig.VERSION_CODE);
            vs.put("db_version", CarDb.version());
            vs.put("timezone", TimeZone.getDefault().getID());
            vs.put("currency", Prefs.getCurrency(app));
            vs.put("captured_ms", nowMs);

            JSONObject live = new JSONObject();
            CarActor actor = CarActor.get(app);
            TelemetryTick tick = actor != null
                ? TelemetryTick.fromReading(actor.get("telemetry.tick")) : null;
            Integer socPct = tick != null ? tick.batteryPct : null;
            Double socRaw = tick != null ? tick.batteryRawPct : null;
            Double odoKm = tick != null ? tick.odometerKm : null;
            Double tempC = tick != null ? tick.outsideTempC : null;
            Double rangeKm = null;
            if (tick != null && tick.raw() != null) {
                Object rVal = tick.raw().get("range");
                if (rVal instanceof Number) {
                    double rv = ((Number) rVal).doubleValue();
                    if (Double.isFinite(rv)) {
                        rangeKm = Double.valueOf(rv);
                    }
                }
            }
            if (odoKm == null) {
                odoKm = CarDiary.latestOdometerKm(app);
            }
            if (tempC == null) {
                tempC = CarDiary.latestOutsideTempC();
            }

            live.put("parked", CarState.isParked());
            live.put("is_charging", ChargeSession.isCharging());
            DriveSyncRowCodec.putNullableInt(live, "soc_pct", socPct);
            DriveSyncRowCodec.putNullableNumber(live, "soc_raw_pct", socRaw);
            DriveSyncRowCodec.putNullableNumber(live, "odo_km", odoKm);
            DriveSyncRowCodec.putNullableNumber(live, "range_km", rangeKm);
            DriveSyncRowCodec.putNullableNumber(live, "outside_temp_c", tempC);
            live.put("lat", JSONObject.NULL);
            live.put("lon", JSONObject.NULL);

            Double latestSoh = null;
            try (Cursor sc = db.rawQuery(
                    "SELECT soh_pct FROM battery_health_reading ORDER BY ts_ms DESC LIMIT 1",
                    null)) {
                if (sc.moveToFirst()) {
                    latestSoh = sc.getDouble(0);
                }
            } catch (Throwable ignored) {
                // ignore
            }
            DriveSyncRowCodec.putNullableNumber(live, "hv_soh_pct", latestSoh);

            Double auxV = null;
            String auxPhase = null;
            try (Cursor ac = db.rawQuery(
                    "SELECT voltage_v, phase FROM aux_12v_reading ORDER BY ts_ms DESC LIMIT 1",
                    null)) {
                if (ac.moveToFirst()) {
                    auxV = ac.isNull(0) ? null : ac.getDouble(0);
                    auxPhase = ac.getString(1);
                }
            } catch (Throwable ignored) {
                // ignore
            }
            String auxHealth = null;
            try {
                Aux12vMonitor.Summary auxSummary = Aux12vMonitor.readSummary(app, nowMs);
                if (auxSummary != null && auxSummary.health != null) {
                    auxHealth = auxSummary.health.name();
                }
            } catch (Throwable ignored) {
                // ignore
            }
            DriveSyncRowCodec.putNullableNumber(live, "aux_12v_v", auxV);
            DriveSyncRowCodec.putNullableString(live, "aux_12v_phase", auxPhase);
            DriveSyncRowCodec.putNullableString(live, "aux_12v_health", auxHealth);

            if (TripSession.isTripActive()) {
                JSONObject at = new JSONObject();
                at.put("start_ms", TripSession.getActiveTripStartMs());
                live.put("active_trip", at);
            } else {
                live.put("active_trip", JSONObject.NULL);
            }
            if (ChargeSession.isSessionActive()) {
                JSONObject ac = new JSONObject();
                ac.put("start_ms", ChargeSession.currentStartWallMs());
                ac.put("kwh", ChargeSession.currentKwh());
                ac.put("soc_start", ChargeSession.currentSocStart());
                ac.put("soc_now", ChargeSession.currentSocEnd());
                live.put("active_charge", ac);
            } else {
                live.put("active_charge", JSONObject.NULL);
            }
            if (ValetSession.isActive(app)) {
                ValetSession.Snapshot snap = ValetSession.snapshot(app);
                JSONObject av = new JSONObject();
                av.put("start_ms", snap.startMs);
                live.put("active_valet", av);
            } else {
                live.put("active_valet", JSONObject.NULL);
            }
            vs.put("live", live);

            CarDiary.ScheduleConfig cfg = CarDiary.ScheduleConfig.fromPrefs(app);
            String cfgJson = DomainConfig.scheduleConfigToJson(cfg, nowMs);
            vs.put("schedule_config", new JSONObject(cfgJson));
            return vs;
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    @Override
    public boolean applyInboxMutation(DriveSyncProtocol.InboxMutation mutation, long nowMs) {
        if (mutation == null || mutation.type == null || mutation.payload == null) {
            return false;
        }
        final JSONObject p = mutation.payload;
        switch (mutation.type) {
            case "charge.set_cost":
                return applyChargeSetCost(p, nowMs);
            case "diary.upsert":
                return applyDiaryUpsert(p, nowMs);
            case "diary.delete":
                return applyDiaryDelete(p, nowMs);
            case "diary.add_occurrence":
                return applyDiaryAddOccurrence(p, nowMs);
            case "diary.resolve":
                return applyDiaryResolve(p, nowMs);
            case "parking_cost.upsert":
                return applyParkingCostUpsert(p, nowMs);
            case "parking_cost.delete":
                return applyParkingCostDelete(p, nowMs);
            case "toll_booth.update":
                return applyTollBoothUpdate(p, nowMs);
            case "toll_passage.set_cost":
                return applyTollPassageSetCost(p, nowMs);
            case "trip_edit.create":
                return applyTripEditCreate(p, nowMs);
            case "trip_edit.delete":
                return applyTripEditDelete(p, nowMs);
            case "schedule_config.update":
                return applyScheduleConfigUpdate(p, nowMs);
            default:
                Log.w(TAG, "Unknown inbox mutation type: " + mutation.type);
                return false;
        }
    }

    private boolean applyChargeSetCost(JSONObject p, long nowMs) {
        String uid = p.optString("charge_uid", "");
        if (uid.isEmpty()) {
            return false;
        }
        long upd = Math.max(nowMs, p.optLong("updated_ms", nowMs));
        Double cost = p.isNull("cost") ? null : Double.valueOf(p.optDouble("cost", 0.0));
        return Boolean.TRUE.equals(CarDb.get(app).writeTxSync(db -> {
            ContentValues v = new ContentValues();
            if (cost != null && Double.isFinite(cost) && cost > 0.0) {
                v.put("cost", cost);
            } else {
                v.putNull("cost");
            }
            v.put("updated_ms", upd);
            int rows = db.update("charge_session", v, "uid = ?", new String[]{uid});
            if (rows <= 0) {
                return Boolean.FALSE;
            }
            SyncJournal.recordUpsert(db, SyncJournal.COL_CHARGE_SESSION, uid, upd);

            String dayDate = null;
            try (Cursor c = db.rawQuery(
                    "SELECT start_ms FROM charge_session WHERE uid = ?", new String[]{uid})) {
                if (c.moveToFirst() && !c.isNull(0)) {
                    dayDate = SyncJournal.formatLocalDate(c.getLong(0), ZoneId.systemDefault());
                }
            }
            if (dayDate != null) {
                db.execSQL(
                    "UPDATE daily_stat SET charge_cost = ("
                        + "SELECT COALESCE(SUM(cost), 0) FROM charge_session "
                        + "WHERE date(charge_session.start_ms/1000,'unixepoch','localtime') = daily_stat.date"
                        + "), updated_ms = ? WHERE date = ?",
                    new Object[]{upd, dayDate});
                SyncJournal.markDateDirty(db, dayDate, upd);
                SyncJournal.recordUpsert(db, SyncJournal.COL_DAILY_STAT, dayDate, upd);
                DailyStatsProvider.forgetDay(dayDate);
            } else {
                DailyStatsProvider.forgetDays();
            }
            EntityBus.publish("charge.cost_updated", CarActor.Reading.ok(upd));
            return Boolean.TRUE;
        }));
    }

    private boolean applyDiaryUpsert(JSONObject p, long nowMs) {
        String uid = p.optString("uid", "");
        long tsMs = p.optLong("ts_ms", -1L);
        String kind = p.optString("kind", "");
        String cat = p.optString("category", "");
        String status = p.optString("status", "");
        if (uid.isEmpty() || tsMs < 0L || kind.isEmpty() || cat.isEmpty() || status.isEmpty()) {
            return false;
        }
        long upd = Math.max(nowMs, p.optLong("updated_ms", nowMs));
        return Boolean.TRUE.equals(CarDb.get(app).writeTxSync(db -> {
            ContentValues v = new ContentValues();
            v.put("ts_ms", tsMs);
            v.put("kind", kind);
            v.put("category", cat);
            v.put("status", status);
            putOptDouble(v, "odo_km", p, "odo_km");
            putOptDouble(v, "cost", p, "cost");
            putOptText(v, "title", p, "title");
            putOptText(v, "note", p, "note");
            putOptText(v, "tags", p, "tags");
            String parentUid = p.isNull("parent_uid") ? null : p.optString("parent_uid", null);
            if (parentUid != null && !parentUid.isEmpty()) {
                Long parentId = lookupIdByText(db, "SELECT id FROM diary_event WHERE uuid = ?", parentUid);
                if (parentId != null) {
                    v.put("parent_id", parentId);
                } else {
                    v.putNull("parent_id");
                }
            } else {
                v.putNull("parent_id");
            }
            JSONObject meta = p.optJSONObject("meta");
            if (meta != null) {
                v.put("meta_json", meta.toString());
            } else if (p.has("meta") && p.isNull("meta")) {
                v.putNull("meta_json");
            }
            v.put("updated_ms", upd);

            int updated = db.update("diary_event", v, "uuid = ?", new String[]{uid});
            if (updated == 0) {
                v.put("uuid", uid);
                db.insert("diary_event", null, v);
            }
            SyncJournal.recordUpsert(db, SyncJournal.COL_DIARY_ENTRY, uid, upd);
            CarDiary.notifyChanged();
            return Boolean.TRUE;
        }));
    }

    private boolean applyDiaryDelete(JSONObject p, long nowMs) {
        String uid = p.optString("uid", "");
        if (uid.isEmpty()) {
            return false;
        }
        long upd = Math.max(nowMs, p.optLong("deleted_ms", nowMs));
        return Boolean.TRUE.equals(CarDb.get(app).writeTxSync(db -> {
            Long id = lookupIdByText(db, "SELECT id FROM diary_event WHERE uuid = ?", uid);
            if (id != null) {
                try (Cursor cc = db.rawQuery(
                        "SELECT uuid FROM diary_event WHERE parent_id = ?",
                        new String[]{String.valueOf(id)})) {
                    while (cc.moveToNext()) {
                        String cu = cc.getString(0);
                        if (cu != null && !cu.isEmpty()) {
                            SyncJournal.recordDelete(db, SyncJournal.COL_DIARY_ENTRY, cu, upd);
                        }
                    }
                }
                db.delete("diary_event", "parent_id = ?", new String[]{String.valueOf(id)});
            }
            db.delete("diary_event", "uuid = ?", new String[]{uid});
            SyncJournal.recordDelete(db, SyncJournal.COL_DIARY_ENTRY, uid, upd);
            CarDiary.notifyChanged();
            return Boolean.TRUE;
        }));
    }

    private boolean applyDiaryAddOccurrence(JSONObject p, long nowMs) {
        String uid = p.optString("uid", "");
        String parentUid = p.optString("parent_uid", "");
        long tsMs = p.optLong("ts_ms", -1L);
        if (uid.isEmpty() || parentUid.isEmpty() || tsMs < 0L) {
            return false;
        }
        return Boolean.TRUE.equals(CarDb.get(app).writeTxSync(db -> {
            Long parentId = lookupIdByText(db, "SELECT id FROM diary_event WHERE uuid = ?", parentUid);
            if (parentId == null) {
                return Boolean.FALSE;
            }
            ContentValues v = new ContentValues();
            v.put("uuid", uid);
            v.put("ts_ms", tsMs);
            v.put("kind", CarDiary.KIND_NOISE);
            v.put("category", CarDiary.Category.NOISE.name());
            v.put("status", CarDiary.STATUS_DONE);
            putOptDouble(v, "odo_km", p, "odo_km");
            putOptDouble(v, "outside_temp_c", p, "outside_temp_c");
            putOptDouble(v, "lat", p, "lat");
            putOptDouble(v, "lon", p, "lon");
            putOptText(v, "note", p, "note");
            v.put("parent_id", parentId);
            v.put("updated_ms", nowMs);
            int updated = db.update("diary_event", v, "uuid = ?", new String[]{uid});
            if (updated == 0) {
                db.insert("diary_event", null, v);
            }
            SyncJournal.recordUpsert(db, SyncJournal.COL_DIARY_ENTRY, uid, nowMs);
            CarDiary.notifyChanged();
            return Boolean.TRUE;
        }));
    }

    private boolean applyDiaryResolve(JSONObject p, long nowMs) {
        String uid = p.optString("uid", "");
        String status = p.optString("status", "");
        if (uid.isEmpty() || status.isEmpty()) {
            return false;
        }
        long upd = Math.max(nowMs, p.optLong("updated_ms", nowMs));
        return Boolean.TRUE.equals(CarDb.get(app).writeTxSync(db -> {
            ContentValues v = new ContentValues();
            v.put("status", status);
            v.put("updated_ms", upd);
            int rows = db.update("diary_event", v, "uuid = ?", new String[]{uid});
            if (rows > 0) {
                SyncJournal.recordUpsert(db, SyncJournal.COL_DIARY_ENTRY, uid, upd);
                CarDiary.notifyChanged();
                return Boolean.TRUE;
            }
            return Boolean.FALSE;
        }));
    }

    private boolean applyParkingCostUpsert(JSONObject p, long nowMs) {
        String uid = p.optString("uid", "");
        long startMs = p.optLong("start_ms", -1L);
        String kind = p.optString("kind", "");
        if (uid.isEmpty() || startMs < 0L || kind.isEmpty() || !p.has("cost")) {
            return false;
        }
        double cost = p.optDouble("cost", 0.0);
        long upd = Math.max(nowMs, p.optLong("updated_ms", nowMs));
        return Boolean.TRUE.equals(CarDb.get(app).writeTxSync(db -> {
            ContentValues v = new ContentValues();
            v.put("start_ms", startMs);
            if (p.isNull("end_ms")) {
                v.putNull("end_ms");
            } else {
                v.put("end_ms", p.optLong("end_ms"));
            }
            String valetUid = p.isNull("valet_uid") ? null : p.optString("valet_uid", null);
            if (valetUid != null && !valetUid.isEmpty()) {
                Long vid = lookupIdByText(db, "SELECT id FROM valet_session WHERE uid = ?", valetUid);
                if (vid != null) {
                    v.put("valet_id", vid);
                } else {
                    v.putNull("valet_id");
                }
            } else {
                v.putNull("valet_id");
            }
            v.put("cost", cost);
            putOptText(v, "place_name", p, "place_name");
            v.put("kind", kind);
            putOptText(v, "note", p, "note");
            putOptDouble(v, "lat", p, "lat");
            putOptDouble(v, "lon", p, "lon");
            v.put("updated_ms", upd);

            int updated = db.update("parking_cost", v, "uuid = ?", new String[]{uid});
            if (updated == 0) {
                v.put("uuid", uid);
                db.insert("parking_cost", null, v);
            }
            SyncJournal.recordUpsert(db, SyncJournal.COL_PARKING_COST, uid, upd);
            EntityBus.publish(ParkingCost.CHANGED, CarActor.Reading.ok(upd));
            return Boolean.TRUE;
        }));
    }

    private boolean applyParkingCostDelete(JSONObject p, long nowMs) {
        String uid = p.optString("uid", "");
        if (uid.isEmpty()) {
            return false;
        }
        long upd = Math.max(nowMs, p.optLong("deleted_ms", nowMs));
        return Boolean.TRUE.equals(CarDb.get(app).writeTxSync(db -> {
            db.delete("parking_cost", "uuid = ?", new String[]{uid});
            SyncJournal.recordDelete(db, SyncJournal.COL_PARKING_COST, uid, upd);
            EntityBus.publish(ParkingCost.CHANGED, CarActor.Reading.ok(upd));
            return Boolean.TRUE;
        }));
    }

    private boolean applyTollBoothUpdate(JSONObject p, long nowMs) {
        String uid = p.optString("uid", "");
        if (uid.isEmpty()) {
            return false;
        }
        long upd = Math.max(nowMs, p.optLong("updated_ms", nowMs));
        boolean ok = Boolean.TRUE.equals(CarDb.get(app).writeTxSync(db -> {
            ContentValues v = new ContentValues();
            if (p.has("user_price")) {
                putOptDouble(v, "user_price", p, "user_price");
            }
            if (p.optBoolean("both_ways", false)) {
                v.putNull("bearing_deg");
            }
            if (p.has("enabled") && !p.isNull("enabled")) {
                v.put("enabled", p.optBoolean("enabled", true) ? 1 : 0);
            }
            v.put("updated_ms", upd);
            int rows = db.update("toll_booth", v, "uuid = ?", new String[]{uid});
            if (rows > 0) {
                SyncJournal.recordUpsert(db, SyncJournal.COL_TOLL_BOOTH, uid, upd);
                return Boolean.TRUE;
            }
            return Boolean.FALSE;
        }));
        if (ok) {
            TollTracker.reloadIndex(app);
            EntityBus.publish("toll.changed", CarActor.Reading.ok(upd));
        }
        return ok;
    }

    private boolean applyTollPassageSetCost(JSONObject p, long nowMs) {
        String uid = p.optString("uid", "");
        if (uid.isEmpty()) {
            return false;
        }
        long upd = Math.max(nowMs, p.optLong("updated_ms", nowMs));
        return Boolean.TRUE.equals(CarDb.get(app).writeTxSync(db -> {
            ContentValues v = new ContentValues();
            if (p.has("cost")) {
                putOptDouble(v, "cost", p, "cost");
            }
            if (p.has("dismissed") && !p.isNull("dismissed")) {
                v.put("dismissed", p.optBoolean("dismissed", false) ? 1 : 0);
            }
            if (v.size() == 0) {
                return Boolean.FALSE;
            }
            int rows = db.update("toll_passage", v, "uuid = ?", new String[]{uid});
            if (rows > 0) {
                SyncJournal.recordUpsert(db, SyncJournal.COL_TOLL_PASSAGE, uid, upd);
                EntityBus.publish("toll.changed", CarActor.Reading.ok(upd));
                return Boolean.TRUE;
            }
            return Boolean.FALSE;
        }));
    }

    private boolean applyTripEditCreate(JSONObject p, long nowMs) {
        String uid = p.optString("uid", "");
        String kind = p.optString("kind", "");
        long startMs = p.optLong("start_ms", -1L);
        long endMs = p.optLong("end_ms", -1L);
        long createdMs = p.optLong("created_ms", nowMs);
        if (uid.isEmpty() || kind.isEmpty() || startMs < 0L || endMs < startMs) {
            return false;
        }
        return Boolean.TRUE.equals(CarDb.get(app).writeTxSync(db -> {
            ContentValues v = new ContentValues();
            v.put("kind", kind);
            String tripUid = p.isNull("trip_uid") ? null : p.optString("trip_uid", null);
            if (tripUid != null && !tripUid.isEmpty()) {
                Long tripId = lookupIdByText(db, "SELECT id FROM trip WHERE uid = ?", tripUid);
                if (tripId != null) {
                    v.put("trip_id", tripId);
                } else {
                    v.putNull("trip_id");
                }
            } else {
                v.putNull("trip_id");
            }
            v.put("start_ms", startMs);
            v.put("end_ms", endMs);
            v.put("created_ms", createdMs);
            v.put("updated_ms", nowMs);

            int updated = db.update("trip_edit", v, "uid = ?", new String[]{uid});
            if (updated == 0) {
                v.put("uid", uid);
                db.insert("trip_edit", null, v);
            }
            SyncJournal.recordUpsert(db, SyncJournal.COL_TRIP_EDIT, uid, nowMs);
            SyncJournal.markTimestampDirty(db, startMs, nowMs);
            DailyStatsProvider.forgetDays();
            EntityBus.publish(TripEditStore.CHANGED, CarActor.Reading.ok(nowMs));
            return Boolean.TRUE;
        }));
    }

    private boolean applyTripEditDelete(JSONObject p, long nowMs) {
        String uid = p.optString("uid", "");
        if (uid.isEmpty()) {
            return false;
        }
        long upd = Math.max(nowMs, p.optLong("deleted_ms", nowMs));
        return Boolean.TRUE.equals(CarDb.get(app).writeTxSync(db -> {
            Long startMs = lookupIdByText(db, "SELECT start_ms FROM trip_edit WHERE uid = ?", uid);
            db.delete("trip_edit", "uid = ?", new String[]{uid});
            SyncJournal.recordDelete(db, SyncJournal.COL_TRIP_EDIT, uid, upd);
            if (startMs != null) {
                SyncJournal.markTimestampDirty(db, startMs, upd);
            }
            DailyStatsProvider.forgetDays();
            EntityBus.publish(TripEditStore.CHANGED, CarActor.Reading.ok(upd));
            return Boolean.TRUE;
        }));
    }

    private boolean applyScheduleConfigUpdate(JSONObject p, long nowMs) {
        long upd = Math.max(nowMs, p.optLong("updated_ms", nowMs));
        CarDiary.ScheduleConfig base = DomainConfig.readScheduleConfig(app);
        CarDiary.ScheduleConfig merged = DomainConfig.mergeScheduleConfigFromJson(base, p);
        String json = DomainConfig.scheduleConfigToJson(merged, upd);
        boolean ok = Boolean.TRUE.equals(CarDb.get(app).writeTxSync(db -> {
            DomainConfig.putJson(db, DomainConfig.KEY_SCHEDULE_CONFIG, json, upd);
            SyncJournal.recordUpsert(
                db, SyncJournal.COL_DOMAIN_CONFIG, DomainConfig.KEY_SCHEDULE_CONFIG, upd);
            return Boolean.TRUE;
        }));
        if (ok) {
            DomainConfig.applyScheduleConfigToPrefs(app, merged);
            CarDiary.notifyChanged();
        }
        return ok;
    }

    private static Long lookupIdByText(SQLiteDatabase db, String query, String arg) {
        try (Cursor c = db.rawQuery(query, new String[]{arg})) {
            return (c.moveToFirst() && !c.isNull(0)) ? Long.valueOf(c.getLong(0)) : null;
        }
    }

    private static void putOptDouble(ContentValues v, String col, JSONObject p, String key) {
        if (!p.has(key) || p.isNull(key)) {
            v.putNull(col);
            return;
        }
        double d = p.optDouble(key, Double.NaN);
        if (Double.isFinite(d)) {
            v.put(col, d);
        } else {
            v.putNull(col);
        }
    }

    private static void putOptText(ContentValues v, String col, JSONObject p, String key) {
        if (!p.has(key) || p.isNull(key)) {
            v.putNull(col);
            return;
        }
        String s = p.optString(key, null);
        if (s != null && !s.trim().isEmpty()) {
            v.put(col, s.trim());
        } else {
            v.putNull(col);
        }
    }
}
