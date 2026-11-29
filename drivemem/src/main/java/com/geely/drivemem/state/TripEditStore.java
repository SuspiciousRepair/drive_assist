package com.geely.drivemem.state;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.geely.drivemem.car.CarActor;
import com.geely.drivemem.car.CarDb;
import com.geely.drivemem.car.EntityBus;
import com.geely.drivemem.car.SyncJournal;
import com.geely.drivemem.car.SyncUids;
import com.geely.drivemem.sensors.DailyStatsProvider;
import com.geely.drivemem.sensors.TripEdits;

import java.util.ArrayList;
import java.util.List;

/** Saves and undoes the hand-made joins and splits of trips (issue #210)
 * in {@code trip_edit}. The trip rows are never touched, so every undo
 * gives back exactly what was recorded. The rules live in TripEdits. */
public final class TripEditStore {
    private static final String TAG = "DriveMem";

    /** EntityBus key published after every change. */
    public static final String CHANGED = "trip_edit.changed";

    private TripEditStore() {}

    /** Joins every trip from the one that starts at firstStartMs to the one
     * that ends at lastEndMs, with all that lies between. A join it overlaps
     * is folded into the new one. */
    public static void join(Context ctx, long firstStartMs, long lastEndMs, Runnable onDone) {
        TripSession.onUserEdit(ctx);   // an edit ends a trip waiting in its Park grace
        Context app = ctx.getApplicationContext();
        CarDb.get(app).writeTx(db -> {
            List<TripEdits.Join> old = new ArrayList<>();
            try (Cursor c = db.rawQuery("SELECT id, start_ms, end_ms FROM trip_edit WHERE kind = ?",
                    new String[]{TripEdits.KIND_JOIN})) {
                while (c.moveToNext()) {
                    old.add(new TripEdits.Join(c.getLong(0), c.getLong(1), c.getLong(2)));
                }
            }
            long[] w = TripEdits.joinWindow(firstStartMs, lastEndMs, old);
            long now = System.currentTimeMillis();
            List<String> deletedUids = collectUids(db,
                "kind = ? AND start_ms >= ? AND end_ms <= ?",
                new String[]{TripEdits.KIND_JOIN, String.valueOf(w[0]), String.valueOf(w[1])});
            db.delete("trip_edit", "kind = ? AND start_ms >= ? AND end_ms <= ?",
                new String[]{TripEdits.KIND_JOIN, String.valueOf(w[0]), String.valueOf(w[1])});
            for (String delUid : deletedUids) {
                SyncJournal.recordDelete(db, SyncJournal.COL_TRIP_EDIT, delUid, now);
            }
            String uid = SyncUids.newUid();
            ContentValues v = new ContentValues();
            v.put("uid", uid);
            v.put("updated_ms", now);
            v.put("kind", TripEdits.KIND_JOIN);
            v.put("start_ms", w[0]);
            v.put("end_ms", w[1]);
            v.put("created_ms", now);
            db.insert("trip_edit", null, v);
            SyncJournal.recordUpsert(db, SyncJournal.COL_TRIP_EDIT, uid, now);
            SyncJournal.markTimestampDirty(db, w[0], now);
            changed(onDone);
        });
    }

    /** Splits recorded trip tripId at a shift to P: the first part ends
     * at aMs (into P), the next starts at bMs (out of P). A cut that is not
     * inside the trip is not saved. */
    public static void cut(Context ctx, long tripId, long aMs, long bMs, Runnable onDone) {
        TripSession.onUserEdit(ctx);   // an edit ends a trip waiting in its Park grace
        Context app = ctx.getApplicationContext();
        CarDb.get(app).writeTx(db -> {
            long[] trip = tripSpan(db, tripId);
            if (trip == null || Math.min(aMs, bMs) <= trip[0]
                    || Math.max(aMs, bMs) >= trip[1]) {
                Log.w(TAG, "trip edit: cut outside trip " + tripId);
                changed(onDone);
                return;
            }
            long now = System.currentTimeMillis();
            String uid = SyncUids.newUid();
            ContentValues v = new ContentValues();
            v.put("uid", uid);
            v.put("updated_ms", now);
            v.put("kind", TripEdits.KIND_CUT);
            v.put("trip_id", tripId);
            v.put("start_ms", Math.min(aMs, bMs));
            v.put("end_ms", Math.max(aMs, bMs));
            v.put("created_ms", now);
            db.insert("trip_edit", null, v);
            SyncJournal.recordUpsert(db, SyncJournal.COL_TRIP_EDIT, uid, now);
            SyncJournal.markTimestampDirty(db, trip[0], now);
            changed(onDone);
        });
    }

