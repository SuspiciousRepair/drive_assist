package com.geely.drivemem.state;

import com.geely.drivemem.car.CarAccess;
import com.geely.drivemem.car.CarActor;
import com.geely.drivemem.car.CarDb;
import com.geely.drivemem.car.EntityBus;
import com.geely.drivemem.car.SyncJournal;
import com.geely.drivemem.car.SyncUids;
import com.geely.drivemem.car.Telemetry;
import com.geely.drivemem.car.TelemetryTick;
import com.geely.drivemem.sensors.AltitudeGate;
import com.geely.drivemem.sensors.DrivingConsumption;
import com.geely.drivemem.sensors.EnergyIntegrator;
import com.geely.drivemem.sensors.ObdHub;
import com.geely.drivemem.sensors.EnergySource;
import com.geely.drivemem.sensors.LocationHub;
import com.geely.drivemem.util.Modes;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences; // pii: allow (17-char identifier, not a VIN)
import android.database.Cursor;
import android.util.Log;

import java.util.Locale;
import java.util.Map;

/** Records each driving trip (park to park). Bounded by gear changes,
 * accumulates telemetry in memory, writes one row at trip end. Stores only
 * sample ID pointers; telemetry data is joined from telemetry_sample at
 * read time. Includes ascent/descent meters from GPS altitude (filtered for noise).
 * Implements a 75-second park debounce grace period and 100m / 45s qualification filter
 * to avoid micro-trip fragmentation.
 *
 * A trip that qualifies is saved at the shift to Park, not at the end of the
 * grace, so it can be opened and edited at once (owner, 2026-11-29). It then
 * "waits" for the grace: driving again inside it takes the saved row back
 * and the trip goes on; a user edit (onUserEdit) or the end of the grace
 * makes the saved row final. */
public final class TripSession {
    static final String TAG = CarAccess.TAG;

    // GPS altitude is noisy (vertical fix accuracy is typically worse than
    // horizontal) — deltas smaller than this are treated as jitter, not
    // real elevation change, so a stationary-ish GPS wobble doesn't
    // inflate both ascent and descent over a long drive. A rough estimate,
    // not a precise one; said plainly rather than pretending otherwise.
    public static final double ALTITUDE_NOISE_M = 3.0;

    /** Hub key: the open trip as a {@link LiveTrip} ({@link LiveTrip#NONE}
     * when no trip is open). Updated on the hub thread on every
     * telemetry.tick; the home card reads it instead of car.db. */
    public static final String LIVE_KEY = "trip.live";

    public static final long PARK_GRACE_PERIOD_MS = 75_000L;
    /** Hub key published when a trip row is saved or taken back. */
    public static final String CHANGED = "trip.changed";
    public static final double MIN_TRIP_DISTANCE_KM = 0.1;
    public static final long MIN_TRIP_DRIVE_DURATION_MS = 45_000L;

    // Rule: persist open trip identity to SharedPreferences on start; recover from telemetry_sample on boot.
    // Invariant: in-progress trip data survives process restarts mid-drive (e.g. app updates).
    // See docs/incidents.md#2026-09-12-trip-restart-loss
    private static final String PREFS = "drivemem";
    private static final String PREF_OPEN_START_MS = "trip_open_start_ms";
    private static final String PREF_OPEN_START_SAMPLE_ID = "trip_open_start_sample_id";
    private static final String PREF_OPEN_START_ODO_KM = "trip_open_start_odo_km";
    private static final String PREF_OPEN_START_SOC = "trip_open_start_soc";
    // The open trip's split (EnergyIntegrator.splitState), saved every tick
    // with the trip start it belongs to and when it was saved.
    private static final String PREF_OPEN_SPLIT = "trip_open_split";
    private static final String PREF_OPEN_SPLIT_START_MS = "trip_open_split_start_ms";
    private static final String PREF_OPEN_SPLIT_SAVED_MS = "trip_open_split_saved_ms";

    private static volatile boolean subscribed = false;

    /** Subscribes to gear and telemetry changes to track trips; idempotent. */
    public static synchronized void ensureSubscribed(Context ctx) {
        if (subscribed) return;
        subscribed = true;
        Context app = ctx.getApplicationContext();
        EnergyIntegrator.ensureSubscribed(app);
        recoverOpenTrip(app);
        EntityBus.subscribe("car.gear", (key, reading) -> {
            if (reading.status == CarActor.Reading.Status.OK && reading.value instanceof Integer) {
                onGear(app, (Integer) reading.value);
            }
        });
        EntityBus.subscribe("telemetry.tick", (key, reading) -> {
            TelemetryTick tick = TelemetryTick.fromReading(reading);
            if (tick != null) {
                onTelemetryTick(app, tick);
            }
        });
        // The route (RoutePoints): published only when the car moved to
        // another ~5 m cell, so a parked car costs nothing here.
        EntityBus.subscribe(LocationHub.FIX, (key, reading) -> {
            if (tripActive && !wasParked && reading.status == CarActor.Reading.Status.OK
                    && reading.value instanceof LocationHub.Fix) {
                RoutePoints.onFix(app, (LocationHub.Fix) reading.value, System.currentTimeMillis());
            }
        });
    }

    // Only ever touched from CarActor's own thread — both car.gear and
    // telemetry.tick are delivered there, one at a time, same discipline
    // ChargeSession's fields already rely on.
    private static boolean wasParked = true; // matches CarState's own default guess
    private static volatile boolean tripActive = false;
    private static volatile long startMs = 0;
    private static volatile long startSampleId = -1;
    private static volatile double startOdoKm = -1;
    private static volatile int startSoc = -1;
    // Centralized no-OBD fallback state. This is deliberately a start-to-now
    // net-energy estimate, never an invented instantaneous power reading.
    private static volatile double startSocRaw = Double.NaN;
    private static volatile double currentSocRaw = Double.NaN;
    private static volatile Double lastAltitude = null;
    // The odometer (km) when lastAltitude was taken; NaN when unknown.
    private static volatile double lastAltitudeOdoKm = Double.NaN;
    private static volatile double ascentM = 0;
    private static volatile double descentM = 0;
    private static volatile double maxSpeedKmh = -1;
    private static volatile double tempSum = 0;
    private static volatile int tempCount = 0;

