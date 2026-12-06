package com.geely.drivemem.sensors;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;

import com.geely.drivemem.car.CarAccess;
import com.geely.drivemem.car.CarDb;
import com.geely.drivemem.car.EntityBus;
import com.geely.drivemem.state.CarDiary;
import com.geely.drivemem.util.AppExecutors;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;

/** SQLite persistence, bounded retention, Car Diary linking, and on-device learner
 * lifecycle for the {@code sensor_event} table.
 *
 * Replaces the 3-item / 24h SharedPreferences PendingJolt buffer with a durable,
 * reviewable event inbox backed up and restored via {@code DbMerge}. */
public final class SensorEventStore {
    private SensorEventStore() {}

    /** EntityBus key emitted whenever sensor_event rows are inserted, labeled, linked, or deleted. */
    public static final String EVENT_CHANGED = "sensor_event.changed";

    /** Max unlabeled, unlinked rows kept (newest wins). Labeled & Diary-linked rows are preserved. */
    public static final int MAX_UNLABELED_EVENTS = 100;
    /** Age ceiling for unlabeled, unlinked rows (30 days). */
    public static final long UNLABELED_RETENTION_MS = 30L * 86_400_000L;
    /** Safety ceiling for labeled training rows (newest kept). */
    public static final int MAX_LABELED_EVENTS = 1000;
    /** Deduplication window for consecutive bursts from the same bump/stop. */
    public static final long COOLDOWN_MS = 15_000L;

    static final String COLUMNS =
        "id, uuid, ts_ms, source, predicted_label, predicted_conf, direction, "
      + "user_label, reviewed, diary_entry_id, sensitivity, speed_kmh, odo_km, lat, lon, "
      + "peak_z_g, peak_x_g, peak_y_g, mean_x_g, mean_y_g, rms_z_g, "
      + "peak_jerk_x_gs, peak_jerk_z_gs, pulse_samples, brake_pedal, can_dv_dt, drive_kw, "
      + "cruise, waveform, clip_name, updated_ms";

    public static final String SELECT_RECENT_SQL =
        "SELECT " + COLUMNS + " FROM sensor_event ORDER BY ts_ms DESC, id DESC LIMIT ?";

    public static final String SELECT_LABELED_SQL =
        "SELECT " + COLUMNS + " FROM sensor_event "
      + "WHERE user_label IS NOT NULL ORDER BY ts_ms DESC, id DESC LIMIT " + MAX_LABELED_EVENTS;

    public static final String COUNT_ATTENTION_SQL =
        "SELECT COUNT(*) FROM sensor_event "
      + "WHERE reviewed = 0 AND user_label IS NULL AND diary_entry_id IS NULL "
      + "AND predicted_label IN ('POSSIBLE_IMPACT','SUDDEN_JOLT','SHARP_BUMP','CURB_SCRAPE','EMERGENCY_BRAKE')";

    public static final String PRUNE_UNLABELED_AGE_SQL =
        "DELETE FROM sensor_event "
      + "WHERE user_label IS NULL AND diary_entry_id IS NULL AND ts_ms < ?";

    public static final String PRUNE_UNLABELED_CAP_SQL =
        "DELETE FROM sensor_event WHERE id IN ("
      + "  SELECT id FROM sensor_event "
      + "  WHERE user_label IS NULL AND diary_entry_id IS NULL "
      + "  ORDER BY ts_ms DESC, id DESC LIMIT -1 OFFSET ?)";

    public static final String UNLINK_DIARY_ENTRY_SQL =
        "UPDATE sensor_event SET diary_entry_id = NULL, updated_ms = ? WHERE diary_entry_id = ?";

    private static final Executor IO = AppExecutors.newSerialExecutor(AppExecutors.io());
    private static volatile EventLearner cachedLearner = EventLearner.EMPTY;
    private static volatile boolean loaded;

    /** Latest in-memory on-device learner snapshot (zero I/O; safe on sensor thread). */
    public static EventLearner learner() {
        return cachedLearner;
    }

    /** Test hook to inject a deterministic learner snapshot. */
    static void setLearnerForTest(EventLearner l) {
        cachedLearner = l != null ? l : EventLearner.EMPTY;
    }