    /** Undo join: the trips show one by one again. */
    public static void undoJoin(Context ctx, long joinId, Runnable onDone) {
        TripSession.onUserEdit(ctx);   // an edit ends a trip waiting in its Park grace
        delete(ctx, "id = ? AND kind = '" + TripEdits.KIND_JOIN + "'", String.valueOf(joinId), onDone);
    }

    /** Undo split: every split of recorded trip tripId goes, so it shows
     * whole again. A join that started or ended at one of its cuts (a part
     * joined with the next trip) goes too: it would no longer match whole
     * trips, stay unseen, and come back on the next split. */
    public static void undoCuts(Context ctx, long tripId, Runnable onDone) {
        TripSession.onUserEdit(ctx);   // an edit ends a trip waiting in its Park grace
        Context app = ctx.getApplicationContext();
        CarDb.get(app).writeTx(db -> {
            long now = System.currentTimeMillis();
            long[] trip = tripSpan(db, tripId);
            List<String> cutUids = collectUids(db, "trip_id = ? AND kind = ?",
                new String[]{String.valueOf(tripId), TripEdits.KIND_CUT});
            db.delete("trip_edit", "trip_id = ? AND kind = ?",
                new String[]{String.valueOf(tripId), TripEdits.KIND_CUT});
            for (String u : cutUids) {
                SyncJournal.recordDelete(db, SyncJournal.COL_TRIP_EDIT, u, now);
            }
            if (trip != null) {
                String a = String.valueOf(trip[0]);
                String b = String.valueOf(trip[1]);
                String joinWhere = "kind = ? AND ((start_ms > ? AND start_ms < ?) "
                    + "OR (end_ms > ? AND end_ms < ?))";
                String[] joinArgs = new String[]{TripEdits.KIND_JOIN, a, b, a, b};
                for (String u : collectUids(db, joinWhere, joinArgs)) {
                    SyncJournal.recordDelete(db, SyncJournal.COL_TRIP_EDIT, u, now);
                }
                db.delete("trip_edit", joinWhere, joinArgs);
                SyncJournal.markTimestampDirty(db, trip[0], now);
            }
            changed(onDone);
        });
    }

    /** {start, end} ms of a finished recorded trip, or null. */
    private static long[] tripSpan(SQLiteDatabase db, long tripId) {
        try (Cursor c = db.rawQuery("SELECT start_ms, end_ms FROM trip WHERE id = ? AND end_ms IS NOT NULL",
                new String[]{String.valueOf(tripId)})) {
            return c.moveToFirst() ? new long[]{c.getLong(0), c.getLong(1)} : null;
        }
    }

    private static void delete(Context ctx, String where, String arg, Runnable onDone) {
        Context app = ctx.getApplicationContext();
        CarDb.get(app).writeTx(db -> {
            long now = System.currentTimeMillis();
            String[] args = new String[]{arg};
            List<String> uids = collectUids(db, where, args);
            db.delete("trip_edit", where, args);
            for (String u : uids) {
                SyncJournal.recordDelete(db, SyncJournal.COL_TRIP_EDIT, u, now);
            }
            changed(onDone);
        });
    }

    private static List<String> collectUids(SQLiteDatabase db, String where, String[] args) {
        List<String> out = new ArrayList<>();
        try (Cursor c = db.rawQuery(
                "SELECT uid FROM trip_edit WHERE uid IS NOT NULL AND (" + where + ")", args)) {
            while (c.moveToNext()) {
                out.add(c.getString(0));
            }
        } catch (Throwable ignored) {
            // ignore
        }
        return out;
    }

    /** A past day's sessions are kept in memory as frozen history; an edit
     * changes them, so they are dropped before the screens hear of it. */
    private static void changed(Runnable onDone) {
        DailyStatsProvider.forgetDays();
        EntityBus.publish(CHANGED, CarActor.Reading.ok(System.currentTimeMillis()));
        if (onDone != null) new Handler(Looper.getMainLooper()).post(onDone);
    }
}