    private static volatile long currentDriveSegmentStartMs = 0;
    private static volatile long drivingDurationMs = 0;
    private static final java.util.concurrent.atomic.AtomicReference<Runnable> parkGraceRunnable =
        new java.util.concurrent.atomic.AtomicReference<>();
    // The trip saved at the shift to Park, during the grace. Null when no
    // trip waits. rowId and uid are set by the DB writer once the row is in.
    static final class Waiting {
        volatile long rowId = -1;
        volatile String uid = null;
    }
    private static final java.util.concurrent.atomic.AtomicReference<Waiting> waiting =
        new java.util.concurrent.atomic.AtomicReference<>();
    // Driving energy of the open trip, fed one telemetry.tick at a time --
    // the same rows and the same DrivingConsumption rules the stats pages
    // use on telemetry_sample, so the live card and the finished trip agree.
    // Hub thread only (and recovery, before any tick is subscribed).
    private static DrivingConsumption liveEnergy = new DrivingConsumption();
    private static Double testCurrentOdoKm = null;

    public static void onGear(Context ctx, int gear) {
        onGear(ctx, gear, System.currentTimeMillis());
    }

    public static void onGear(Context ctx, int gear, long now) {
        CarActor.assertCarThread();
        boolean nowParked = (gear == Modes.GEAR_PARK_ADAPTED);
        if (nowParked == wasParked) return; // no edge -- CarActor only calls
        // onGear() when car.gear actually changed (EntityBus.ingest() only
        // publishes on change, see its own comment), so this is never a
        // repeat delivery of the same reading. A "require two consecutive
        // non-Park readings" debounce briefly lived here and was wrong for
        // exactly that reason: the car emits a gear change once per real
        // shift, not on a poll loop, so requiring a second one meant a
        // driver who shifted P->D and never touched the selector again
        // stayed marked "parked" for the entire drive. Caught 2026-09-24 on
        // a real drive.
        wasParked = nowParked;

        if (!nowParked) {
            CarState.reportParked(false);

            Runnable prevGrace = parkGraceRunnable.getAndSet(null);
            if (prevGrace != null && ctx != null) {
                CarActor.get(ctx).cancelOnCarThread(prevGrace);
            }
            if (waiting.get() != null) reopenWaiting(ctx);

            if (tripActive) {
                currentDriveSegmentStartMs = now;
            } else {
                startNewTrip(ctx, now);
            }
        } else {
            CarState.reportParked(true);

            if (tripActive) {
                drivingDurationMs += Math.max(0, now - currentDriveSegmentStartMs);
                currentDriveSegmentStartMs = 0;
                Runnable nextGrace = () -> finalizeTrip(ctx);
                Runnable prevGrace = parkGraceRunnable.getAndSet(nextGrace);
                if (prevGrace != null && ctx != null) {
                    CarActor.get(ctx).cancelOnCarThread(prevGrace);
                }
                if (ctx != null) {
                    CarActor.get(ctx).runOnCarThreadDelayed(nextGrace, PARK_GRACE_PERIOD_MS);
                }
                saveAtPark(ctx, now);
            }
        }
    }

    private static void startNewTrip(Context ctx, long now) {
        tripActive = true;
        startMs = now;
        currentDriveSegmentStartMs = now;
        drivingDurationMs = 0;
        startSampleId = (ctx != null) ? CarDb.get(ctx).latestSampleId() : -1;
        lastAltitude = null;
        lastAltitudeOdoKm = Double.NaN;
        ascentM = 0;
        descentM = 0;
        maxSpeedKmh = -1;
        tempSum = 0;
        tempCount = 0;
        RoutePoints.reset();
        if (ctx != null) {
            CarActor.Reading odoR = CarActor.get(ctx).get("telemetry.odometer");
            startOdoKm = (odoR != null && odoR.status == CarActor.Reading.Status.OK && odoR.value instanceof Number)
                ? ((Number) odoR.value).doubleValue() : -1;
            CarActor.Reading battR = CarActor.get(ctx).get("telemetry.battery");
            startSoc = (battR != null && battR.status == CarActor.Reading.Status.OK && battR.value instanceof Integer)
                ? (Integer) battR.value : -1;
        } else {
            startOdoKm = -1;
            startSoc = -1;
        }
        CarActor.Reading rawSocR = ctx != null ? CarActor.get(ctx).get("telemetry.battery_raw_pct") : null;
        startSocRaw = (rawSocR != null && rawSocR.status == CarActor.Reading.Status.OK
            && rawSocR.value instanceof Number) ? ((Number) rawSocR.value).doubleValue() : Double.NaN;
        currentSocRaw = startSocRaw;
        EnergyIntegrator.startTrip();
        com.geely.drivemem.sensors.ImuHub.startTrip();
        liveEnergy = new DrivingConsumption();
        if (ctx != null) {
            persistOpenTrip(ctx);
            publishLive(ctx, startOdoKm, startSoc, now);
        }
    }

    /** Closes the trip open right now and, if still driving, immediately opens
     * a fresh one so the rest of THIS drive keeps being tracked. */
    public static synchronized boolean splitTrip(Context ctx, long now) {
        CarActor.assertCarThread();
        if (!tripActive) return false;
        boolean wasDriving = !wasParked;
        boolean qualified = finalizeTrip(ctx, now);
        if (wasDriving) startNewTrip(ctx, now);
        return qualified;
    }

