package com.geely.drivemem.car;

import com.geely.drivemem.hvac.ComfortEvents;
import com.geely.drivemem.sensors.DrivingConsumption;
import com.geely.drivemem.sensors.EnergySource;
import com.geely.drivemem.sensors.OdoStats;
import com.geely.drivemem.sensors.TelemetryRollup;
import com.geely.drivemem.sensors.TelemetrySampler;
import com.geely.drivemem.state.ChargeCurveCodec;
import com.geely.drivemem.state.ChargeSession;
import com.geely.drivemem.state.ParkSession;
import com.geely.drivemem.state.TripSession;
import com.geely.drivemem.util.DbMigration;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Log;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

/** Unified database for all car telemetry, charging sessions, parking events,
 * and comfort events. Uses a single writer thread to serialize all writes
 * (SQLite constraint), while reads are synchronous and thread-safe. */
// One writer thread for the whole app — SQLite tolerates only one writer
// at a time. Reads are synchronous and callable from any thread.
public final class CarDb extends SQLiteOpenHelper {
    private static final String NAME = "car.db";
    // A branch that requested VERSION 10 got deployed once, on 2026-09-12,
    // against a car.db that in-progress adb-installed testing had already
    // pushed to user_version 14 outside build.sh (so no commit recorded that
    // as "deployed" for the publish guard to catch). SQLiteOpenHelper refuses
    // to OPEN a db newer than requested (onDowngrade, not onUpgrade), and
    // every write failed until this was bumped past 14. See the v15 entry in
    // onUpgrade below for what v15 itself actually does.
    private static final int VERSION = 43;

    public static final String SYNC_META_COLUMNS_V41 = "uid TEXT, updated_ms INTEGER";
    public static final String UPDATED_MS_COLUMN_V41 = "updated_ms INTEGER";
    public static final String TRIP_SUMMARY_COLUMNS_V41 =
        "distance_km REAL, duration_s INTEGER, moving_s INTEGER, "
      + "odo_start_km REAL, odo_end_km REAL, "
      + "soc_start_pct INTEGER, soc_end_pct INTEGER, "
      + "soc_raw_start_pct REAL, soc_raw_end_pct REAL, "
      + "max_speed_kmh REAL, avg_temp_c REAL";
    public static final String CHARGE_CURVE_COLUMN_V41 = "curve_json TEXT";

    /** Transactional write callback executed on CarDb's single writer thread. */
    public interface TxWork {
        void run(SQLiteDatabase db);
    }

    /** Synchronous transactional callback returning a value from CarDb's writer thread. */
    public interface TxCall<T> {
        T call(SQLiteDatabase db);
    }

    /** SQL predicate for telemetry rows representing driving: gear is not Park (4),
     * or if gear is missing, car is not charging. */
    public static final String DRIVING_ROW_SQL =
        "(CASE WHEN gear IS NOT NULL THEN gear <> 4 "
      + "     ELSE (is_charging IS NULL OR is_charging = 0) END)";

    /** SQL predicate for telemetry rows with measured (OBD2) energy data:
     * energy_measured flag is set, or battery_temp_c is present (OBD2-exclusive). */
    public static final String MEASURED_ROW_SQL =
        "(energy_measured = 1 OR battery_temp_c IS NOT NULL)";

    /** SQL predicate for telemetry rows with estimated energy data:
     * energy_measured flag is 0 and battery_temp_c is absent. */
    public static final String ESTIMATED_ROW_SQL =
        "(energy_measured = 0 AND battery_temp_c IS NULL)";

    /** An estimated row that actually moved energy: what the day and trip
     * "estimated" counts use. A row with no OBD2 AND no energy delta
     * (parked, idle, nothing to measure) is not an estimate of anything;
     * counting it made a mostly idle but fully measured day read as MIXED
     * (caught 2026-09-24: 619 measured / 0 real-estimated / 218 idle-zero).
     * Same gate DrivingConsumption.add() applies. */
    public static final String ESTIMATED_ENERGY_ROW_SQL =
        "(" + ESTIMATED_ROW_SQL
      + " AND (IFNULL(energy_spent_kwh,0) != 0 OR IFNULL(energy_regen_kwh,0) != 0))";

    public static boolean isRowMeasured(Integer energyMeasured, Double batteryTempC) {
        return (energyMeasured != null && energyMeasured == 1) || batteryTempC != null;
    }

    public static boolean isRowEstimated(Integer energyMeasured, Double batteryTempC) {
        return (energyMeasured != null && energyMeasured == 0) && batteryTempC == null;
    }

    private static volatile CarDb instance;

    /** Returns the singleton CarDb instance, creating it if necessary. */
    public static CarDb get(Context ctx) {
        CarDb i = instance;
        if (i == null) {
            synchronized (CarDb.class) {
                if (instance == null) instance = new CarDb(ctx.getApplicationContext());
                i = instance;
            }
        }
        return i;
    }

    private CarDb(Context ctx) { this(ctx, NAME); }
    private CarDb(Context ctx, String name) {
        super(ctx, name, null, VERSION);
        this.app = ctx.getApplicationContext();
        this.live = NAME.equals(name);
    }

    private final Context app;
    /** The app's own car.db, not a copy opened by migrateCopy. */
    private final boolean live;
    private volatile boolean upgradeCopyChecked;

    /** The schema version this build reads and writes. */
    public static int version() { return VERSION; }

    /** Runs this build's own migrations (onUpgrade) on a copy of an older
     * car.db, such as a backup being restored, so it has the live schema
     * before a merge. The caller refuses a copy NEWER than version(). */
    public static void migrateCopy(Context ctx, java.io.File f) {
        CarDb h = new CarDb(ctx.getApplicationContext(), f.getAbsolutePath());
        try { h.getWritableDatabase(); } finally { h.close(); }
    }

    /** Returns the database file path for external access (e.g., USB export). */
    public static java.io.File file(Context ctx) { return ctx.getDatabasePath(NAME); }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE telemetry_sample ("
            + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
            + "ts_ms INTEGER NOT NULL,"
            + "odo_km REAL,"
            + "battery_pct INTEGER, battery_raw_pct REAL,"
            + "speed_kmh REAL,"
            + "gear INTEGER,"
            + "is_charging INTEGER,"
            + "charge_a REAL, charge_v REAL,"
            + "park_mode INTEGER,"
            + "outside_temp_c REAL,"
            + "altitude_m REAL,"
            + "instant_power_kw_est REAL,"
            + "drive_energy_pct REAL,"
            + "battery_energy_pct REAL,"
            + "other_energy_pct REAL,"
            + "power_spent_kw REAL,"
            + "power_regen_kw REAL,"
            + "energy_spent_kwh REAL,"
            + "energy_regen_kwh REAL,"
            + "energy_net_kwh REAL,"
            + "battery_temp_c REAL,"
            + "energy_measured INTEGER,"
            + "energy_spent_est_kwh REAL, energy_regen_est_kwh REAL,"
            + "climate_kw REAL,"
            + "drive_mode INTEGER, regen_mode INTEGER)");
        db.execSQL("CREATE INDEX idx_sample_ts ON telemetry_sample(ts_ms)");
        db.execSQL("CREATE INDEX idx_sample_odo ON telemetry_sample(odo_km)");

        db.execSQL("CREATE TABLE charge_session ("
            + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
            + "start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL,"
            + "start_sample_id INTEGER, end_sample_id INTEGER,"
            + "soc_start INTEGER, soc_end INTEGER,"
            + "kwh REAL, avg_power_w REAL,"
            + "max_charge_v REAL,"
            + "samples INTEGER,"
            + "odo_start_km REAL,"
            + "cost REAL,"
            + "dismissed INTEGER NOT NULL DEFAULT 0,"
            + "kwh_battery REAL,"
            + "lat REAL, lon REAL, "
            + SYNC_META_COLUMNS_V41 + ", "
            + CHARGE_CURVE_COLUMN_V41 + ")");

        // No daily_odometer table: "odometer for day X" is just the earliest
        // telemetry_sample row that day (see OdoStats.kmSince()/readLog()),
        // so it's a query, not a table. Legacy odo.log readings are folded
        // into telemetry_sample as sparse rows (ts_ms + odo_km only) instead
        // — see DbMigration.

        // No start/end battery_pct or odo_km columns: unlike charge_session
        // (which migrated from legacy flat files), park_session and trip are
        // newly added; every row has valid start/end_sample_id pointers, so
        // snapshot columns would duplicate telemetry_sample. Values are queried
        // at read time via joins against the sample pointers.
        db.execSQL("CREATE TABLE park_session ("
            + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
            + "start_ms INTEGER NOT NULL, end_ms INTEGER,"
            + "start_sample_id INTEGER, end_sample_id INTEGER)");

