package com.geely.drivemem.car;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import com.geely.drivemem.util.DbMerge;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Generates immutable UUID record identifiers and backfills pre-v41 rows
 * deterministically so backups, merges, and DriveSync v1 share stable keys.
 */
public final class SyncUids {
    private SyncUids() {}

    /** Returns a new random UUID string for newly created records. */
    public static String newUid() {
        return UUID.randomUUID().toString();
    }

    /** Returns a deterministic UUID for legacy pre-v41 rows from immutable identity fields. */
    public static String deterministicUid(String collection, long primaryTsMs, long rowId) {
        String key = collection + ":" + primaryTsMs + ":" + rowId;
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
    }

    /** Backfills missing uid/updated_ms columns on pre-v41 Android SQLite tables idempotently. */
    public static void backfillMissingUids(SQLiteDatabase db) {
        if (db == null) {
            return;
        }
        backfillTable(db, "trip", SyncJournal.COL_TRIP, "start_ms",
            "COALESCE(end_ms, start_ms)");
        backfillTable(db, "charge_session", SyncJournal.COL_CHARGE_SESSION, "start_ms",
            "COALESCE(end_ms, start_ms)");
        backfillTable(db, "valet_session", SyncJournal.COL_VALET_SESSION, "start_ms",
            "COALESCE(end_ms, start_ms)");
        backfillTable(db, "trip_edit", SyncJournal.COL_TRIP_EDIT, "start_ms", "created_ms");
        backfillTable(db, "battery_health_reading", SyncJournal.COL_HEALTH_READING, "ts_ms",
            "ts_ms");
        backfillTable(db, "aux_12v_reading", SyncJournal.COL_HEALTH_READING + "_aux", "ts_ms",
            "ts_ms");
        db.execSQL("UPDATE diary_event SET updated_ms = ts_ms WHERE updated_ms IS NULL");
        db.execSQL("UPDATE daily_stat SET updated_ms = 0 WHERE updated_ms IS NULL");
    }

    private static void backfillTable(SQLiteDatabase db, String table, String collection,
                                      String tsCol, String updatedExpr) {
        List<long[]> rows = new ArrayList<>();
        try (Cursor c = db.rawQuery(
                "SELECT id, " + tsCol + ", " + updatedExpr + " FROM " + table
                    + " WHERE uid IS NULL OR updated_ms IS NULL",
                null)) {
            while (c.moveToNext()) {
                long id = c.getLong(0);
                long ts = c.isNull(1) ? 0L : c.getLong(1);
                long upd = c.isNull(2) ? ts : c.getLong(2);
                rows.add(new long[]{id, ts, upd});
            }
        }
        ContentValues cv = new ContentValues();
        for (long[] r : rows) {
            cv.clear();
            cv.put("uid", deterministicUid(collection, r[1], r[0]));
            cv.put("updated_ms", r[2]);
            db.update(table, cv, "id = ?", new String[]{String.valueOf(r[0])});
        }
    }

    /** Backfills a single table using {@link DbMerge.Sql} (for pure-JVM SQLite unit tests). */
    public static int backfillViaSql(DbMerge.Sql sql, String table, String collection,
                                     String tsCol) throws Exception {
        long maxId = sql.queryLong("SELECT COALESCE(MAX(id), 0) FROM " + table);
        int updated = 0;
        for (long id = 1; id <= maxId; id++) {
            long needs = sql.queryLong(
                "SELECT COUNT(*) FROM " + table + " WHERE id = ? AND uid IS NULL", id);
            if (needs <= 0) {
                continue;
            }
            long ts = sql.queryLong(
                "SELECT COALESCE(" + tsCol + ", 0) FROM " + table + " WHERE id = ?", id);
            String uid = deterministicUid(collection, ts, id);
            sql.exec("UPDATE " + table + " SET uid = ?, updated_ms = COALESCE(updated_ms, ?) WHERE id = ?",
                uid, ts, id);
            updated++;
        }
        return updated;
    }
}