    private static void onTelemetryTick(Context ctx, TelemetryTick tick) {
        CarActor.assertCarThread();
        if (!tripActive || tick == null) {
            return; // only track while a trip is actually open
        }
        if (waiting.get() != null) {
            return; // saved at Park: its row holds the numbers now
        }
        boolean backfilled = false;
        if (startOdoKm < 0 && tick.odometerKm != null) {
            startOdoKm = tick.odometerKm;
            backfilled = true;
        }
        if (startSoc < 0 && tick.batteryPct != null) {
            startSoc = tick.batteryPct;
            backfilled = true;
        }
        if (!wasParked && !tick.charging && tick.batteryRawPct != null) {
            currentSocRaw = tick.batteryRawPct;
            if (!Double.isFinite(startSocRaw)) {
                startSocRaw = currentSocRaw;
            }
        }
        if (!wasParked && tick.speedKmh != null && tick.speedKmh > maxSpeedKmh) {
            maxSpeedKmh = tick.speedKmh;
        }
        if (tick.outsideTempC != null) {
            tempSum += tick.outsideTempC;
            tempCount++;
        }
        if (backfilled && ctx != null) {
            persistOpenTrip(ctx);
        }
        long now = System.currentTimeMillis();
        if (ctx != null) {
            persistSplit(ctx, now);
        }
        feedLive(now, tick.raw());
        if (ctx != null) {
            publishLive(ctx,
                tick.odometerKm != null ? tick.odometerKm : -1.0,
                tick.batteryPct != null ? tick.batteryPct : -1,
                now);
        }
        if (wasParked) {
            return;
        }
        if (now - startMs < AltitudeGate.WARM_UP_MS) {
            return;
        }
        double[] loc = LocationHub.read(ctx);
        if (loc == null) {
            return;
        }
        double alt = loc[2];
        if (!Double.isFinite(alt)) {
            return;
        }
        double odo = tick.odometerKm != null ? tick.odometerKm : Double.NaN;
        if (lastAltitude != null) {
            double delta = alt - lastAltitude;
            if (Math.abs(delta) <= ALTITUDE_NOISE_M) {
                return;
            }
            if (!AltitudeGate.isOdoJump(delta, lastAltitudeOdoKm, odo, ALTITUDE_NOISE_M)) {
                if (delta > 0) {
                    ascentM += delta;
                } else {
                    descentM += -delta;
                }
            }
        }
        lastAltitude = alt;
        lastAltitudeOdoKm = odo;
    }

    /** Net energy since the trip began from raw dashboard SoC; NaN until both
     * endpoints exist. Used only when direct OBD integration has no samples. */
    public static double currentSocEstimatedNetKwh() {
        if (!tripActive || !Double.isFinite(startSocRaw) || !Double.isFinite(currentSocRaw)) return Double.NaN;
        return (startSocRaw - currentSocRaw) * Telemetry.BATTERY_CAPACITY_KWH / 100.0;
    }

    public static boolean finalizeTrip(Context ctx) {
        return finalizeTrip(ctx, System.currentTimeMillis());
    }

    public static boolean finalizeTrip(Context ctx, long now) {
        CarActor.assertCarThread();
        Runnable prevGrace = parkGraceRunnable.getAndSet(null);
        if (prevGrace != null && ctx != null) {
            CarActor.get(ctx).cancelOnCarThread(prevGrace);
        }

        if (!tripActive) return false;
        if (waiting.get() != null) {
            closeWaiting(ctx);
            return true;
        }

        if (!wasParked && currentDriveSegmentStartMs > 0) {
            drivingDurationMs += Math.max(0, now - currentDriveSegmentStartMs);
            currentDriveSegmentStartMs = 0;
        }

        final EnergyIntegrator.TripSnapshot ts = EnergyIntegrator.endTrip();
        final double socEstimatedNetKwh = currentSocEstimatedNetKwh();
        double distanceKm = tripDistanceKm(ctx);
        boolean qualified = isQualified(distanceKm, drivingDurationMs);
        final com.geely.drivemem.sensors.DriveScorer.Snapshot imuScore =
            com.geely.drivemem.sensors.ImuHub.endTrip(distanceKm);

        if (qualified) {
            if (startSampleId >= 0) writeTrip(ctx, now, ts, socEstimatedNetKwh, imuScore, null);
        } else {
            // Too short to keep: its route points go too.
            if (ctx != null) {
                final long dropTo = now;
                CarDb.get(ctx).write(() -> {
                    try { CarDb.get(ctx).db().execSQL(CarDb.DROP_LOOSE_TRIP_POINTS_SQL, new Object[]{dropTo}); }
                    catch (Throwable t) { Log.w(TAG, "trip points: " + t); }
                });
            }
            Log.i(TAG, String.format(Locale.US,
                "Trip discarded (below 100m / 45s threshold): dist=%.3f km, driving=%.1fs",
                distanceKm, drivingDurationMs / 1000.0));
        }

        if (ctx != null) clearOpenTrip(ctx);
        resetTripState();
        if (ctx != null) CarActor.get(ctx).inject(LIVE_KEY, LiveTrip.NONE);
        return qualified;
    }

    /** The odometer now: the hub, else the last sample. -1 when unknown. */
    private static double currentOdoKm(Context ctx) {
        double currentOdoKm = -1;
        if (testCurrentOdoKm != null) {
            currentOdoKm = testCurrentOdoKm;
        } else if (ctx != null) {
            CarActor.Reading odoR = CarActor.get(ctx).get("telemetry.odometer");
            if (odoR != null && odoR.status == CarActor.Reading.Status.OK && odoR.value instanceof Number) {
                currentOdoKm = ((Number) odoR.value).doubleValue();
            }
            if (currentOdoKm < 0) {
                try {
                    Cursor c = CarDb.get(ctx).db().rawQuery(
                        "SELECT odo_km FROM telemetry_sample WHERE odo_km > 0 ORDER BY id DESC LIMIT 1", null);
                    try {
                        if (c.moveToFirst()) currentOdoKm = c.getDouble(0);
                    } finally {
                        c.close();
                    }
                } catch (Throwable t) {
                    // ignore
                }
            }
        }
        return currentOdoKm;
    }

    private static double tripDistanceKm(Context ctx) {
        double currentOdoKm = currentOdoKm(ctx);
        return (currentOdoKm >= startOdoKm && startOdoKm >= 0) ? (currentOdoKm - startOdoKm) : 0;
    }