    /** Idempotent startup bootstrap: migrates any legacy PendingJolts once and loads
     * the on-device learner from labeled rows off the UI thread. */
    public static void ensureLoaded(Context ctx) {
        if (ctx == null || loaded) {
            return;
        }
        loaded = true;
        final Context app = ctx.getApplicationContext();
        IO.execute(() -> {
            migrateLegacyPendingJolts(app);
            reloadLearnerSync(app);
        });
    }

    /** Reloads the in-memory learner snapshot from CarDb off the UI thread. */
    public static void reloadLearnerAsync(Context ctx) {
        if (ctx == null) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        IO.execute(() -> reloadLearnerSync(app));
    }

    private static void reloadLearnerSync(Context app) {
        try {
            List<SensorEvent> labeled = readLabeled(app);
            cachedLearner = EventLearner.fromEvents(labeled);
        } catch (Throwable t) {
            Log.w(CarAccess.TAG, "sensor_event learner reload failed: " + t);
        }
    }

    /** One-time lossless migration from legacy diary_pending_jolts SharedPreferences into sensor_event. */
    private static void migrateLegacyPendingJolts(Context app) {
        try {
            List<CarDiary.PendingJolt> legacy = CarDiary.drainLegacyPendingJoltsForMigration(app);
            if (legacy == null || legacy.isEmpty()) {
                return;
            }
            long now = System.currentTimeMillis();
            CarDb.get(app).writeTx(db -> {
                for (CarDiary.PendingJolt j : legacy) {
                    SensorEvent.Features feat = new SensorEvent.Features(
                        j.peakZG, j.peakXG, j.peakYG, 0f, 0f, j.rmsZG, 0f, j.peakJerkZGs,
                        0, null, null, null, j.speedKmh);
                    SensorEvent.PredictedLabel pred = "bump".equals(j.direction)
                        ? SensorEvent.PredictedLabel.SHARP_BUMP
                        : SensorEvent.PredictedLabel.SUDDEN_JOLT;
                    SensorEvent ev = new SensorEvent(0L, j.id, j.tsMs, SensorEvent.SOURCE_IMU,
                        pred, null, j.direction, null, false, null, null,
                        j.odoKm, j.lat, j.lon, null, feat, null, null, now);
                    insertRow(db, ev);
                }
            }, () -> {
                publishChanged();
                CarDiary.notifyChanged();
            });
        } catch (Throwable t) {
            Log.w(CarAccess.TAG, "sensor_event legacy migration failed: " + t);
        }
    }

    /** Persists a newly captured sensor/dashcam event asynchronously with burst
     * deduplication and bounded retention pruning. */
    public static void record(Context ctx, SensorEvent event) {
        if (ctx == null || event == null) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        final String uuid = (event.uuid != null && !event.uuid.isEmpty())
            ? event.uuid : UUID.randomUUID().toString();
        final long now = System.currentTimeMillis();
        final SensorEvent toSave = new SensorEvent(
            0L, uuid, event.tsMs, event.source,
            event.predictedLabel, event.predictedConf, event.direction,
            event.userLabel, event.reviewed, event.diaryEntryId, event.sensitivity,
            event.odoKm, event.lat, event.lon, event.cruise,
            event.features, event.waveform, event.clipName, now);

        CarDb.get(app).writeTx(db -> {
            // Within COOLDOWN_MS, coalesce bursts of the same event unless the
            // earlier row is already labeled/linked, keeping the stronger peak G.
            long winLo = toSave.tsMs - COOLDOWN_MS;
            long winHi = toSave.tsMs + COOLDOWN_MS;
            long replaceId = -1L;
            try (Cursor c = db.rawQuery(
                    "SELECT id, peak_z_g, peak_x_g, peak_y_g, predicted_label "
                    + "FROM sensor_event "
                    + "WHERE ts_ms BETWEEN ? AND ? AND user_label IS NULL AND diary_entry_id IS NULL "
                    + "ORDER BY ts_ms DESC LIMIT 1",
                    new String[]{String.valueOf(winLo), String.valueOf(winHi)})) {
                if (c.moveToFirst()) {
                    long existingId = c.getLong(0);
                    float ez = c.isNull(1) ? 0f : Math.abs(c.getFloat(1));
                    float ex = c.isNull(2) ? 0f : Math.abs(c.getFloat(2));
                    float ey = c.isNull(3) ? 0f : Math.abs(c.getFloat(3));
                    float existingMax = Math.max(ez, Math.max(ex, ey));
                    String existingPred = c.getString(4);
                    boolean upgradeEsc = SensorEvent.SOURCE_ESC_BRAKE.equals(toSave.source)
                        && !SensorEvent.PredictedLabel.EMERGENCY_BRAKE.name().equals(existingPred);
                    if (toSave.maxG() <= existingMax && !upgradeEsc) {
                        return;
                    }
                    replaceId = existingId;
                }
            }
            if (replaceId > 0L) {
                db.delete("sensor_event", "id = ?", new String[]{String.valueOf(replaceId)});
            }
            insertRow(db, toSave);
            pruneLocked(db, toSave.tsMs);
        }, () -> {
            publishChanged();
            CarDiary.notifyChanged();
        });
    }