        // max_speed_kmh also dropped, for the same reason — MAX(speed_kmh)
        // over [start_sample_id, end_sample_id] is a trivial query, not
        // worth precomputing. ascent_m/descent_m stay as real columns
        // though: unlike a MAX(), they need a noise-filtered running sum
        // of consecutive altitude deltas (GPS altitude jitters), which is
        // simplest done incrementally as ticks arrive (TripSession), the same
        // "needs real computation, not a point lookup" argument kwh
        // already earns on charge_session. regen_kwh is the same case,
        // once a property for it is found.
        db.execSQL("CREATE TABLE trip ("
            + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
            + "start_ms INTEGER NOT NULL, end_ms INTEGER,"
            + "start_sample_id INTEGER, end_sample_id INTEGER,"
            + "ascent_m REAL, descent_m REAL,"
            + "regen_kwh REAL,"
            + "spent_kwh REAL,"
            + "net_kwh REAL,"
            + "energy_source TEXT, estimated_net_kwh REAL,"
            + TRIP_SPLIT_COLUMNS + ", " + TRIP_SCORE_COLUMNS_V37 + ", "
            + TRIP_SUMMARY_COLUMNS_V41 + ", " + SYNC_META_COLUMNS_V41 + ")");
        createTripEnergySegment(db);
        createTripPoint(db);

        db.execSQL("CREATE TABLE comfort_event ("
            + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
            + "ts_ms INTEGER NOT NULL,"
            + "event TEXT NOT NULL,"
            + "pointer INTEGER, out_c REAL, setpoint REAL, fan INTEGER,"
            + "ac INTEGER, recirc INTEGER, power INTEGER,"
            + "detail TEXT, " + COMFORT_COLUMNS_V40 + ")");

        db.execSQL("CREATE TABLE battery_health_reading ("
            + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
            + "ts_ms INTEGER NOT NULL,"
            + "odo_km REAL,"
            + "soh_pct REAL NOT NULL,"
            + "source TEXT NOT NULL, "
            + SYNC_META_COLUMNS_V41 + ")");

        createValetSession(db);
        createChargeStopEvent(db);
        createDiaryEvent(db);
        createAux12vReading(db);
        createTollTables(db);
        createParkingCost(db);
        createTripEdit(db);
        createSensorEvent(db);