    /** Builds the trip row as it stands and hands it to the store (insert,
     * or nothing to update: a waiting row is final as saved). w, when not
     * null, gets the new row id and uid. */
    private static void writeTrip(Context ctx, long now, EnergyIntegrator.TripSnapshot ts,
            double socEstimatedNetKwh, com.geely.drivemem.sensors.DriveScorer.Snapshot imuScore, Waiting w) {
        final long endMs = now;
        final long startMs0 = startMs;   // resetTripState() runs before the writer does
        final double currentOdoKm = currentOdoKm(ctx);
        final double distanceKm = (currentOdoKm >= startOdoKm && startOdoKm >= 0) ? (currentOdoKm - startOdoKm) : 0;
        int endSoc = -1;
        if (ctx != null) {
            CarActor.Reading battR = CarActor.get(ctx).get("telemetry.battery");
            if (battR != null && battR.status == CarActor.Reading.Status.OK
                    && battR.value instanceof Number) {
                endSoc = ((Number) battR.value).intValue();
            }
        }
        final EnergySource tripSource = ctx != null
            ? classifyTripEnergySource(ctx, startMs, endMs, ts) : EnergySource.MEASURED;
        final String uid = SyncUids.newUid();
        final ContentValues v = new ContentValues();
        v.put("uid", uid);
        v.put("updated_ms", endMs);
        v.put("start_ms", startMs);
        v.put("end_ms", endMs);
        v.put("start_sample_id", startSampleId);
        v.put("ascent_m", ascentM);
        v.put("descent_m", descentM);
        v.put("spent_kwh", ts.spentKwh);
        v.put("regen_kwh", ts.regenKwh);
        v.put("net_kwh", ts.netKwh);
        v.put("distance_km", distanceKm);
        v.put("duration_s", Math.max(0L, (endMs - startMs0) / 1000L));
        v.put("moving_s", Math.max(0L, drivingDurationMs / 1000L));
        if (startOdoKm >= 0) {
            v.put("odo_start_km", startOdoKm);
        }
        if (currentOdoKm >= 0) {
            v.put("odo_end_km", currentOdoKm);
        }
        if (startSoc >= 0) {
            v.put("soc_start_pct", startSoc);
        }
        if (endSoc >= 0) {
            v.put("soc_end_pct", endSoc);
        }
        if (Double.isFinite(startSocRaw)) {
            v.put("soc_raw_start_pct", startSocRaw);
        }
        if (Double.isFinite(currentSocRaw)) {
            v.put("soc_raw_end_pct", currentSocRaw);
        }
        if (maxSpeedKmh >= 0) {
            v.put("max_speed_kmh", maxSpeedKmh);
        }
        if (tempCount > 0) {
            v.put("avg_temp_c", tempSum / tempCount);
        }
        v.put("energy_source", tripSource == EnergySource.ESTIMATED ? "SOC_ESTIMATED"
            : tripSource == EnergySource.MIXED ? "MIXED" : "OBD_MEASURED");
        if (tripSource == EnergySource.ESTIMATED && Double.isFinite(socEstimatedNetKwh)) {
            v.put("estimated_net_kwh", socEstimatedNetKwh);
        }
        if (!ts.splitValid && ctx != null) {
            com.geely.drivemem.sensors.CanEventLog.log(ctx, "trip without split ("
                + new java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(new java.util.Date(startMs0))
                + "-" + new java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(new java.util.Date(endMs))
                + "): " + ts.splitWhy);
        }
        if (ts.splitValid) {
            v.put("can_net_kwh", ts.canNetKwh);
            v.put("drive_spent_kwh", ts.driveSpentKwh);
            v.put("drive_regen_kwh", ts.driveRegenKwh);
            v.put("climate_raw_kwh", ts.climateRawKwh);
            v.put("climate_on_s", ts.climateOnSeconds);
            v.put("fan_kwh", ts.fanKwh);
        }
        if (imuScore != null) {
            v.put("road_score", imuScore.roadScore);
            v.put("driver_score", imuScore.driverScore);
            v.put("road_bumps", imuScore.roadBumps);
            v.put("hard_brakes", imuScore.hardBrakes);
            v.put("hard_accels", imuScore.hardAccels);
            v.put("hard_corners", imuScore.hardCorners);
        }
        store.save(ctx, v, startMs0, endMs, w);
        EntityBus.publish("trip.completed", CarActor.Reading.ok(v));
        EntityBus.publish(CHANGED, CarActor.Reading.ok(endMs));
    }

    /** Shift to Park: saves a trip that qualifies right away, so it can be
     * opened and edited during the grace. The numbers do not move while
     * parked (EnergyIntegrator counts only off Park; the scorer only while
     * moving), so the row saved now is the trip's final one unless the car
     * drives again inside the grace. */
    private static void saveAtPark(Context ctx, long now) {
        if (waiting.get() != null || startSampleId < 0) return;
        double distanceKm = tripDistanceKm(ctx);
        if (!isQualified(distanceKm, drivingDurationMs)) return;
        Waiting w = new Waiting();
        waiting.set(w);
        writeTrip(ctx, now, EnergyIntegrator.currentTrip(), currentSocEstimatedNetKwh(),
            com.geely.drivemem.sensors.ImuHub.snapshotTrip(distanceKm), w);
        // Saved: a restart from here on keeps it saved, as the end of the
        // grace would. Driving again writes the marker back (reopenWaiting).
        if (ctx != null) clearOpenTrip(ctx);
        Log.i(TAG, "trip: saved at Park, waiting " + PARK_GRACE_PERIOD_MS / 1000 + " s");
    }

    /** Driving again inside the grace: the saved row goes and the trip goes
     * on, as if it had never been saved. Its route points and toll passages
     * are let go, for the final save to claim again. */
    private static void reopenWaiting(Context ctx) {
        Waiting w = waiting.getAndSet(null);
        store.drop(ctx, w);
        if (ctx != null) persistOpenTrip(ctx);
        EntityBus.publish(CHANGED, CarActor.Reading.ok(System.currentTimeMillis()));
        Log.i(TAG, "trip: driving again inside the grace, saved row taken back");
    }