    /** Sets the driver's 1-tap ground-truth label, updates the on-device learner,
     * and appends the full feature vector to {@link JoltFeedback}. */
    public static void setUserLabel(Context ctx, long eventId, SensorEvent.UserLabel label, Runnable onDone) {
        if (ctx == null || eventId <= 0L || label == null) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        final long now = System.currentTimeMillis();
        CarDb.get(app).writeTx(db -> {
            ContentValues v = new ContentValues();
            v.put("user_label", label.name());
            v.put("reviewed", 1);
            v.put("updated_ms", now);
            db.update("sensor_event", v, "id = ?", new String[]{String.valueOf(eventId)});
        }, () -> {
            IO.execute(() -> {
                SensorEvent updated = findById(app, eventId);
                if (updated != null) {
                    JoltFeedback.recordEvent(app, updated, JoltFeedback.VERDICT_LABELED);
                }
                reloadLearnerSync(app);
                publishChanged();
                CarDiary.notifyChanged();
                if (onDone != null) {
                    onDone.run();
                }
            });
        });
    }

    /** Marks an event reviewed without forcing a ground-truth label or deleting it. */
    public static void markReviewed(Context ctx, long eventId, Runnable onDone) {
        if (ctx == null || eventId <= 0L) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        final long now = System.currentTimeMillis();
        CarDb.get(app).writeTx(db -> {
            ContentValues v = new ContentValues();
            v.put("reviewed", 1);
            v.put("updated_ms", now);
            db.update("sensor_event", v, "id = ?", new String[]{String.valueOf(eventId)});
        }, () -> {
            publishChanged();
            CarDiary.notifyChanged();
            if (onDone != null) {
                onDone.run();
            }
        });
    }

    /** Links a sensor_event to a newly created Car Diary entry (and optionally records
     * a fallback ground-truth label if the event was not labeled yet). */
    public static void linkDiaryEntry(Context ctx, long eventId, long diaryEntryId,
                                      String clipName, SensorEvent.UserLabel fallbackLabel,
                                      Runnable onDone) {
        if (ctx == null || eventId <= 0L || diaryEntryId <= 0L) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        final long now = System.currentTimeMillis();
        CarDb.get(app).writeTx(db -> {
            String existingLabel = null;
            try (Cursor c = db.rawQuery(
                    "SELECT user_label FROM sensor_event WHERE id = ?",
                    new String[]{String.valueOf(eventId)})) {
                if (c.moveToFirst() && !c.isNull(0)) {
                    existingLabel = c.getString(0);
                }
            }
            ContentValues v = new ContentValues();
            v.put("diary_entry_id", diaryEntryId);
            v.put("reviewed", 1);
            if (clipName != null && !clipName.trim().isEmpty()) {
                v.put("clip_name", clipName.trim());
            }
            if (existingLabel == null && fallbackLabel != null) {
                v.put("user_label", fallbackLabel.name());
            }
            v.put("updated_ms", now);
            db.update("sensor_event", v, "id = ?", new String[]{String.valueOf(eventId)});
        }, () -> {
            IO.execute(() -> {
                SensorEvent updated = findById(app, eventId);
                if (updated != null) {
                    JoltFeedback.recordEvent(app, updated, JoltFeedback.VERDICT_IMPORTED);
                }
                reloadLearnerSync(app);
                publishChanged();
                CarDiary.notifyChanged();
                if (onDone != null) {
                    onDone.run();
                }
            });
        });
    }

