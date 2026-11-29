package com.geely.drivemem.car;

import android.content.ContentValues;
import android.database.sqlite.SQLiteDatabase;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Unified local change journal (`sync_change`), daily rollup invalidation set (`dirty_date`),
 * and durable domain configuration store (`domain_config`).
 */
public final class SyncJournal {
    public static final String OP_UPSERT = "upsert";
    public static final String OP_DELETE = "delete";

    public static final String COL_DAILY_STAT = "daily_stat";
    public static final String COL_TRIP = "trip";
    public static final String COL_TRIP_ROUTE = "trip_route";
    public static final String COL_TRIP_EDIT = "trip_edit";
    public static final String COL_CHARGE_SESSION = "charge_session";
    public static final String COL_VALET_SESSION = "valet_session";
    public static final String COL_TOLL_BOOTH = "toll_booth";
    public static final String COL_TOLL_PASSAGE = "toll_passage";
    public static final String COL_PARKING_COST = "parking_cost";
    public static final String COL_DIARY_ENTRY = "diary_entry";
    public static final String COL_HEALTH_READING = "health_reading";
    public static final String COL_DOMAIN_CONFIG = "domain_config";

    public static final String SYNC_CHANGE_DDL =
        "CREATE TABLE IF NOT EXISTS sync_change ("
      + "seq INTEGER PRIMARY KEY AUTOINCREMENT,"
      + "collection TEXT NOT NULL,"
      + "uid TEXT NOT NULL,"
      + "op TEXT NOT NULL,"
      + "updated_ms INTEGER NOT NULL)";

    public static final String SYNC_CHANGE_IDX_DDL =
        "CREATE INDEX IF NOT EXISTS idx_sync_change_col_uid ON sync_change(collection, uid)";

    public static final String DIRTY_DATE_DDL =
        "CREATE TABLE IF NOT EXISTS dirty_date ("
      + "date TEXT PRIMARY KEY,"
      + "marked_ms INTEGER NOT NULL)";

    public static final String DOMAIN_CONFIG_DDL =
        "CREATE TABLE IF NOT EXISTS domain_config ("
      + "key TEXT PRIMARY KEY,"
      + "value_json TEXT NOT NULL,"
      + "updated_ms INTEGER NOT NULL)";

    private static final DateTimeFormatter ISO_DATE = DateTimeFormatter.ISO_LOCAL_DATE;

    private SyncJournal() {}

    /** Records an upsert in `sync_change` inside the caller's transaction. */
    public static void recordUpsert(SQLiteDatabase db, String collection, String uid,
                                    long updatedMs) {
        record(db, collection, uid, OP_UPSERT, updatedMs);
    }

    /** Records a delete in `sync_change` inside the caller's transaction. */
    public static void recordDelete(SQLiteDatabase db, String collection, String uid,
                                    long updatedMs) {
        record(db, collection, uid, OP_DELETE, updatedMs);
    }

    private static void record(SQLiteDatabase db, String collection, String uid, String op,
                               long updatedMs) {
        if (db == null || collection == null || uid == null || uid.isEmpty()) {
            return;
        }
        ContentValues cv = new ContentValues();
        cv.put("collection", collection);
        cv.put("uid", uid);
        cv.put("op", op);
        cv.put("updated_ms", updatedMs);
        db.insert("sync_change", null, cv);
    }

    /** Marks a YYYY-MM-DD local calendar day for rollup recomputation. */
    public static void markDateDirty(SQLiteDatabase db, String dateStr, long nowMs) {
        if (db == null || dateStr == null || dateStr.isEmpty()) {
            return;
        }
        ContentValues cv = new ContentValues();
        cv.put("date", dateStr);
        cv.put("marked_ms", nowMs);
        db.insertWithOnConflict("dirty_date", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    /** Marks the local calendar date containing {@code tsMs} as dirty. */
    public static void markTimestampDirty(SQLiteDatabase db, long tsMs, long nowMs) {
        if (db == null || tsMs <= 0L) {
            return;
        }
        markDateDirty(db, formatLocalDate(tsMs, ZoneId.systemDefault()), nowMs);
    }

    /** Formats epoch milliseconds as YYYY-MM-DD in {@code zone}. Pure-JVM helper. */
    public static String formatLocalDate(long tsMs, ZoneId zone) {
        ZoneId z = (zone != null) ? zone : ZoneId.of("UTC");
        return Instant.ofEpochMilli(tsMs).atZone(z).toLocalDate().format(ISO_DATE);
    }
}