    /** The saved row becomes final: the grace ended, or the user edited. */
    private static void closeWaiting(Context ctx) {
        waiting.set(null);
        EnergyIntegrator.endTrip();
        com.geely.drivemem.sensors.ImuHub.endTrip(0);
        if (ctx != null) clearOpenTrip(ctx);
        resetTripState();
        if (ctx != null) CarActor.get(ctx).inject(LIVE_KEY, LiveTrip.NONE);
    }

    /** A user edit of trip data (join, split, toll, parking cost). A trip
     * saved at Park and still in its grace ends now: driving again starts a
     * new trip, so the edit stays on the trip it was made on. */
    public static void onUserEdit(Context ctx) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext();
        CarActor.get(app).runOnCarThread(() -> endWaitingTrip(app));
    }

    /** Car thread: ends a trip that waits in its grace. No-op otherwise. */
    public static void endWaitingTrip(Context ctx) {
        CarActor.assertCarThread();
        if (waiting.get() == null) return;
        Log.i(TAG, "trip: edited during the grace, ends now");
        finalizeTrip(ctx);
    }

    /** Where trip rows go. Replaced in tests. */
    interface Store {
        void save(Context ctx, ContentValues v, long startMs, long endMs, Waiting w);
        void drop(Context ctx, Waiting w);
    }

    private static final Store DB_STORE = new Store() {
        @Override public void save(Context ctx, ContentValues v, long startMs0, long endMs, Waiting w) {
            if (ctx == null) {
                return;
            }
            final String uid = v.getAsString("uid");
            CarDb.get(ctx).writeTx(db -> {
                v.put("end_sample_id", CarDb.get(ctx).latestSampleId());
                long tripId = db.insert("trip", null, v);
                if (w != null) {
                    w.rowId = tripId;
                    w.uid = uid;
                }
                // Same writer, right after: the route points of this
                // trip get its id; older loose ones go. A failure
                // here keeps the trip.
                if (tripId > 0) {
                    db.execSQL(CarDb.CLAIM_TRIP_POINTS_SQL,
                        new Object[]{tripId, startMs0, endMs});
                    db.execSQL(CarDb.DROP_LOOSE_TRIP_POINTS_SQL, new Object[]{endMs});
                    if (uid != null && !uid.isEmpty()) {
                        SyncJournal.recordUpsert(db, SyncJournal.COL_TRIP, uid, endMs);
                        SyncJournal.recordUpsert(db, SyncJournal.COL_TRIP_ROUTE, uid, endMs);
                    }
                    try {
                        TollTracker.onTripFinalized(ctx, tripId, startMs0, endMs);
                        com.geely.drivemem.ui.MapPreload.onTripSaved(ctx, tripId);
                    } catch (Throwable t) {
                        Log.w(TAG, "trip post-finalize: " + t);
                    }
                }
            });
        }

        @Override public void drop(Context ctx, Waiting w) {
            if (ctx == null || w == null) {
                return;
            }
            // Same writer queue as the save, so the save has run and set rowId.
            CarDb.get(ctx).writeTx(db -> {
                long id = w.rowId;
                if (id <= 0) {
                    return;
                }
                Object[] arg = {id};
                db.execSQL("UPDATE trip_point SET trip_id = NULL WHERE trip_id = ?", arg);
                db.execSQL("UPDATE toll_passage SET trip_id = NULL WHERE trip_id = ?", arg);
                db.execSQL("DELETE FROM trip WHERE id = ?", arg);
                if (w.uid != null && !w.uid.isEmpty()) {
                    long dropNow = System.currentTimeMillis();
                    SyncJournal.recordDelete(db, SyncJournal.COL_TRIP, w.uid, dropNow);
                    SyncJournal.recordDelete(db, SyncJournal.COL_TRIP_ROUTE, w.uid, dropNow);
                }
                com.geely.drivemem.sensors.DailyStatsProvider.forgetDays();
            });
        }
    };
    static Store store = DB_STORE;

    /** Test only: a store that counts. Returns {saves, drops, last saved end ms}. */
    public static long[] countingStoreForTesting() {
        final long[] c = new long[3];
        store = new Store() {
            @Override public void save(Context ctx, ContentValues v, long s0, long endMs, Waiting w) {
                c[0]++;
                c[2] = endMs;
                if (w != null) w.rowId = c[0];
            }
            @Override public void drop(Context ctx, Waiting w) { c[1]++; }
        };
        return c;
    }

    // ---- Crash/restart recovery (see the PREF_OPEN_* fields' own comment) ----

    private static void persistOpenTrip(Context ctx) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(PREF_OPEN_START_MS, startMs)
            .putLong(PREF_OPEN_START_SAMPLE_ID, startSampleId)
            .putFloat(PREF_OPEN_START_ODO_KM, (float) startOdoKm)
            .putInt(PREF_OPEN_START_SOC, startSoc)
            .apply();
    }

    private static void clearOpenTrip(Context ctx) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(PREF_OPEN_START_MS)
            .remove(PREF_OPEN_START_SAMPLE_ID)
            .remove(PREF_OPEN_START_ODO_KM)
            .remove(PREF_OPEN_START_SOC)
            .remove(PREF_OPEN_SPLIT)
            .remove(PREF_OPEN_SPLIT_START_MS)
            .remove(PREF_OPEN_SPLIT_SAVED_MS)
            .apply();
    }

    /** Saves the open trip's split, so a restart keeps it (see recovery). */
    private static void persistSplit(Context ctx, long now) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(PREF_OPEN_SPLIT, EnergyIntegrator.splitState())
            .putLong(PREF_OPEN_SPLIT_START_MS, startMs)
            .putLong(PREF_OPEN_SPLIT_SAVED_MS, now)
            .apply();
    }

    // Runs once per process start (from ensureSubscribed, before any gear/tick
    // arrives). A leftover marker means the LAST process died with a trip open
    // — normal finalization always clears it first. Restores the trip's
    // identity and replays its ascent/descent, energy and driving time from
    // telemetry_sample, which kept recording the whole time regardless of
    // what TripSession's own in-memory accumulators were doing. The driving
    // time used to restart at 0, so the home card read "2 min" on a trip
    // that began an hour before (replayDrivingMs).
    private static void recoverOpenTrip(Context ctx) {
        // Rule: trip recovery must be wrapped in try/catch and never throw.
        // Invariant: recovery is best-effort and must never crash service or app startup.
        // See docs/incidents.md#2026-09-12-sqlite-downgrade-rejection
        try {
            recoverOpenTripUnsafe(ctx);
        } catch (Throwable t) {
            Log.w(TAG, "trip recovery: failed, continuing without it: " + t);
        }
    }

    private static void recoverOpenTripUnsafe(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE); // pii: allow (17-char identifier, not a VIN)
        long persistedStartMs = p.getLong(PREF_OPEN_START_MS, -1);
        if (persistedStartMs < 0) return; // normal case: no trip was left open

        long persistedStartSampleId = p.getLong(PREF_OPEN_START_SAMPLE_ID, -1);
        double persistedStartOdoKm = p.getFloat(PREF_OPEN_START_ODO_KM, -1f);
        int persistedStartSoc = p.getInt(PREF_OPEN_START_SOC, -1);

        tripActive = true;
        // Recovering an open trip IS proof the car was mid-drive when the
        // process died — sync both the local latch and the shared hub to
        // match, or two things stay stuck: wasParked stays at its default
        // true, so the REAL Park edge that eventually ends this trip reads
        // as "no change" and finalizeTrip() never gets scheduled at all; and
        // CarState stays parked too, so anything hanging off it (charging
        // included) never gets the memo that a drive is already under way.
        wasParked = false;
        CarState.reportParked(false);
        startMs = persistedStartMs;
        startSampleId = persistedStartSampleId;
        startOdoKm = persistedStartOdoKm;
        startSoc = persistedStartSoc;
        long nowMs = System.currentTimeMillis();
        currentDriveSegmentStartMs = nowMs;
        drivingDurationMs = replayDrivingMs(persistedStartMs, nowMs, readTsAndGear(ctx, persistedStartMs, nowMs));
        lastAltitude = null;
        lastAltitudeOdoKm = Double.NaN;
        ascentM = 0;
        descentM = 0;

        long endSampleId = CarDb.get(ctx).latestSampleId();
        if (persistedStartSampleId >= 0 && endSampleId >= persistedStartSampleId) {
            double[] ad = replayAscentDescent(
                readGearAndAltitude(ctx, persistedStartSampleId, endSampleId), persistedStartMs);
            ascentM = ad[0];
            descentM = ad[1];
        }

        EnergyIntegrator.startTrip();
        double[] energy = sumEnergySince(ctx, persistedStartMs, nowMs);
        EnergyIntegrator.seedTrip(energy[0], energy[1], energy[2], Math.max(0, nowMs - persistedStartMs));
        // The split saved before the restart, when it is this trip's: then
        // only the time since that save is lost, not the whole trip so far.
        if (p.getLong(PREF_OPEN_SPLIT_START_MS, -1) == persistedStartMs) {
            long savedMs = p.getLong(PREF_OPEN_SPLIT_SAVED_MS, -1);
            if (savedMs > 0 && savedMs <= nowMs) {
                EnergyIntegrator.restoreSplit(p.getString(PREF_OPEN_SPLIT, null), nowMs - savedMs);
            }
        }
        // One replay of the rows already written, so trip.live does not
        // restart from zero after an app update mid-drive. Every later
        // tick is added by feedLive().
        liveEnergy = DrivingConsumption.fromSamples(CarDb.get(ctx).db(), "ts_ms >= ? AND ts_ms < ?",
            new String[]{String.valueOf(persistedStartMs), String.valueOf(System.currentTimeMillis())});

        Log.i(TAG, String.format(Locale.US,
            "trip recovery: restored open trip from %d (ascent=%.1fm descent=%.1fm driving=%ds)",
            persistedStartMs, ascentM, descentM, drivingDurationMs / 1000));
    }

    /** A longer hole between two samples is the app off for long (the car
     * slept with the trip left open), not a restart in the middle of a
     * drive: that time is not driving time. Samples are ~30 s apart. */
    static final long REPLAY_MAX_GAP_MS = 5 * 60_000L;

    private static long[][] readTsAndGear(Context ctx, long startMs, long nowMs) {
        Cursor c = CarDb.get(ctx).db().rawQuery(
            "SELECT ts_ms, gear FROM telemetry_sample WHERE ts_ms >= ? AND ts_ms <= ? ORDER BY ts_ms",
            new String[]{String.valueOf(startMs), String.valueOf(nowMs)});
        try {
            long[][] rows = new long[c.getCount()][2];
            int i = 0;
            while (c.moveToNext()) {
                rows[i][0] = c.getLong(0);
                rows[i][1] = c.isNull(1) ? GEAR_UNKNOWN : c.getInt(1);
                i++;
            }
            return rows;
        } finally { c.close(); }
    }

    /** A row of replayDrivingMs with no gear reading. */
    public static final long GEAR_UNKNOWN = -1;

    /** The open trip's time out of Park from startMs to nowMs, as onGear()
     * would have added it up, rebuilt from {ts_ms, gear} rows in time order.
     * Pure/testable — the DB read is kept separate in readTsAndGear().
     *
     * The time between two rows counts when the car was out of Park at the
     * first of them; the trip opens on the shift out of Park, so it starts
     * as driving. A row with no gear keeps the gear before it. The time from
     * the last row to now is the restart itself, and counts the same way. */
    public static long replayDrivingMs(long startMs, long nowMs, long[][] tsGearRows) {
        long sum = 0, prev = startMs;
        boolean parked = false;
        for (long[] row : tsGearRows) {
            long ts = row[0];
            if (ts < prev || ts > nowMs) continue;
            if (!parked && ts - prev <= REPLAY_MAX_GAP_MS) sum += ts - prev;
            if (row[1] != GEAR_UNKNOWN) parked = row[1] == Modes.GEAR_PARK_ADAPTED;
            prev = ts;
        }
        if (!parked && nowMs > prev && nowMs - prev <= REPLAY_MAX_GAP_MS) sum += nowMs - prev;
        return sum;
    }

    private static Object[][] readGearAndAltitude(Context ctx, long startSampleId, long endSampleId) {
        Cursor c = CarDb.get(ctx).db().rawQuery(
            "SELECT gear, altitude_m, odo_km, ts_ms FROM telemetry_sample WHERE id BETWEEN ? AND ? ORDER BY id",
            new String[]{String.valueOf(startSampleId), String.valueOf(endSampleId)});
        try {
            Object[][] rows = new Object[c.getCount()][4];
            int i = 0;
            while (c.moveToNext()) {
                rows[i][0] = c.isNull(0) ? null : c.getInt(0);
                rows[i][1] = c.isNull(1) ? null : c.getDouble(1);
                rows[i][2] = c.isNull(2) ? null : c.getDouble(2);
                rows[i][3] = c.getLong(3);
                i++;
            }
            return rows;
        } finally { c.close(); }
    }

    /** Replays the same altitude filter onTelemetryTick uses, over
     * {gear, altitude, odometer} rows in sample-id order. Pure/testable — the
     * DB read is kept separate in readGearAndAltitude(). Each row is
     * {Integer gear, Double altitude, Double odometer km}, any of which may
     * be null; the odometer may also be left out (a 2-element row), and a
     * step without both odometers is never judged a jump. A 4th element,
     * Long ts_ms, drops the rows in the first AltitudeGate.WARM_UP_MS after
     * tripStartMs, as onTelemetryTick does. */
    public static double[] replayAscentDescent(Object[][] gearAltitudeRows) {
        return replayAscentDescent(gearAltitudeRows, Long.MIN_VALUE);
    }

    public static double[] replayAscentDescent(Object[][] gearAltitudeRows, long tripStartMs) {
        double ascent = 0, descent = 0;
        Double lastAlt = null;
        double lastOdo = Double.NaN;
        for (Object[] row : gearAltitudeRows) {
            Integer gear = (Integer) row[0];
            Double alt = (Double) row[1];
            Double odoKm = row.length > 2 ? (Double) row[2] : null;
            double odo = odoKm != null ? odoKm : Double.NaN;
            Long ts = row.length > 3 ? (Long) row[3] : null;
            if (gear == null || gear == Modes.GEAR_PARK_ADAPTED) continue; // parked: don't accumulate jitter
            if (alt == null) continue;
            if (ts != null && tripStartMs != Long.MIN_VALUE
                    && ts - tripStartMs < AltitudeGate.WARM_UP_MS) continue; // GPS height still settling
            if (lastAlt != null) {
                double delta = alt - lastAlt;
                if (Math.abs(delta) <= ALTITUDE_NOISE_M) continue; // within noise band — don't move the reference point either
                if (!AltitudeGate.isOdoJump(delta, lastOdo, odo, ALTITUDE_NOISE_M)) {
                    if (delta > 0) ascent += delta;
                    else descent += -delta;
                }
            }
            lastAlt = alt;
            lastOdo = odo;
        }
        return new double[]{ascent, descent};
    }

    // Same fallback formula DailyStatsProvider already uses when a trip row's
    // own energy columns are missing — see queryDaySessions()'s own comment.
    // Gear wins over is_charging whenever gear is known — see
    // DrivingConsumption.isDriving()'s own comment for why.
    private static double[] sumEnergySince(Context ctx, long startMs, long endMs) {
        Cursor c = CarDb.get(ctx).db().rawQuery(
            "SELECT COALESCE(SUM(energy_spent_kwh),0), COALESCE(SUM(energy_regen_kwh),0), "
          + "COALESCE(SUM(energy_net_kwh),0) FROM telemetry_sample "
          + "WHERE ts_ms BETWEEN ? AND ? "
          + "AND " + CarDb.DRIVING_ROW_SQL,
            new String[]{String.valueOf(startMs), String.valueOf(endMs)});
        try {
            if (c.moveToFirst()) return new double[]{c.getDouble(0), c.getDouble(1), c.getDouble(2)};
        } finally { c.close(); }
        return new double[]{0, 0, 0};
    }

    /** Classifies a finished trip's energy as measured/mixed/estimated by
     * counting how many of its own telemetry_sample rows were OBD2-backed
     * vs SoC-delta-estimated -- replaces the old sampleCount>0 binary check,
     * which tagged a trip fully "measured" even if only one brief window out
     * of an hour-long drive had a real OBD2 reading. Uses the same gear<>4/
     * not-charging filter as sumEnergySince() above, so the label describes
     * exactly the rows that produced this trip's own spent_kwh/net_kwh --
     * not a plain unfiltered scan, which could let a parked trailing tail
     * (Park grace period) skew the ratio away from what actually happened
     * while driving. */
    private static EnergySource classifyTripEnergySource(
            Context ctx, long startMs, long endMs, EnergyIntegrator.TripSnapshot ts) {
        try {
            Cursor c = CarDb.get(ctx).db().rawQuery(
                // battery_temp_c is OBD2-exclusive (see CarDb's v22 migration
                // comment) -- checked directly here, not just via the stored
                // energy_measured flag, so a live-path bug self-heals for every
                // trip finalized from here on, not only rows a one-time
                // migration happened to already reach.
                "SELECT SUM(CASE WHEN " + CarDb.MEASURED_ROW_SQL + " THEN 1 ELSE 0 END), "
              + "       SUM(CASE WHEN " + CarDb.ESTIMATED_ENERGY_ROW_SQL + " THEN 1 ELSE 0 END) "
              + "FROM telemetry_sample WHERE ts_ms BETWEEN ? AND ? "
              + "AND " + CarDb.DRIVING_ROW_SQL,
                new String[]{String.valueOf(startMs), String.valueOf(endMs)});
            try {
                if (c.moveToFirst()) {
                    EnergySource s = EnergySource.resolve(c.getLong(0), c.getLong(1));
                    if (s != EnergySource.NO_DATA) return s;
                }
            } finally { c.close(); }
        } catch (Throwable t) {
            Log.w(TAG, "trip energy classification: " + t);
        }
        // Rollout edge case: this trip's rows predate the energy_measured
        // column. Fall back to the old any-vs-none signal.
        return ts.sampleCount > 0 ? EnergySource.MEASURED : EnergySource.ESTIMATED;
    }

    public static boolean isQualified(double distanceKm, long drivingDurationMs) {
        return (distanceKm >= MIN_TRIP_DISTANCE_KM) || (drivingDurationMs >= MIN_TRIP_DRIVE_DURATION_MS);
    }

    /** Adds one telemetry.tick to the open trip's energy, exactly as
     * DrivingConsumption.fromSamples() would read the same row back. */
    static void feedLive(long now, Map<String, Object> data) {
        Integer measured = data.get("energy_measured") instanceof Integer
            ? (Integer) data.get("energy_measured") : null;
        // battery_temp_c (dongle only) marks a measured row, same rule as fromSamples().
        if ((measured == null || measured == 0) && ObdHub.get(ObdHub.BATT_TEMP_C) != null) measured = 1;
        liveEnergy.add(now, num(data.get("odometer"), Double.NaN), num(data.get("speed"), Double.NaN),
            data.get("gear") instanceof Integer ? (Integer) data.get("gear") : null,
            data.get("is_charging") instanceof Integer && (Integer) data.get("is_charging") != 0,
            num(data.get("energy_spent_kwh"), Double.NaN), num(data.get("energy_regen_kwh"), Double.NaN),
            num(data.get("instant_power_kw_est"), Double.NaN), measured);
    }

    private static void publishLive(Context ctx, double odoNowKm, int socNow, long now) {
        double km = (startOdoKm >= 0 && odoNowKm >= startOdoKm) ? odoNowKm - startOdoKm : 0;
        CarActor.get(ctx).inject(LIVE_KEY, LiveTrip.of(startMs, getDrivingDurationMs(now), km,
            liveEnergy.spentKwh(), liveEnergy.regenKwh(), startSoc, socNow >= 0 ? socNow : startSoc,
            liveEnergy.energySource()));
    }

    private static double num(Object o, double fallback) {
        return o instanceof Number ? ((Number) o).doubleValue() : fallback;
    }

    private static void resetTripState() {
        tripActive = false;
        liveEnergy = new DrivingConsumption();
        parkGraceRunnable.set(null);
        startMs = 0;
        startSampleId = -1;
        startOdoKm = -1;
        startSoc = -1;
        currentDriveSegmentStartMs = 0;
        drivingDurationMs = 0;
        lastAltitude = null;
        lastAltitudeOdoKm = Double.NaN;
        ascentM = 0;
        descentM = 0;
        maxSpeedKmh = -1;
        tempSum = 0;
        tempCount = 0;
    }

    /** Trip statistics for the last 7 days: count and total driving time. */
    public static final class WeekSummary {
        public final int trips;
        public final long drivingMs;
        WeekSummary(int trips, long drivingMs) { this.trips = trips; this.drivingMs = drivingMs; }
    }

    /** Returns trip statistics for the last 7 days. */
    public static WeekSummary weekSummary(Context ctx) {
        long cutoff = System.currentTimeMillis() - 7L * 24 * 3600 * 1000;
        Cursor c = CarDb.get(ctx).db().rawQuery(
            "SELECT COUNT(*), COALESCE(SUM(end_ms - start_ms), 0) FROM trip "
          + "WHERE start_ms >= ? AND end_ms IS NOT NULL", new String[]{String.valueOf(cutoff)});
        try {
            c.moveToFirst();
            return new WeekSummary(c.getInt(0), c.getLong(1));
        } finally { c.close(); }
    }

    /** A trip is being driven (or is in its grace, not saved yet). False
     * while a trip saved at Park waits: its row is in car.db already. */
    public static boolean isTripActive() { return tripActive && waiting.get() == null; }
    /** Any open trip, a waiting one too. */
    public static boolean hasOpenTrip() { return tripActive; }
    public static boolean isTripWaiting() { return waiting.get() != null; }
    public static long getActiveTripStartMs() { return startMs; }
    public static long getActiveTripStartSampleId() { return startSampleId; }
    public static double getActiveTripAscentM() { return ascentM; }
    public static double getActiveTripDescentM() { return descentM; }
    public static double getActiveTripStartOdoKm() { return startOdoKm; }
    public static int getActiveTripStartSoc() { return startSoc; }

    public static long getDrivingDurationMs() {
        long d = drivingDurationMs;
        if (!wasParked && currentDriveSegmentStartMs > 0) {
            d += Math.max(0, System.currentTimeMillis() - currentDriveSegmentStartMs);
        }
        return d;
    }

    public static long getDrivingDurationMs(long now) {
        long d = drivingDurationMs;
        if (!wasParked && currentDriveSegmentStartMs > 0) {
            d += Math.max(0, now - currentDriveSegmentStartMs);
        }
        return d;
    }

    public static boolean isParkGraceScheduled() { return parkGraceRunnable.get() != null; }

    public static void setTripStateForTesting(boolean active, long startMsVal, double startOdoVal,
                                              long drivingDurationVal, long startSampleIdVal) {
        tripActive = active;
        startMs = startMsVal;
        startOdoKm = startOdoVal;
        drivingDurationMs = drivingDurationVal;
        startSampleId = startSampleIdVal;
    }

    public static void setTestCurrentOdoKm(Double odo) {
        testCurrentOdoKm = odo;
    }

    /** Test-only injection for the centralized raw-SoC estimator. */
    public static void setSocEstimateForTesting(double startPct, double currentPct) {
        tripActive = true;
        startSocRaw = startPct;
        currentSocRaw = currentPct;
    }

    public static void resetForTesting() {
        waiting.set(null);
        store = DB_STORE;
        resetTripState();
        wasParked = true;
        CarState.setParkedForTesting(true);
        testCurrentOdoKm = null;
        EnergyIntegrator.resetForTesting();
    }

    private TripSession() {}
}