        createDailyStat(db);
        createSyncTablesAndIndexes(db);
    }

    // The permanent half of the 90-day-raw/infinite-daily split: one row per
    // calendar day, computed once after that day closes and never modified
    // (see TelemetryRollup). Designed to preserve permanent facts after
    // telemetry_sample is pruned past 90 days. Columns are either aggregates
    // over that day's telemetry_sample rows (speed/temp/battery) or frozen
    // copies of already-permanent facts from trip/charge_session tables
    // (ascent/descent, trip/charge counts), never recomputed. Ascent/descent
    // in particular use TripSession's already-filtered values to avoid
    // reprocessing raw GPS altitude, which contains noise (see TripSession
    // ALTITUDE_NOISE_M).
    private static void createDailyStat(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS daily_stat ("
            + "date TEXT PRIMARY KEY,"
            + "first_odo_km REAL NOT NULL, last_odo_km REAL NOT NULL,"
            + "first_battery_pct INTEGER, last_battery_pct INTEGER,"
            + "min_battery_pct INTEGER, max_battery_pct INTEGER,"
            + "avg_speed_kmh REAL, max_speed_kmh REAL,"
            + "min_temp_c REAL, avg_temp_c REAL, max_temp_c REAL,"
            + "ascent_m REAL NOT NULL DEFAULT 0, descent_m REAL NOT NULL DEFAULT 0,"
            + "trip_count INTEGER NOT NULL DEFAULT 0, driving_minutes REAL NOT NULL DEFAULT 0,"
            + "charge_count INTEGER NOT NULL DEFAULT 0, charge_kwh REAL NOT NULL DEFAULT 0,"
            + "charge_cost REAL NOT NULL DEFAULT 0,"
            + "discharge_kwh REAL NOT NULL DEFAULT 0,"
            + "regen_kwh REAL NOT NULL DEFAULT 0,"
            + "net_kwh REAL NOT NULL DEFAULT 0,"
            + "energy_source TEXT, "
            + HEAT_COLUMNS_V32 + ", " + LOW_COLUMNS_V33 + ", " + OUT_COLUMNS_V34 + ", "
            + MOVING_COLUMN_V35 + ", " + UPDATED_MS_COLUMN_V41 + ")");
    }

    /** Immutable source-specific portions of a trip; never merge estimated and measured energy. */
    // The route of each trip (state.RoutePoints, issue #19): one row every
    // 5 s while driving, only after 25 m of movement. Raw data, kept for
    // good: the drive mode, regen level, battery power and the trip's energy
    // so far ride on each point, to be analysed later. trip_id is NULL while
    // the trip is open, then set by CLAIM_TRIP_POINTS_SQL.
    /** A charge's place: the last route point in the day before it started.
     * The car does not move while it charges, and the GPS fix at the END of
     * a long charge is often gone (GPS off after 2 min parked, or the app
     * restarted), so this is the reliable source. Args: start_ms, start_ms. */
    public static final String CHARGE_PLACE_SQL =
        "SELECT lat, lon FROM trip_point WHERE ts_ms <= ? AND ts_ms >= ? - 86400000 "
      + "ORDER BY ts_ms DESC LIMIT 1";

    /** The same, for every charge that has no place yet. */
    public static final String CHARGE_PLACE_BACKFILL_SQL =
        "UPDATE charge_session SET "
      + " lat = (SELECT p.lat FROM trip_point p WHERE p.ts_ms <= charge_session.start_ms"
      + "   AND p.ts_ms >= charge_session.start_ms - 86400000 ORDER BY p.ts_ms DESC LIMIT 1),"
      + " lon = (SELECT p.lon FROM trip_point p WHERE p.ts_ms <= charge_session.start_ms"
      + "   AND p.ts_ms >= charge_session.start_ms - 86400000 ORDER BY p.ts_ms DESC LIMIT 1)"
      + " WHERE lat IS NULL";

    /** Per-route-point vertical roughness and peak bump from sensors.ImuHub (m/s^2). */
    public static final String TRIP_POINT_ROAD_COLUMNS_V37 = "road_rms_z REAL, road_peak_z REAL";

    /** Per-trip Road & Driver scores (0-100) and debounced event counts (sensors.DriveScorer). */
    public static final String TRIP_SCORE_COLUMNS_V37 =
        "road_score INTEGER, driver_score INTEGER, "
      + "road_bumps INTEGER, hard_brakes INTEGER, hard_accels INTEGER, hard_corners INTEGER";

    /** Per-valet Road & Driver scores (0-100) and debounced event counts (sensors.DriveScorer). */
    public static final String VALET_SCORE_COLUMNS_V37 =
        "road_score INTEGER, driver_score INTEGER, road_bumps INTEGER, hard_brakes INTEGER, hard_accels INTEGER, hard_corners INTEGER";

    public static final String TRIP_POINT_DDL = "CREATE TABLE IF NOT EXISTS trip_point ("
        + "id INTEGER PRIMARY KEY AUTOINCREMENT, trip_id INTEGER,"
        + "ts_ms INTEGER NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL,"
        + "alt_m REAL, speed_kmh REAL, bearing REAL, accuracy_m REAL,"
        + "drive_mode INTEGER, regen_mode INTEGER,"
        + "power_kw REAL, spent_kwh REAL, regen_kwh REAL, "
        + TRIP_POINT_ROAD_COLUMNS_V37 + ")";

    /** Gives the open trip's points to the trip row just saved. Args: trip id, start ms, end ms. */
    public static final String CLAIM_TRIP_POINTS_SQL =
        "UPDATE trip_point SET trip_id = ? WHERE trip_id IS NULL AND ts_ms BETWEEN ? AND ?";

    /** Gives the open trip's live toll passages to the trip row just saved. Args: trip id, start ms, end ms. */
    public static final String CLAIM_TOLL_PASSAGES_SQL =
        "UPDATE toll_passage SET trip_id = ? WHERE trip_id IS NULL AND ts_ms BETWEEN ? AND ?";

    public static final String TOLL_BOOTH_DDL = "CREATE TABLE IF NOT EXISTS toll_booth ("
        + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
        + "uuid TEXT NOT NULL UNIQUE,"
        + "source TEXT NOT NULL,"
        + "external_id TEXT,"
        + "name TEXT NOT NULL,"
        + "operator TEXT,"
        + "kind TEXT NOT NULL DEFAULT 'PLAZA',"
        + "lat REAL NOT NULL,"
        + "lon REAL NOT NULL,"
        + "radius_m REAL NOT NULL DEFAULT 80.0,"
        + "bearing_deg REAL,"
        + "bearing_tol_deg REAL NOT NULL DEFAULT 45.0,"
        + "charge_raw TEXT,"
        + "catalog_price REAL,"
        + "user_price REAL,"
        + "check_date TEXT,"
        + "enabled INTEGER NOT NULL DEFAULT 1,"
        + "updated_ms INTEGER NOT NULL)";

    public static final String TOLL_PASSAGE_DDL = "CREATE TABLE IF NOT EXISTS toll_passage ("
        + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
        + "uuid TEXT NOT NULL UNIQUE,"
        + "trip_id INTEGER,"
        + "booth_id INTEGER,"
        + "ts_ms INTEGER NOT NULL,"
        + "lat REAL NOT NULL,"
        + "lon REAL NOT NULL,"
        + "speed_kmh REAL,"
        + "booth_name TEXT NOT NULL,"
        + "booth_kind TEXT NOT NULL DEFAULT 'PLAZA',"
        + "cost REAL,"
        + "dismissed INTEGER NOT NULL DEFAULT 0,"
        + "source TEXT NOT NULL)";

    public static final String TOLL_REGION_DDL = "CREATE TABLE IF NOT EXISTS toll_region ("
        + "tile_key TEXT PRIMARY KEY,"
        + "fetched_ms INTEGER NOT NULL,"
        + "booth_count INTEGER NOT NULL DEFAULT 0)";

    private static void createTollTables(SQLiteDatabase db) {
        db.execSQL(TOLL_BOOTH_DDL);
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_toll_booth_ext "
            + "ON toll_booth(source, external_id) WHERE external_id IS NOT NULL");
        db.execSQL(TOLL_PASSAGE_DDL);
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_toll_passage_trip ON toll_passage(trip_id, ts_ms)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_toll_passage_ts ON toll_passage(ts_ms)");
        db.execSQL(TOLL_REGION_DDL);
    }

    /** What one stop cost: a parked gap between two sessions, or one Valet
     * stay (valet_id). Kept apart from park_session, which splits on every
     * short shift to P. Never frozen into daily_stat, so a late edit shows on
     * every period at once. kind: 'lot' (a car park) or 'street' (paid
     * street parking). lat/lon: where the car was, for the place memory in
     * state.ParkingCost. */
    public static final String PARKING_COST_DDL = "CREATE TABLE IF NOT EXISTS parking_cost ("
        + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
        + "uuid TEXT NOT NULL UNIQUE,"
        + "start_ms INTEGER NOT NULL,"
        + "end_ms INTEGER,"
        + "valet_id INTEGER,"
        + "cost REAL NOT NULL,"
        + "place_name TEXT,"
        + "kind TEXT NOT NULL DEFAULT 'lot',"
        + "note TEXT,"
        + "lat REAL, lon REAL,"
        + "updated_ms INTEGER NOT NULL)";

    private static void createParkingCost(SQLiteDatabase db) {
        db.execSQL(PARKING_COST_DDL);
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_parking_cost_time ON parking_cost(start_ms, end_ms)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_parking_cost_valet ON parking_cost(valet_id)");
    }

    /** Trips joined or split by hand (issue #210). The trip rows never
     * change: a row here only says how to SHOW them, and deleting it undoes
     * it. kind 'join': every trip that starts in [start_ms, end_ms] shows as
     * one trip (the first trip's start to the last trip's end). kind 'cut':
     * trip_id shows as two parts, the first ending at start_ms and the second
     * starting at end_ms (the same moment, or the two ends of a stop). */
    public static final String TRIP_EDIT_DDL = "CREATE TABLE IF NOT EXISTS trip_edit ("
        + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
        + "kind TEXT NOT NULL,"
        + "trip_id INTEGER,"
        + "start_ms INTEGER NOT NULL,"
        + "end_ms INTEGER NOT NULL,"
        + "created_ms INTEGER NOT NULL, "
        + SYNC_META_COLUMNS_V41 + ")";

    private static void createTripEdit(SQLiteDatabase db) {
        db.execSQL(TRIP_EDIT_DDL);
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_trip_edit_time ON trip_edit(kind, start_ms)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_trip_edit_trip ON trip_edit(trip_id)");
    }

    /** Drops unclaimed points before a time: a trip too short to keep, or
     * one a crash never closed. Arg: ms. */
    public static final String DROP_LOOSE_TRIP_POINTS_SQL =
        "DELETE FROM trip_point WHERE trip_id IS NULL AND ts_ms <= ?";

    private static void createTripPoint(SQLiteDatabase db) {
        db.execSQL(TRIP_POINT_DDL);
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_trip_point_trip ON trip_point(trip_id, ts_ms)");
    }

    private static void createTripEnergySegment(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS trip_energy_segment ("
            + "id INTEGER PRIMARY KEY AUTOINCREMENT, trip_id INTEGER,"
            + "start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL,"
            + "source TEXT NOT NULL, net_kwh REAL NOT NULL)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_trip_energy_segment_trip ON trip_energy_segment(trip_id)");
    }

    private static void createValetSession(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS valet_session ("
            + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
            + "start_ms INTEGER NOT NULL, end_ms INTEGER,"
            + "start_odo_km REAL, end_odo_km REAL,"
            + "start_soc INTEGER, end_soc INTEGER,"
            + "max_speed_kmh REAL, max_power_kw REAL, "
            + VALET_SCORE_COLUMNS_V37 + ", "
            + SYNC_META_COLUMNS_V41 + ")");
    }

    private static void createChargeStopEvent(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS charge_stop_event ("
            + "id INTEGER PRIMARY KEY AUTOINCREMENT, session_id INTEGER NOT NULL,"
            + "occurred_ms INTEGER NOT NULL, soc INTEGER, kwh REAL, published INTEGER NOT NULL DEFAULT 0,"
            + "UNIQUE(session_id, occurred_ms))");
    }

    /** Permanent owner diary events: routine care, cosmetic work, noises,
     * incidents, and auto-logged car warnings. Kept forever and merged across
     * backup restores via DbMerge. */
    public static final String DIARY_EVENT_DDL =
        "CREATE TABLE IF NOT EXISTS diary_event ("
        + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
        + "uuid TEXT NOT NULL UNIQUE,"
        + "ts_ms INTEGER NOT NULL,"
        + "kind TEXT NOT NULL,"
        + "category TEXT NOT NULL,"
        + "status TEXT NOT NULL DEFAULT 'DONE',"
        + "odo_km REAL,"
        + "outside_temp_c REAL,"
        + "lat REAL, lon REAL,"
        + "cost REAL,"
        + "title TEXT,"
        + "note TEXT,"
        + "tags TEXT,"
        + "clip_name TEXT,"
        + "parent_id INTEGER,"
        + "meta_json TEXT, "
        + UPDATED_MS_COLUMN_V41 + ")";

    /** Compact 12V auxiliary battery readings (wake, resting, DC-DC active,
     * warning) for multi-month health trend tracking. */
    public static final String AUX_12V_READING_DDL =
        "CREATE TABLE IF NOT EXISTS aux_12v_reading ("
        + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
        + "ts_ms INTEGER NOT NULL,"
        + "odo_km REAL,"
        + "voltage_v REAL,"
        + "phase TEXT NOT NULL,"
        + "dcdc_active INTEGER,"
        + "dcdc_amps REAL,"
        + "outside_temp_c REAL,"
        + "parked_hours REAL,"
        + "source TEXT NOT NULL, "
        + SYNC_META_COLUMNS_V41 + ")";

    private static void createDiaryEvent(SQLiteDatabase db) {
        db.execSQL(DIARY_EVENT_DDL);
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_diary_ts ON diary_event(ts_ms)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_diary_cat_ts ON diary_event(category, ts_ms)");
    }

    /** Persisted IMU & dashcam events inbox with full physical features,
     * 3-second 16 Hz waveform snippet, 1-tap ground-truth labels for on-device
     * learning, and optional link to diary_event. Bounded retention on unlabeled
     * rows; labeled and Diary-linked rows are kept and merged across backups. */
    public static final String SENSOR_EVENT_DDL =
        "CREATE TABLE IF NOT EXISTS sensor_event ("
        + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
        + "uuid TEXT NOT NULL UNIQUE,"
        + "ts_ms INTEGER NOT NULL,"
        + "source TEXT NOT NULL,"
        + "predicted_label TEXT NOT NULL,"
        + "predicted_conf REAL,"
        + "direction TEXT,"
        + "user_label TEXT,"
        + "reviewed INTEGER NOT NULL DEFAULT 0,"
        + "diary_entry_id INTEGER,"
        + "sensitivity TEXT,"
        + "speed_kmh REAL,"
        + "odo_km REAL,"
        + "lat REAL,"
        + "lon REAL,"
        + "peak_z_g REAL,"
        + "peak_x_g REAL,"
        + "peak_y_g REAL,"
        + "mean_x_g REAL,"
        + "mean_y_g REAL,"
        + "rms_z_g REAL,"
        + "peak_jerk_x_gs REAL,"
        + "peak_jerk_z_gs REAL,"
        + "pulse_samples INTEGER,"
        + "brake_pedal INTEGER,"
        + "can_dv_dt REAL,"
        + "drive_kw REAL,"
        + "cruise INTEGER,"
        + "waveform TEXT,"
        + "clip_name TEXT,"
        + "updated_ms INTEGER NOT NULL)";

    private static void createSensorEvent(SQLiteDatabase db) {
        db.execSQL(SENSOR_EVENT_DDL);
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sensor_event_ts ON sensor_event(ts_ms DESC)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sensor_event_diary ON sensor_event(diary_entry_id)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sensor_event_label "
            + "ON sensor_event(user_label) WHERE user_label IS NOT NULL");
    }

    private static void createAux12vReading(SQLiteDatabase db) {
        db.execSQL(AUX_12V_READING_DDL);
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_aux12v_ts ON aux_12v_reading(ts_ms)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // v1 -> v2: dropped daily_odometer (folded into telemetry_sample).
        // v2 -> v3: added telemetry_sample.altitude_m; dropped the snapshot
        // columns from park_session/trip (pure telemetry_sample duplication,
        // see their own comments in onCreate); added trip.ascent_m/descent_m.
        // v3 -> v4: added telemetry_sample.instant_power_kw_est (the SOC-delta
        // estimate — see Telemetry.java).
        // Early versions used drop-and-recreate; later versions with persistent
        // data require ALTER TABLE migrations (see v5 -> v6 below).
        if (oldVersion < 4) {
            db.execSQL("DROP TABLE IF EXISTS telemetry_sample");
            db.execSQL("DROP TABLE IF EXISTS charge_session");
            db.execSQL("DROP TABLE IF EXISTS daily_odometer");
            db.execSQL("DROP TABLE IF EXISTS park_session");
            db.execSQL("DROP TABLE IF EXISTS trip");
            db.execSQL("DROP TABLE IF EXISTS comfort_event");
            db.execSQL("DROP TABLE IF EXISTS battery_health_reading");
            onCreate(db);
            return;
        }
        // v4 -> v5: added daily_odo. Unlike earlier upgrades, this runs on a
        // database with irreplaceable driving history; drop-and-recreate would
        // destroy data. TelemetryRollup backfills daily_odo from existing
        // telemetry_sample rows on first run; migration only needs to create the table.
        if (oldVersion < 5) {
            db.execSQL("CREATE TABLE IF NOT EXISTS daily_odo ("
                + "date TEXT PRIMARY KEY,"
                + "first_odo_km REAL NOT NULL, last_odo_km REAL NOT NULL)");
        }
        // v5 -> v6: daily_odo -> daily_stat, wider (see createDailyStat's own
        // comment). Dropping daily_odo here is safe DESPITE the v4->v5
        // comment's warning about real history: daily_odo's own rows are not
        // themselves irreplaceable data, only a cache TelemetryRollup derives
        // from telemetry_sample -- and TelemetryRollup only ever prunes a raw
        // day AFTER daily_odo/daily_stat has it, so every day daily_odo has
        // frozen so far is still sitting in telemetry_sample too, untouched.
        // Dropping and letting TelemetryRollup recompute into the new,
        // richer table loses nothing.
        if (oldVersion < 6) {
            db.execSQL("DROP TABLE IF EXISTS daily_odo");
            createDailyStat(db);
        }
        // v6 -> v7: added daily_stat.discharge_kwh (energy consumed per day,
        // integrated from instant_power_kw_est — see TelemetryRollup). Simply
        // adding the column would leave already-frozen days with false "0 kWh"
        // values indistinguishable from actual zeros. Instead, clear daily_stat
        // rows to force TelemetryRollup to recompute them on next run with
        // discharge_kwh included. This is safe because telemetry_sample retains
        // the raw data for all historical days within the retention window.
        if (oldVersion < 7) {
            db.execSQL("ALTER TABLE daily_stat ADD COLUMN discharge_kwh REAL NOT NULL DEFAULT 0");
            db.execSQL("DELETE FROM daily_stat");
        }
        // v7 -> v8: added 3 distinct power metrics across telemetry_sample, trip, and daily_stat:
        // 1. Power (net: power_kw / instant_power_kw_est, energy_net_kwh, net_kwh)
        // 2. Power spent (power_spent_kw, energy_spent_kwh, discharge_kwh, spent_kwh)
        // 3. Regen (power_regen_kw, energy_regen_kwh, regen_kwh)
        if (oldVersion < 8) {
            db.execSQL("ALTER TABLE telemetry_sample ADD COLUMN power_spent_kw REAL");
            db.execSQL("ALTER TABLE telemetry_sample ADD COLUMN power_regen_kw REAL");
            db.execSQL("ALTER TABLE telemetry_sample ADD COLUMN energy_spent_kwh REAL");
            db.execSQL("ALTER TABLE telemetry_sample ADD COLUMN energy_regen_kwh REAL");
            db.execSQL("ALTER TABLE telemetry_sample ADD COLUMN energy_net_kwh REAL");

            db.execSQL("ALTER TABLE trip ADD COLUMN spent_kwh REAL");
            db.execSQL("ALTER TABLE trip ADD COLUMN net_kwh REAL");

            db.execSQL("ALTER TABLE daily_stat ADD COLUMN regen_kwh REAL NOT NULL DEFAULT 0");
            db.execSQL("ALTER TABLE daily_stat ADD COLUMN net_kwh REAL NOT NULL DEFAULT 0");

            db.execSQL("DELETE FROM daily_stat");
        }
        // v8 -> v9: added cost tracking for charging sessions (cost, dismissed) and daily charge cost
        if (oldVersion < 9) {
            db.execSQL("ALTER TABLE charge_session ADD COLUMN cost REAL");
            db.execSQL("ALTER TABLE charge_session ADD COLUMN dismissed INTEGER NOT NULL DEFAULT 0");
            db.execSQL("ALTER TABLE daily_stat ADD COLUMN charge_cost REAL NOT NULL DEFAULT 0");
        }
        // v9 -> v10: driving energy now excludes gear=P (4), while retaining
        // zero-speed samples in a driving gear for stopped traffic. Invalidate
        // only summaries that still have raw telemetry available. Older frozen
        // days may already have had their raw rows pruned; deleting those rows
        // would permanently erase their history rather than improve it.
        if (oldVersion < 10) {
            db.execSQL("DELETE FROM daily_stat WHERE date IN ("
                + "SELECT DISTINCT date(ts_ms/1000,'unixepoch','localtime') "
                + "FROM telemetry_sample)");
        }
        // v10 -> v11: persist the session's peak charger voltage. Voltage
        // remains stable while DC current tapers, making it a more reliable
        // AC/DC discriminator than average power. Backfill sessions whose raw
        // samples are still available; older rows intentionally stay unknown.
        if (oldVersion < 11) {
            db.execSQL("ALTER TABLE charge_session ADD COLUMN max_charge_v REAL");
            db.execSQL("UPDATE charge_session SET max_charge_v = ("
                + "SELECT MAX(charge_v) FROM telemetry_sample "
                + "WHERE telemetry_sample.id BETWEEN charge_session.start_sample_id "
                + "AND charge_session.end_sample_id) "
                + "WHERE start_sample_id IS NOT NULL AND end_sample_id IS NOT NULL");
        }
        // v11 -> v12: explicit Valet intervals group their underlying trips
        // in Daily Stats while leaving the original trip rows untouched.
        if (oldVersion < 12) createValetSession(db);
        // v12 briefly required end_ms at activation time, which made durable
        // active rows impossible. Rebuild the new table with a nullable end.
        if (oldVersion < 13) {
            db.execSQL("ALTER TABLE valet_session RENAME TO valet_session_v12");
            createValetSession(db);
            db.execSQL("INSERT INTO valet_session (id,start_ms,end_ms,start_odo_km,end_odo_km,"
                + "start_soc,end_soc,max_speed_kmh,max_power_kw) SELECT id,start_ms,end_ms,"
                + "start_odo_km,end_odo_km,start_soc,end_soc,max_speed_kmh,max_power_kw FROM valet_session_v12");
            db.execSQL("DROP TABLE valet_session_v12");
        }
        if (oldVersion < 14) createChargeStopEvent(db);
        // v15 repairs the v13 migration helper, which accidentally recreated
        // end_ms as NOT NULL and therefore rejected activation-time rows.
        if (oldVersion < 15) {
            db.execSQL("ALTER TABLE valet_session RENAME TO valet_session_v14");
            createValetSession(db);
            db.execSQL("INSERT INTO valet_session (id,start_ms,end_ms,start_odo_km,end_odo_km,"
                + "start_soc,end_soc,max_speed_kmh,max_power_kw) SELECT id,start_ms,end_ms,"
                + "start_odo_km,end_odo_km,start_soc,end_soc,max_speed_kmh,max_power_kw FROM valet_session_v14");
            db.execSQL("DROP TABLE valet_session_v14");
        }
        // v16: battery temperature, from the OBD2 dongle (Obd2Reader
        // .freshBattTempC()) -- there was previously no column for it at
        // all, so nothing to backfill; it only starts recording from here.
        if (oldVersion < 16) {
            db.execSQL("ALTER TABLE telemetry_sample ADD COLUMN battery_temp_c REAL");
        }
        // v17: on at least one real device, valet_session's end_ms is STILL
        // NOT NULL even though user_version already reads 16 -- the v15 fix
        // above only runs when oldVersion < 15, but this device's
        // user_version was already bumped past 15 by an earlier out-of-band
        // build (see the VERSION-10 note near the top of this file) before
        // the v15 fix existed, so it was silently skipped forever and every
        // valet activation has been failing on the NOT NULL constraint since.
        // Re-run the identical rebuild under a version number no device has
        // seen yet, unconditionally.
        if (oldVersion < 17) {
            db.execSQL("ALTER TABLE valet_session RENAME TO valet_session_v16");
            createValetSession(db);
            db.execSQL("INSERT INTO valet_session (id,start_ms,end_ms,start_odo_km,end_odo_km,"
                + "start_soc,end_soc,max_speed_kmh,max_power_kw) SELECT id,start_ms,end_ms,"
                + "start_odo_km,end_odo_km,start_soc,end_soc,max_speed_kmh,max_power_kw FROM valet_session_v16");
            db.execSQL("DROP TABLE valet_session_v16");
        }
        // v17 -> v18: preserve the VHAL's decimal SoC beside the established
        // whole-percent display value. It supports explicitly-estimated
        // no-OBD trip totals without changing existing UI/HA semantics.
        if (oldVersion < 18) {
            db.execSQL("ALTER TABLE telemetry_sample ADD COLUMN battery_raw_pct REAL");
        }
        if (oldVersion < 19) {
            db.execSQL("ALTER TABLE trip ADD COLUMN energy_source TEXT");
            db.execSQL("ALTER TABLE trip ADD COLUMN estimated_net_kwh REAL");
        }
        if (oldVersion < 20) createTripEnergySegment(db);
        // v20 -> v21: was this sample's energy measured (OBD2) or estimated
        // (VHAL SoC-delta)? See EnergySource. Nullable, forward-only -- no
        // backfill for pre-migration rows, since the split for that history
        // was never captured (that's the bug this migration fixes, not
        // something recoverable). energy_spent_est_kwh/energy_regen_est_kwh
        // are the SoC-delta estimate, now recorded every tick regardless of
        // whether OBD2 was available that tick, so a mid-trip disconnect
        // doesn't cold-start the estimate and any period can be
        // reconstructed on a consistent all-estimated basis later.
        //
        // NOT FULLY UNRECOVERABLE, THOUGH -- for a row dated on/after
        // 2026-09-13 (when telemetry_sample.battery_temp_c was added, v16
        // below), that column is itself proof OBD2 was connected: it is the
        // one column ChargeCurrentCurveDialog documents as "genuinely
        // OBD2-exclusive" -- VHAL never fills it. So if a user reports the
        // same "really measured, shown as estimated" bug for data from that
        // window, a targeted migration can reclassify any row where
        // energy_source says estimated but battery_temp_c IS NOT NULL,
        // instead of telling them it's gone. Rows before 2026-09-13 still
        // have nothing to cross-check against -- those genuinely are gone.
        // Not written as a migration here because nobody has hit it a
        // second time yet; do this only in response to an actual report.
        if (oldVersion < 21) {
            db.execSQL("ALTER TABLE telemetry_sample ADD COLUMN energy_measured INTEGER");
            db.execSQL("ALTER TABLE telemetry_sample ADD COLUMN energy_spent_est_kwh REAL");
            db.execSQL("ALTER TABLE telemetry_sample ADD COLUMN energy_regen_est_kwh REAL");
            db.execSQL("ALTER TABLE daily_stat ADD COLUMN energy_source TEXT");
        }
        // v21 -> v22: makes good on the "NOT FULLY UNRECOVERABLE" comment
        // above -- a user reported the exact "OBD2 connected, shown as
        // estimated" bug for real, on data young enough for the
        // battery_temp_c cross-check to apply. See repairEstimatedFlag().
        if (oldVersion < 22) repairEstimatedFlag(db);
        // v23: every battery_temp_c stored so far is the byte of OBD2 DID
        // 4B3C, which is not a temperature (it read 67 on a 20 C cold
        // start). Clear it so no chart shows it. The column also marks a
        // row as OBD2-measured (MEASURED_ROW_SQL), so move that fact into
        // energy_measured first -- no row's energy source changes.
        if (oldVersion < 23) clearBogusBatteryTemp(db);
        // v24: odometer read 0 while the car woke up, and that 0 was saved.
        // A day that started with it showed the whole odometer as the day's
        // distance. Remove the zeros and repair the days frozen from them.
        if (oldVersion < 24) for (String sql : REPAIR_ZERO_ODO_SQL) db.execSQL(sql);
        // v25: a charge left plugged in after 100% kept counting the car's
        // frozen current and voltage (see ChargeSession.FULL_TAIL_MS). Take
        // that tail out of the charges whose samples are still kept.
        if (oldVersion < 25) removeFrozenFullTail(db);
        // v26: "Exact energy" (CAN via roadcastd). climate_kw is the climate
        // system's electrical power; charge_session.kwh_battery is what went
        // INTO the battery (CAN V x I), next to kwh, which is the wall side.
        // Both NULL unless the CAN reader was live. Forward-only.
        if (oldVersion < 26) {
            db.execSQL("ALTER TABLE telemetry_sample ADD COLUMN climate_kw REAL");
            db.execSQL("ALTER TABLE charge_session ADD COLUMN kwh_battery REAL");
        }
        // v27: drive mode and regen level per sample, for efficiency per
        // mode. NULL on rows written before this version.
        if (oldVersion < 27) {
            db.execSQL("ALTER TABLE telemetry_sample ADD COLUMN drive_mode INTEGER");
            db.execSQL("ALTER TABLE telemetry_sample ADD COLUMN regen_mode INTEGER");
        }
        // v28: trip routes (trip_point) and where each charge was. The v27
        // trip_mode_segment summary goes: the modes are kept raw on the
        // samples and on the points instead, and analysed later.
        if (oldVersion < 28) {
            db.execSQL("DROP TABLE IF EXISTS trip_mode_segment");
            createTripPoint(db);
            db.execSQL("ALTER TABLE charge_session ADD COLUMN lat REAL");
            db.execSQL("ALTER TABLE charge_session ADD COLUMN lon REAL");
        }
        // v29: where a trip's energy went (CAN only). NULL on older trips and
        // on trips CAN did not measure whole.
        if (oldVersion < 29) {
            for (String col : TRIP_SPLIT_COLUMNS_V29.split(",")) db.execSQL("ALTER TABLE trip ADD COLUMN " + col.trim());
        }
        // v30: the climate fan's energy (12 V, sensors.FanPower), part of climate.
        if (oldVersion < 30) db.execSQL("ALTER TABLE trip ADD COLUMN fan_kwh REAL");
        // v31: charges that saved no place get the last route point before
        // they started (the car does not move while it charges).
        if (oldVersion < 31) db.execSQL(CHARGE_PLACE_BACKFILL_SQL);
        // v32: each day's battery temperature and stays at 100 %
        // (sensors.BatteryHeat), kept past the samples' ~90 days. Filled by
        // the next rollup for every day the samples still cover.
        if (oldVersion < 32) {
            for (String col : HEAT_COLUMNS_V32.split(",")) db.execSQL("ALTER TABLE daily_stat ADD COLUMN " + col.trim());
        }
        // v33: each day's time under 10 % and 20 % (sensors.BatteryHeat).
        // The days the samples still cover are marked not stored, so the
        // next rollup stores them again with the new columns filled.
        if (oldVersion < 33) {
            for (String col : LOW_COLUMNS_V33.split(",")) db.execSQL("ALTER TABLE daily_stat ADD COLUMN " + col.trim());
            db.execSQL("UPDATE daily_stat SET heat_done = NULL WHERE date >= date('now', 'localtime', '-88 days')");
        }
        // v34: the same numbers for the outside air (sensors.BatteryHeat),
        // shown on the charge page when no dongle read the battery. The days
        // the samples still cover are stored again, as in v33.
        if (oldVersion < 34) {
            for (String col : OUT_COLUMNS_V34.split(",")) db.execSQL("ALTER TABLE daily_stat ADD COLUMN " + col.trim());
            db.execSQL("UPDATE daily_stat SET heat_done = NULL WHERE date >= date('now', 'localtime', '-88 days')");
        }
        // v35: each day's moving time (sensors.MovingTime), for the stats
        // page's moving speed. NULL = not stored: the next rollup fills the
        // days the samples still cover, and a read works it out until then.
        if (oldVersion < 35) db.execSQL("ALTER TABLE daily_stat ADD COLUMN " + MOVING_COLUMN_V35);
        // v36: Car Diary (diary_event) and 12V health history (aux_12v_reading).
        if (oldVersion < 36) {
            createDiaryEvent(db);
            createAux12vReading(db);
        }
        // v37: head-unit IMU road & driver scores + automatic OSM toll tables.
        // Per-column existence check & IF NOT EXISTS keep the migration idempotent.
        if (oldVersion < 37) {
            addColumnsIfMissing(db, "trip_point", TRIP_POINT_ROAD_COLUMNS_V37);
            addColumnsIfMissing(db, "trip", TRIP_SCORE_COLUMNS_V37);
            addColumnsIfMissing(db, "valet_session", VALET_SCORE_COLUMNS_V37);
            createTollTables(db);
        }
        // v38: what parking cost (a car park, paid street parking, or Valet).
        if (oldVersion < 38) createParkingCost(db);
        // v39: trips joined or split by hand (issue #210).
        if (oldVersion < 39) createTripEdit(db);
        // v40: the climate log also saves where the air goes and the rear
        // window defogger. NULL = not read (and every row before v40).
        if (oldVersion < 40) addColumnsIfMissing(db, "comfort_event", COMFORT_COLUMNS_V40);
        if (oldVersion < 41) {
            upgradeToV41(db);
        }
        // v42: a day's charge totals once left out every charge whose card the
        // driver had closed (nearly all of them). Recount every day with a charge.
        if (oldVersion < 42) db.execSQL(CHARGE_DAYS_DIRTY_SQL_V42);
        // v43: persisted IMU & dashcam events inbox with full features, waveform,
        // 1-tap ground-truth labels, and optional link to diary_event.
        if (oldVersion < 43) {
            createSensorEvent(db);
        }
    }

    /** v42: marks every local day that has a charge for the rollup to recount. */
    public static final String CHARGE_DAYS_DIRTY_SQL_V42 =
        "INSERT OR REPLACE INTO dirty_date (date, marked_ms) "
      + "SELECT DISTINCT date(start_ms/1000,'unixepoch','localtime'), "
      + "CAST(strftime('%s','now') AS INTEGER) * 1000 "
      + "FROM charge_session WHERE start_ms > 0";

    private static void createSyncTablesAndIndexes(SQLiteDatabase db) {
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_trip_uid ON trip(uid) WHERE uid IS NOT NULL");
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_charge_session_uid "
            + "ON charge_session(uid) WHERE uid IS NOT NULL");
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_valet_session_uid "
            + "ON valet_session(uid) WHERE uid IS NOT NULL");
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_trip_edit_uid "
            + "ON trip_edit(uid) WHERE uid IS NOT NULL");
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_battery_health_uid "
            + "ON battery_health_reading(uid) WHERE uid IS NOT NULL");
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_aux_12v_uid "
            + "ON aux_12v_reading(uid) WHERE uid IS NOT NULL");
        db.execSQL(SyncJournal.SYNC_CHANGE_DDL);
        db.execSQL(SyncJournal.SYNC_CHANGE_IDX_DDL);
        db.execSQL(SyncJournal.DIRTY_DATE_DDL);
        db.execSQL(SyncJournal.DOMAIN_CONFIG_DDL);
    }

    private static void upgradeToV41(SQLiteDatabase db) {
        addColumnsIfMissing(db, "trip", TRIP_SUMMARY_COLUMNS_V41 + ", " + SYNC_META_COLUMNS_V41);
        addColumnsIfMissing(db, "charge_session",
            SYNC_META_COLUMNS_V41 + ", " + CHARGE_CURVE_COLUMN_V41);
        addColumnsIfMissing(db, "valet_session", SYNC_META_COLUMNS_V41);
        addColumnsIfMissing(db, "trip_edit", SYNC_META_COLUMNS_V41);
        addColumnsIfMissing(db, "battery_health_reading", SYNC_META_COLUMNS_V41);
        addColumnsIfMissing(db, "aux_12v_reading", SYNC_META_COLUMNS_V41);
        addColumnsIfMissing(db, "diary_event", UPDATED_MS_COLUMN_V41);
        addColumnsIfMissing(db, "daily_stat", UPDATED_MS_COLUMN_V41);
        createSyncTablesAndIndexes(db);
        SyncUids.backfillMissingUids(db);
        backfillV41TripAndChargeSnapshots(db);
    }

    private static void backfillV41TripAndChargeSnapshots(SQLiteDatabase db) {
        java.util.List<long[]> trips = new java.util.ArrayList<>();
        try (Cursor c = db.rawQuery(
                "SELECT id, start_ms, end_ms, COALESCE(start_sample_id, -1), "
                    + "COALESCE(end_sample_id, -1) FROM trip "
                    + "WHERE distance_km IS NULL AND end_ms IS NOT NULL", null)) {
            while (c.moveToNext()) {
                trips.add(new long[]{
                    c.getLong(0), c.getLong(1), c.getLong(2), c.getLong(3), c.getLong(4)
                });
            }
        }
        android.content.ContentValues cv = new android.content.ContentValues();
        for (long[] t : trips) {
            cv.clear();
            cv.put("duration_s", Math.max(0L, (t[2] - t[1]) / 1000L));
            if (t[3] >= 0L && t[4] >= t[3]) {
                try (Cursor s = db.rawQuery(
                        "SELECT s1.odo_km, s2.odo_km, s1.battery_pct, s2.battery_pct, "
                            + "s1.battery_raw_pct, s2.battery_raw_pct, "
                            + "(SELECT MAX(ts.speed_kmh) FROM telemetry_sample ts WHERE ts.id BETWEEN ? AND ?), "
                            + "(SELECT AVG(ts.outside_temp_c) FROM telemetry_sample ts "
                            + "WHERE ts.id BETWEEN ? AND ? AND ts.outside_temp_c IS NOT NULL) "
                            + "FROM telemetry_sample s1 LEFT JOIN telemetry_sample s2 ON s2.id = ? "
                            + "WHERE s1.id = ?",
                        new String[]{
                            String.valueOf(t[3]), String.valueOf(t[4]),
                            String.valueOf(t[3]), String.valueOf(t[4]),
                            String.valueOf(t[4]), String.valueOf(t[3])
                        })) {
                    if (s.moveToFirst()) {
                        Double odo1 = s.isNull(0) ? null : s.getDouble(0);
                        Double odo2 = s.isNull(1) ? null : s.getDouble(1);
                        if (odo1 != null && odo1 > 0.0) {
                            cv.put("odo_start_km", odo1);
                        }
                        if (odo2 != null && odo2 > 0.0) {
                            cv.put("odo_end_km", odo2);
                        }
                        if (odo1 != null && odo1 > 0.0 && odo2 != null && odo2 >= odo1) {
                            cv.put("distance_km", odo2 - odo1);
                        }
                        if (!s.isNull(2)) {
                            cv.put("soc_start_pct", s.getInt(2));
                        }
                        if (!s.isNull(3)) {
                            cv.put("soc_end_pct", s.getInt(3));
                        }
                        if (!s.isNull(4)) {
                            cv.put("soc_raw_start_pct", s.getDouble(4));
                        }
                        if (!s.isNull(5)) {
                            cv.put("soc_raw_end_pct", s.getDouble(5));
                        }
                        if (!s.isNull(6)) {
                            cv.put("max_speed_kmh", s.getDouble(6));
                        }
                        if (!s.isNull(7)) {
                            cv.put("avg_temp_c", s.getDouble(7));
                        }
                    }
                }
            }
            db.update("trip", cv, "id = ?", new String[]{String.valueOf(t[0])});
        }

        java.util.List<long[]> charges = new java.util.ArrayList<>();
        try (Cursor c = db.rawQuery(
                "SELECT id, start_ms, end_ms FROM charge_session WHERE curve_json IS NULL",
                null)) {
            while (c.moveToNext()) {
                charges.add(new long[]{c.getLong(0), c.getLong(1), c.getLong(2)});
            }
        }
        for (long[] ch : charges) {
            String curve = ChargeCurveCodec.buildFromDb(db, ch[1], ch[2]);
            if (curve != null) {
                cv.clear();
                cv.put("curve_json", curve);
                db.update("charge_session", cv, "id = ?", new String[]{String.valueOf(ch[0])});
            }
        }
    }

    /** comfort_event, v40: air direction (EffortTable.DIR_*) and the rear
     *  window defogger (1/0). */
    static final String COMFORT_COLUMNS_V40 = "direction INTEGER, rear_defrost INTEGER";

    private static void addColumnsIfMissing(SQLiteDatabase db, String table, String columnDefs) {
        java.util.Set<String> existing = new java.util.HashSet<>();
        Cursor c = db.rawQuery("PRAGMA table_info(" + table + ")", null);
        try {
            while (c.moveToNext()) existing.add(c.getString(1));
        } finally { c.close(); }
        for (String raw : columnDefs.split(",")) {
            String def = raw.trim();
            if (def.isEmpty()) continue;
            String name = def.split("\\s+")[0];
            if (!existing.contains(name)) {
                db.execSQL("ALTER TABLE " + table + " ADD COLUMN " + def);
            }
        }
    }

    /** sensors.MovingTime's time with a speed above zero, ms per day. */
    static final String MOVING_COLUMN_V35 = "moving_ms INTEGER";

    /** sensors.BatteryHeat's outside air per day: min, max and when, sum and
     * count, and the readings while at 100 % (max, sum, count). */
    static final String OUT_COLUMNS_V34 =
        "out_t_min REAL, out_t_max REAL, out_t_max_ms INTEGER, out_t_sum REAL, out_t_n INTEGER, "
      + "full_out_t_max REAL, full_out_t_sum REAL, full_out_t_n INTEGER";

    /** sensors.BatteryHeat's time under 10 % and under 20 %, ms per day. */
    static final String LOW_COLUMNS_V33 = "below10_ms INTEGER, below20_ms INTEGER";

    /** sensors.BatteryHeat's per-day numbers: battery temperature (min, max
     * and when, sum and count for the mean) and the stays at 100 % that
     * began that day (count, total and longest ms, temperature while at
     * 100 %). heat_done = stored by BatteryHeat.storeDays. */
    static final String HEAT_COLUMNS_V32 =
        "batt_t_min REAL, batt_t_max REAL, batt_t_max_ms INTEGER, batt_t_sum REAL, batt_t_n INTEGER, "
      + "full_n INTEGER, full_ms INTEGER, full_longest_ms INTEGER, "
      + "full_t_max REAL, full_t_sum REAL, full_t_n INTEGER, heat_done INTEGER";

    /** Raw, so a better climate fit later re-reads old trips. All from the
     * same CAN samples: battery net over them (can_net_kwh), drive motor
     * energy out and back (VCU_DrvPwrAct), the integral of the raw climate
     * signal (VCU_ThermalPwrAct) and the seconds it was on, and the fan's
     * energy (fan_kwh, from the fan level through sensors.FanPower). Read
     * through sensors.EnergySplit, which scales the parts to the trip's
     * net_kwh. */
    static final String TRIP_SPLIT_COLUMNS_V29 =
        "can_net_kwh REAL, drive_spent_kwh REAL, drive_regen_kwh REAL, climate_raw_kwh REAL, climate_on_s REAL";
    static final String TRIP_SPLIT_COLUMNS = TRIP_SPLIT_COLUMNS_V29 + ", fan_kwh REAL";

    // The kWh changes; the R$/kWh does not -- the cost is almost always
    // entered with the per-kWh button, so it scales with the kWh.
    // daily_stat is frozen, so its charge totals are summed again, the same
    // way TelemetryRollup sums them, only for the days of repaired charges.
    static final String RESUM_DAY_CHARGES_SQL =
        "UPDATE daily_stat SET "
      + " charge_kwh = (SELECT COALESCE(SUM(kwh), 0) FROM charge_session"
      + "   WHERE date(start_ms/1000,'unixepoch','localtime') = daily_stat.date),"
      + " charge_cost = (SELECT COALESCE(SUM(cost), 0) FROM charge_session"
      + "   WHERE date(start_ms/1000,'unixepoch','localtime') = daily_stat.date)"
      + " WHERE date = (SELECT date(start_ms/1000,'unixepoch','localtime') FROM charge_session WHERE id = ?)";

    private static void removeFrozenFullTail(SQLiteDatabase db) {
        java.util.List<long[]> sessions = new java.util.ArrayList<>();
        Cursor c = db.rawQuery("SELECT id, start_sample_id, end_sample_id FROM charge_session "
            + "WHERE soc_end >= 100 AND start_sample_id >= 0 AND end_sample_id > start_sample_id", null);
        try { while (c.moveToNext()) sessions.add(new long[]{c.getLong(0), c.getLong(1), c.getLong(2)}); }
        finally { c.close(); }

        for (long[] s : sessions) {
            java.util.List<Object[]> rows = new java.util.ArrayList<>();
            Cursor r = db.rawQuery("SELECT ts_ms, charge_a, charge_v, battery_pct FROM telemetry_sample "
                + "WHERE id BETWEEN ? AND ? ORDER BY id",
                new String[]{String.valueOf(s[1]), String.valueOf(s[2])});
            try {
                while (r.moveToNext()) rows.add(new Object[]{r.getLong(0),
                    r.isNull(1) ? null : r.getFloat(1), r.isNull(2) ? null : r.getFloat(2),
                    r.isNull(3) ? null : r.getInt(3)});
            } finally { r.close(); }
            double tailKwh = ChargeSession.frozenFullTailWh(rows.toArray(new Object[0][])) / 1000.0;
            if (tailKwh < ChargeSession.MIN_CHARGE_KWH) continue;
            db.execSQL("UPDATE charge_session SET "
                + " avg_power_w = avg_power_w * MAX(0, kwh - ?) / kwh,"
                + " cost = cost * MAX(0, kwh - ?) / kwh,"
                + " kwh = MAX(0, kwh - ?)"
                + " WHERE id = ? AND kwh > 0", new Object[]{tailKwh, tailKwh, tailKwh, s[0]});
            db.execSQL(RESUM_DAY_CHARGES_SQL, new Object[]{s[0]});
            android.util.Log.i("CarDb", String.format(java.util.Locale.US,
                "v25: charge %d minus %.2f kWh counted after full", s[0], tailKwh));
        }
    }

    // Fixes telemetry_sample rows mislabeled "estimated" despite OBD2
    // actually being connected, and the already-frozen daily_stat.energy_source
    // values that were computed from them before the label was fixed --
    // daily_stat is otherwise permanent/never-recomputed (see its own class
    // comment), so this migration is the only chance those days get.
    //
    // Two-step, deliberately in this order:
    // 1. Fix the raw flag: any row with battery_temp_c set (OBD2-exclusive,
    //    see the v21 comment) but energy_measured=0 was really measured.
    //    Unconditional and immediately useful even where step 2 can't
    //    reach -- battery_temp_c didn't exist before 2026-09-13, and
    //    telemetry_sample itself only keeps ~90 days raw (see
    //    TelemetryRollup.RETAIN_DAYS) before a day is pruned down to just
    //    its daily_stat row, so this can only recompute days whose raw
    //    rows are still here. Rows/days it can't reach are left exactly as
    //    they were -- not touched, not guessed at.
    // 2. Recompute daily_stat.energy_source for every date that still has
    //    raw telemetry_sample rows, reusing DrivingConsumption -- the exact
    //    same driving/hasEnergy accumulation TelemetryRollup itself uses --
    //    rather than a second copy of that logic in SQL. Spent/regen/net
    //    kWh are left untouched: per the original bug report, those numbers
    //    were already correct; only the measured/estimated label was wrong.
    // v23, in order. Package-visible so CarDbRowSqlTest runs them on real SQLite.
    static final String[] CLEAR_BOGUS_BATTERY_TEMP_SQL = {
        "UPDATE telemetry_sample SET energy_measured = 1 WHERE battery_temp_c IS NOT NULL",
        "UPDATE telemetry_sample SET battery_temp_c = NULL WHERE battery_temp_c IS NOT NULL",
    };

    // v24, in order. Package-visible so CarDbRowSqlTest runs them on real SQLite.
    // A frozen day's bad end takes, first choice, the day's own real samples
    // (if still kept); then, for the start only, the day before's end (the
    // car does not move overnight); then the other end of the same day, which
    // gives 0 km -- wrong low, never wrong by the whole odometer.
    private static final String DAY_ODO_SQL =
        "(SELECT odo_km FROM telemetry_sample WHERE odo_km > 0 "
      + " AND date(ts_ms/1000,'unixepoch','localtime') = daily_stat.date ORDER BY id %s LIMIT 1)";
    static final String[] REPAIR_ZERO_ODO_SQL = {
        "UPDATE telemetry_sample SET odo_km = NULL WHERE odo_km <= 0",
        "UPDATE charge_session SET odo_start_km = NULL WHERE odo_start_km <= 0",
        "UPDATE valet_session SET start_odo_km = NULL WHERE start_odo_km <= 0",
        "UPDATE valet_session SET end_odo_km = NULL WHERE end_odo_km <= 0",
        "UPDATE daily_stat SET last_odo_km = COALESCE(" + String.format(DAY_ODO_SQL, "DESC")
          + ", CASE WHEN first_odo_km > 0 THEN first_odo_km END, last_odo_km) WHERE last_odo_km <= 0",
        "UPDATE daily_stat SET first_odo_km = COALESCE(" + String.format(DAY_ODO_SQL, "ASC")
          + ", (SELECT p.last_odo_km FROM daily_stat p WHERE p.date < daily_stat.date"
          + "   AND p.last_odo_km > 0 AND p.last_odo_km <= daily_stat.last_odo_km ORDER BY p.date DESC LIMIT 1)"
          + ", last_odo_km) WHERE first_odo_km <= 0",
        // The same distance-over-driving-time TelemetryRollup freezes. Only
        // days no car can reach (> 300 km/h), i.e. the ones frozen from a 0.
        "UPDATE daily_stat SET avg_speed_kmh = CASE WHEN driving_minutes > 0"
          + " THEN MAX(0, last_odo_km - first_odo_km) / (driving_minutes / 60.0) ELSE 0 END"
          + " WHERE avg_speed_kmh > 300",
    };

    private static void clearBogusBatteryTemp(SQLiteDatabase db) {
        for (String sql : CLEAR_BOGUS_BATTERY_TEMP_SQL) db.execSQL(sql);
    }

    private static void repairEstimatedFlag(SQLiteDatabase db) {
        db.execSQL("UPDATE telemetry_sample SET energy_measured = 1 "
            + "WHERE energy_measured = 0 AND " + MEASURED_ROW_SQL);

        Cursor days = db.rawQuery(
            "SELECT DISTINCT date(ts_ms/1000,'unixepoch','localtime') FROM telemetry_sample "
            + "WHERE date(ts_ms/1000,'unixepoch','localtime') IN (SELECT date FROM daily_stat)", null);
        java.util.List<String> dates = new java.util.ArrayList<>();
        try { while (days.moveToNext()) dates.add(days.getString(0)); } finally { days.close(); }
        if (dates.isEmpty()) return;

        java.util.Map<String, DrivingConsumption> acc = new java.util.HashMap<>();
        for (String d : dates) acc.put(d, new DrivingConsumption());
        String placeholders = String.join(",", java.util.Collections.nCopies(dates.size(), "?"));
        Cursor c = db.rawQuery(
            "SELECT date(ts_ms/1000,'unixepoch','localtime') AS day, "
          + "       ts_ms, odo_km, speed_kmh, gear, is_charging, "
          + "       energy_spent_kwh, energy_regen_kwh, instant_power_kw_est, energy_measured "
          + "FROM telemetry_sample "
          + "WHERE date(ts_ms/1000,'unixepoch','localtime') IN (" + placeholders + ") "
          + "ORDER BY day ASC, ts_ms ASC, id ASC", dates.toArray(new String[0]));
        try {
            while (c.moveToNext()) {
                DrivingConsumption a = acc.get(c.getString(0));
                if (a == null) continue;
                long ts = c.getLong(1);
                double odo = c.isNull(2) ? Double.NaN : c.getDouble(2);
                double speed = c.isNull(3) ? Double.NaN : c.getDouble(3);
                Integer gear = c.isNull(4) ? null : c.getInt(4);
                boolean charging = !c.isNull(5) && c.getInt(5) != 0;
                double spent = c.isNull(6) ? Double.NaN : c.getDouble(6);
                double regen = c.isNull(7) ? Double.NaN : c.getDouble(7);
                double power = c.isNull(8) ? Double.NaN : c.getDouble(8);
                Integer measured = c.isNull(9) ? null : c.getInt(9);
                a.add(ts, odo, speed, gear, charging, spent, regen, power, measured);
            }
        } finally { c.close(); }

        for (java.util.Map.Entry<String, DrivingConsumption> e : acc.entrySet()) {
            EnergySource resolved = e.getValue().energySource();
            db.execSQL("UPDATE daily_stat SET energy_source = ? WHERE date = ?",
                new Object[]{resolved.name(), e.getKey()});
        }
    }

    private Handler io;
    private synchronized Handler handler() {
        if (io == null) {
            HandlerThread t = new HandlerThread("cardb");
            t.start();
            io = new Handler(t.getLooper());
        }
        return io;
    }

    /** Posts a write operation to the single writer thread. The runnable
     * should call getWritableDatabase() or db() itself; this method only
     * serializes access, ensuring no concurrent writes. */
    public void write(Runnable r) { handler().post(r); }

    /** Executes {@code work} inside a SQLite transaction on the single writer thread. */
    public void writeTx(final TxWork work) {
        writeTx(work, null);
    }

    /** Executes {@code work} in a transaction and invokes {@code afterCommit} on the writer thread if committed. */
    public void writeTx(final TxWork work, final Runnable afterCommit) {
        if (work == null) {
            return;
        }
        write(() -> {
            if (runInTransaction(db(), work) && afterCommit != null) {
                afterCommit.run();
            }
        });
    }

    /** Executes {@code work} synchronously inside a SQLite transaction on the writer thread. */
    public <T> T writeTxSync(final TxCall<T> work) {
        if (work == null) {
            return null;
        }
        Handler h = handler();
        if (Looper.myLooper() == h.getLooper()) {
            return callInTransaction(db(), work);
        }
        final AtomicReference<T> result = new AtomicReference<>();
        final AtomicReference<RuntimeException> err = new AtomicReference<>();
        final CountDownLatch latch = new CountDownLatch(1);
        h.post(() -> {
            try {
                result.set(callInTransaction(db(), work));
            } catch (RuntimeException e) {
                err.set(e);
            } catch (Throwable t) {
                err.set(new RuntimeException(t));
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted waiting for CarDb transaction", e);
        }
        if (err.get() != null) {
            throw err.get();
        }
        return result.get();
    }

    private static boolean runInTransaction(SQLiteDatabase db, TxWork work) {
        db.beginTransaction();
        try {
            work.run(db);
            db.setTransactionSuccessful();
            return true;
        } catch (Throwable t) {
            Log.w("CarDb", "writeTx failed: " + t);
            return false;
        } finally {
            if (db.inTransaction()) {
                db.endTransaction();
            }
        }
    }

    private static <T> T callInTransaction(SQLiteDatabase db, TxCall<T> work) {
        db.beginTransaction();
        try {
            T out = work.call(db);
            db.setTransactionSuccessful();
            return out;
        } finally {
            if (db.inTransaction()) {
                db.endTransaction();
            }
        }
    }

    /** Returns the writable database instance. Reads are synchronous and
     * thread-safe; calls can be made from any thread. */
    public SQLiteDatabase db() {
        if (!upgradeCopyChecked) copyBeforeUpgrade();
        return getWritableDatabase();
    }

    /** Before the first open: when that open will run onUpgrade, keep a copy
     * of the old car.db first (DbUpgradeCopy). Once per process. */
    private synchronized void copyBeforeUpgrade() {
        if (upgradeCopyChecked) return;
        try {
            if (live) DbUpgradeCopy.ifNeeded(app, NAME, VERSION);
        } finally {
            upgradeCopyChecked = true;
        }
    }

    /** Returns the ID of the most recently inserted telemetry_sample row,
     * or -1 if none exist. Used by TripSession/ParkSession to stamp their
     * start/end_sample_id pointers. Queries fresh on each call rather than
     * relying on cross-class ordering of operations, so the result is the
     * latest sample available at query time. */
    public long latestSampleId() {
        android.database.Cursor c = db().rawQuery(
            "SELECT id FROM telemetry_sample ORDER BY id DESC LIMIT 1", null);
        try {
            return c.moveToFirst() ? c.getLong(0) : -1;
        } finally { c.close(); }
    }
}