    /** Updates clip_name on a linked sensor_event once delayed clip trimming finishes. */
    public static void updateClipNameForDiaryEntry(SQLiteDatabase db, long diaryEntryId, String clipName) {
        if (db == null || diaryEntryId <= 0L || clipName == null || clipName.isEmpty()) {
            return;
        }
        ContentValues v = new ContentValues();
        v.put("clip_name", clipName);
        v.put("updated_ms", System.currentTimeMillis());
        db.update("sensor_event", v, "diary_entry_id = ?", new String[]{String.valueOf(diaryEntryId)});
    }

    /** Clears diary_entry_id on any sensor_event pointing to a deleted Diary entry.
     * Must be called inside CarDb's write transaction. */
    public static void unlinkDiaryEntry(SQLiteDatabase db, long diaryEntryId) {
        if (db == null || diaryEntryId <= 0L) {
            return;
        }
        db.execSQL(UNLINK_DIARY_ENTRY_SQL, new Object[]{System.currentTimeMillis(), diaryEntryId});
    }

    /** Permanently deletes one sensor event and refreshes the learner if needed. */
    public static void delete(Context ctx, long eventId, Runnable onDone) {
        if (ctx == null || eventId <= 0L) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        CarDb.get(app).writeTx(db -> db.delete(
            "sensor_event", "id = ?", new String[]{String.valueOf(eventId)}), () -> {
            IO.execute(() -> {
                reloadLearnerSync(app);
                publishChanged();
                CarDiary.notifyChanged();
                if (onDone != null) {
                    onDone.run();
                }
            });
        });
    }

    /** Reads the newest {@code limit} sensor events (off the UI thread). */
    public static List<SensorEvent> readRecent(Context ctx, int limit) {
        List<SensorEvent> out = new ArrayList<>();
        if (ctx == null) {
            return out;
        }
        int cap = Math.max(1, limit);
        try (Cursor c = CarDb.get(ctx).db().rawQuery(
                SELECT_RECENT_SQL, new String[]{String.valueOf(cap)})) {
            while (c.moveToNext()) {
                out.add(readRow(c));
            }
        } catch (Throwable t) {
            Log.w(CarAccess.TAG, "sensor_event readRecent failed: " + t);
        }
        return out;
    }

    /** Reads all driver-labeled sensor events for on-device learner training. */
    public static List<SensorEvent> readLabeled(Context ctx) {
        List<SensorEvent> out = new ArrayList<>();
        if (ctx == null) {
            return out;
        }
        try (Cursor c = CarDb.get(ctx).db().rawQuery(SELECT_LABELED_SQL, null)) {
            while (c.moveToNext()) {
                out.add(readRow(c));
            }
        } catch (Throwable t) {
            Log.w(CarAccess.TAG, "sensor_event readLabeled failed: " + t);
        }
        return out;
    }

    /** Reads one sensor event by row id, or null if not found. */
    public static SensorEvent findById(Context ctx, long id) {
        if (ctx == null || id <= 0L) {
            return null;
        }
        try (Cursor c = CarDb.get(ctx).db().rawQuery(
                "SELECT " + COLUMNS + " FROM sensor_event WHERE id = ? LIMIT 1",
                new String[]{String.valueOf(id)})) {
            return c.moveToFirst() ? readRow(c) : null;
        } catch (Throwable t) {
            Log.w(CarAccess.TAG, "sensor_event findById failed: " + t);
            return null;
        }
    }

    /** Fast count of unreviewed, attention-worthy events for the Diary attention badge. */
    public static int countAttention(Context ctx) {
        if (ctx == null) {
            return 0;
        }
        try (Cursor c = CarDb.get(ctx).db().rawQuery(COUNT_ATTENTION_SQL, null)) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static void insertRow(SQLiteDatabase db, SensorEvent ev) {
        ContentValues v = new ContentValues();
        v.put("uuid", ev.uuid);
        v.put("ts_ms", ev.tsMs);
        v.put("source", ev.source);
        v.put("predicted_label", ev.predictedLabel.name());
        if (ev.predictedConf != null) {
            v.put("predicted_conf", ev.predictedConf);
        }
        if (ev.direction != null) {
            v.put("direction", ev.direction);
        }
        if (ev.userLabel != null) {
            v.put("user_label", ev.userLabel.name());
        }
        v.put("reviewed", ev.reviewed ? 1 : 0);
        if (ev.diaryEntryId != null) {
            v.put("diary_entry_id", ev.diaryEntryId);
        }
        if (ev.sensitivity != null) {
            v.put("sensitivity", ev.sensitivity);
        }
        SensorEvent.Features f = ev.features;
        if (f.speedKmh != null) {
            v.put("speed_kmh", f.speedKmh);
        }
        if (ev.odoKm != null && ev.odoKm > 0.0) {
            v.put("odo_km", ev.odoKm);
        }
        if (ev.lat != null) {
            v.put("lat", ev.lat);
        }
        if (ev.lon != null) {
            v.put("lon", ev.lon);
        }
        v.put("peak_z_g", f.peakZG);
        v.put("peak_x_g", f.peakXG);
        v.put("peak_y_g", f.peakYG);
        v.put("mean_x_g", f.meanXG);
        v.put("mean_y_g", f.meanYG);
        v.put("rms_z_g", f.rmsZG);
        v.put("peak_jerk_x_gs", f.peakJerkXGs);
        v.put("peak_jerk_z_gs", f.peakJerkZGs);
        v.put("pulse_samples", f.pulseSamples);
        if (f.brakePedal != null) {
            v.put("brake_pedal", f.brakePedal);
        }
        if (f.canDvDt != null) {
            v.put("can_dv_dt", f.canDvDt);
        }
        if (f.driveKw != null) {
            v.put("drive_kw", f.driveKw);
        }
        if (ev.cruise != null) {
            v.put("cruise", ev.cruise);
        }
        if (ev.waveform != null && !ev.waveform.isEmpty()) {
            v.put("waveform", ev.waveform);
        }
        if (ev.clipName != null && !ev.clipName.isEmpty()) {
            v.put("clip_name", ev.clipName);
        }
        v.put("updated_ms", ev.updatedMs);
        db.insertWithOnConflict("sensor_event", null, v, SQLiteDatabase.CONFLICT_IGNORE);
    }

    private static void pruneLocked(SQLiteDatabase db, long nowMs) {
        long cutoff = Math.max(0L, nowMs - UNLABELED_RETENTION_MS);
        db.execSQL(PRUNE_UNLABELED_AGE_SQL, new Object[]{cutoff});
        db.execSQL(PRUNE_UNLABELED_CAP_SQL, new Object[]{MAX_UNLABELED_EVENTS});
    }

    private static SensorEvent readRow(Cursor c) {
        SensorEvent.Features f = new SensorEvent.Features(
            c.isNull(15) ? 0f : c.getFloat(15),
            c.isNull(16) ? 0f : c.getFloat(16),
            c.isNull(17) ? 0f : c.getFloat(17),
            c.isNull(18) ? 0f : c.getFloat(18),
            c.isNull(19) ? 0f : c.getFloat(19),
            c.isNull(20) ? 0f : c.getFloat(20),
            c.isNull(21) ? 0f : c.getFloat(21),
            c.isNull(22) ? 0f : c.getFloat(22),
            c.isNull(23) ? 0 : c.getInt(23),
            c.isNull(24) ? null : c.getInt(24),
            c.isNull(25) ? null : c.getFloat(25),
            c.isNull(26) ? null : c.getFloat(26),
            c.isNull(11) ? null : c.getFloat(11)
        );
        return new SensorEvent(
            c.getLong(0),
            c.getString(1),
            c.getLong(2),
            c.getString(3),
            SensorEvent.PredictedLabel.fromName(c.getString(4)),
            c.isNull(5) ? null : c.getFloat(5),
            c.getString(6),
            SensorEvent.UserLabel.fromName(c.getString(7)),
            !c.isNull(8) && c.getInt(8) != 0,
            c.isNull(9) ? null : c.getLong(9),
            c.getString(10),
            c.isNull(12) ? null : c.getDouble(12),
            c.isNull(13) ? null : c.getDouble(13),
            c.isNull(14) ? null : c.getDouble(14),
            c.isNull(27) ? null : c.getInt(27),
            f,
            c.getString(28),
            c.getString(29),
            c.getLong(30)
        );
    }

    private static void publishChanged() {
        EntityBus.publish(EVENT_CHANGED,
            com.geely.drivemem.car.CarActor.Reading.ok(System.currentTimeMillis()));
    }
}
