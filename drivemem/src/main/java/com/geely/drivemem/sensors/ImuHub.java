package com.geely.drivemem.sensors;

import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.Sensor;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import com.geely.drivemem.car.CarActor;
import com.geely.drivemem.state.CarDiary;
import com.geely.drivemem.state.CarState;
import com.geely.drivemem.state.ValetSession;

/** Low-cost head-unit accelerometer hub (IHU629G).
 *
 * Rides on the 16 Hz (80 ms) ACCELEROMETER stream that com.njda.adapter already
 * holds open since boot, on a dedicated background HandlerThread, gated to
 * driving only (0% CPU when parked) and to a live CAN reader.
 *
 * It needs the CAN speed: the car's own speed in the hub can be 30 s old, and
 * with an old speed a door slam at a stop light looks like a bump on the road
 * and the "which way is up" calibration goes wrong. Without CAN it stays off.
 *
 * The 16 Hz stream is a direct path (the hub cannot take that rate). The hub
 * gets a 1 Hz copy: {@link #VERT_G}, {@link #LONG_G}, {@link #LAT_G}.
 *
 * Consumers:
 * - Live UI listener (Noturno VaporArtView bounce & cornering roll)
 * - Compact 1 Hz driving summary log (files/imu-summary.tsv) for Road Score /
 *   Driver Score tuning before committing to CarDb schema changes. */
public final class ImuHub {
    private static final String TAG = "DriveMem";
    private static final String PREFS = "drivemem";
    private static final String PREF_BASIS = "imu_basis_v2";

    // Matches SX11SensorManager's existing 80 ms (16 Hz) rate — zero extra HAL wakeups.
    private static final int SAMPLING_PERIOD_US = 80_000;
    // Batching latency when no live UI listener needs frame-by-frame motion.
    private static final int BG_BATCH_US = 500_000;
    private static final long SUMMARY_INTERVAL_MS = 1_000L;

    /** Jolt detection thresholds for Car Diary post-park incident review.
     * Calibrated above EX2 normal bumps (~0.39 g) and hard brakes (~0.36 g) on
     * the 16 Hz head-unit accelerometer, gated to moving speed >= 10 km/h so
     * door slams while parked never trigger false positives. */
    public static final float JOLT_MIN_SPEED_KMH = 10.0f;
    public static final float JOLT_PEAK_Z_G = 0.85f;
    public static final float JOLT_PEAK_HORIZ_G = 0.75f;
    /** Emergency braking thresholds (IMU + CAN brake pedal): above normal hard
     * braking (~0.36 g on EX2). */
    public static final float EMERG_BRAKE_MIN_SPEED_KMH = 15.0f;
    public static final float EMERG_BRAKE_PEAK_X_G = -0.55f;
    public static final float EMERG_BRAKE_MEAN_X_G = -0.45f;
    private static final long EMERG_BRAKE_COOLDOWN_MS = 10_000L;
    /** The most the tyres can slow the car on a dry road, with a margin. A
     * backward push above this did not come from the brakes. */
    public static final float PEDAL_BRAKE_MAX_G = 1.1f;
    /** A brake holds: the mean of the second is at least this part of its
     * peak. A hit is one short spike, so its mean stays far below its peak. */
    public static final float PEDAL_BRAKE_MIN_MEAN_RATIO = 0.5f;
    /** Braking that goes on: the mean backward push of the next second is
     * at least this. After a hit the car does not keep slowing like this. */
    public static final float PEDAL_BRAKE_GOES_ON_G = 0.30f;
    /** Strong regen power threshold (kW, negative = regenerating) that explains
     * deceleration even when the hydraulic brake pedal switch is 0. */
    public static final float REGEN_BRAKE_MAX_KW = -15.0f;
    /** CAN speed deceleration (m/s^2) confirming real tyre braking on short stabs. */
    public static final float CAN_DECEL_BRAKE_MPS2 = -1.8f;
    /** Strong CAN speed deceleration (m/s^2) confirming AEB/regen braking without pedal switch. */
    public static final float CAN_DECEL_AEB_MPS2 = -2.5f;
    /** Maximum longitudinal jerk (g/s) for tyre braking vs a rigid collision shock. */
    public static final float BRAKE_MAX_JERK_X_GS = 16.0f;
    /** Minimum 16 Hz samples exceeding threshold (~190 ms) for a short brake stab. */
    public static final int BRAKE_STAB_MIN_PULSE_SAMPLES = 3;
    /** Sustained cornering ratio while braking (distinguishes turning from a side strike). */
    public static final float TURN_MIN_MEAN_RATIO = 0.35f;
    /** Lateral tyre grip ceiling for sustained turning while braking. */
    public static final float TURN_MAX_LAT_G = 1.05f;
    /** Prior deceleration floor (g) that explains a subsequent nose-dive rebound (+ax). */
    public static final float REBOUND_PRIOR_BRAKE_G = -0.45f;
    /** Window after strong braking in which suspension pitch rebound (+ax) is expected. */
    private static final long REBOUND_WINDOW_MS = 2_500L;
    private static long lastEmergBrakeMs;
    private static long lastStrongBrakeMs;
    /** A jolt second that could be the start of hard braking; decided by the next second. */
    private static HeldJolt heldJolt;
    /** The brake pedal was pressed at some sample of the second being
     * summed: the pedal at the flush alone misses braking that ends inside
     * the second. Sensor thread only. */
    private static boolean brakeInWindow;

    private static final class HeldJolt {
        final long ms;
        final ImuFilter.Summary s;
        final Float speedKmh;
        final Float driveKw;
        final Integer brake;
        final Integer cruise;
        final LocationHub.Fix fix;
        final String sensitivity;
        final boolean recentBraking;
        final String waveform;

        HeldJolt(long ms, ImuFilter.Summary s, Float speedKmh, Float driveKw, Integer brake,
                 Integer cruise, LocationHub.Fix fix, String sensitivity,
                 boolean recentBraking, String waveform) {
            this.ms = ms;
            this.s = s;
            this.speedKmh = speedKmh;
            this.driveKw = driveKw;
            this.brake = brake;
            this.cruise = cruise;
            this.fix = fix;
            this.sensitivity = sensitivity;
            this.recentBraking = recentBraking;
            this.waveform = waveform;
        }
    }

    /** Jolt sensitivity presets stored in Prefs ("off", "low", "medium", "high"). */
    public static final String JOLT_OFF = "off";
    public static final String JOLT_LOW = "low";
    public static final String JOLT_MEDIUM = "medium";
    public static final String JOLT_HIGH = "high";

    /** Returns {zThresholdG, horizThresholdG} for a sensitivity level, or null if off. Pure. */
    public static float[] joltThresholds(String sensitivity) {
        if (JOLT_OFF.equals(sensitivity)) return null;
        if (JOLT_LOW.equals(sensitivity)) return new float[]{1.10f, 0.95f};
        if (JOLT_HIGH.equals(sensitivity)) return new float[]{0.65f, 0.55f};
        return new float[]{JOLT_PEAK_Z_G, JOLT_PEAK_HORIZ_G};
    }

    /** Hub keys: the largest acceleration of the last second on each car axis,
     * in g, 0.1 g steps (Float). Only while driving with CAN live. */
    public static final String VERT_G = "imu.vert_g";
    public static final String LONG_G = "imu.long_g";
    public static final String LAT_G = "imu.lat_g";
    public static final String[] KEYS = {VERT_G, LONG_G, LAT_G};

    /** Instantaneous calibrated car-frame acceleration in g (+fwd, +right, +up). */
    public interface Listener { void onImu(float axG, float ayG, float azG); }

    private static final ImuFilter FILTER = new ImuFilter();
    private static final ImuSummaryLog LOG = new ImuSummaryLog();
    private static final DriveScorer TRIP_SCORER = new DriveScorer();
    private static final DriveScorer VALET_SCORER = new DriveScorer();

    // Per-route-point (~5 s / 25 m) vertical roughness accumulator.
    private static final Object SEG_LOCK = new Object();
    private static double segSumSqZ;
    private static float segPeakAbsZ;
    private static int segCount;

    private static volatile Context app;
    private static volatile Listener liveListener;
    private static boolean started;
    private static HandlerThread thread;
    private static Handler handler;
    private static SensorManager sensorManager;
    private static Sensor accel;
    private static boolean registered;
    private static int registeredBatchUs = -1;
    private static long lastSummaryMs;
    private static boolean savedCalZ, savedCalXy;

    // The sensor that stays silent after a sleep (ImuStall). All on the imu
    // thread, on SystemClock.elapsedRealtime(); 0 = never.
    private static final String HELPER_WAKE = "com.geely.modehelper.SENSOR_WAKE";
    private static final long STALL_CHECK_MS = 10_000L;
    private static long listeningSinceMs, lastSampleMs, lastWakeMs, awaitingWakeMs;
    private static int wakesThisDrive;

    private ImuHub() {}

    /** True when the head unit has the motion sensor the impact detection
     * reads. Screens hide the impact settings without it. */
    public static boolean hasSensor(Context ctx) {
        if (ctx == null) return false;
        SensorManager sm = (SensorManager) ctx.getSystemService(Context.SENSOR_SERVICE);
        return sm != null && sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null;
    }

    /** Idempotent; called once from DriveMemApplication.onCreate(). */
    public static synchronized void ensureStarted(Context ctx) {
        if (started || ctx == null) return;
        started = true;
        app = ctx.getApplicationContext();
        sensorManager = (SensorManager) app.getSystemService(Context.SENSOR_SERVICE);
        accel = sensorManager != null ? sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) : null;
        if (accel == null) {
            Log.i(TAG, "imu: no TYPE_ACCELEROMETER on this device");
            return;
        }
        String saved = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(PREF_BASIS, null);
        if (FILTER.restoreBasis(saved)) {
            savedCalZ = FILTER.isCalibratedZ();
            savedCalXy = FILTER.isCalibratedXy();
            Log.i(TAG, "imu: restored basis calZ=" + savedCalZ + " calXy=" + savedCalXy);
        }
        thread = new HandlerThread("imu");
        thread.start();
        handler = new Handler(thread.getLooper());
        CarState.addListener(parked -> {
            if (handler != null) handler.post(ImuHub::syncRegistration);
        });
        com.geely.drivemem.car.EntityBus.subscribe(CanHub.LIVE, (key, r) -> {
            if (handler != null) handler.post(ImuHub::syncRegistration);
        });
        handler.post(ImuHub::syncRegistration);
    }

    /** Out of Park and the CAN reader is live (hub key can.live). */
    private static boolean wantActive() {
        if (CarState.isParked()) return false;
        CarActor a = CarActor.get();
        if (a == null) return false;
        CarActor.Reading r = a.get(CanHub.LIVE);
        return r != null && r.status == CarActor.Reading.Status.OK
            && r.value instanceof Number && ((Number) r.value).intValue() != 0;
    }

    private static void syncRegistration() { syncRegistration(wantActive()); }

    /** Registers the live UI consumer (e.g. ComfortActivity -> VaporArtView). */
    public static void setListener(Listener l) {
        liveListener = l;
        Handler h = handler;
        if (h != null) h.post(ImuHub::syncRegistration);
    }

    /** Clears the live UI consumer only if it is still {@code l}. */
    public static synchronized void clearListener(Listener l) {
        if (liveListener == l) {
            liveListener = null;
            Handler h = handler;
            if (h != null) h.post(ImuHub::syncRegistration);
        }
    }

    /** Resets trip scoring & route-segment accumulators when a new trip opens. */
    public static void startTrip() {
        TRIP_SCORER.reset();
        resetRouteSegment();
    }

    /** Finalizes and resets the open trip's Road & Driver scores (null if too short). */
    public static DriveScorer.Snapshot endTrip(double distanceKm) {
        resetRouteSegment();
        return TRIP_SCORER.finish(distanceKm, DriveScorer.TRIP_MIN_MOVING_S);
    }

    /** Non-destructive checkpoint of the open trip's score (null if too short). */
    public static DriveScorer.Snapshot snapshotTrip(double distanceKm) {
        return TRIP_SCORER.snapshot(distanceKm, DriveScorer.TRIP_MIN_MOVING_S);
    }

    /** Resets the Valet interval's Driver score accumulator. */
    public static void startValet() {
        VALET_SCORER.reset();
    }

    /** Non-destructive checkpoint of the active Valet interval's score (null if too short). */
    public static DriveScorer.Snapshot snapshotValet(double distanceKm) {
        return VALET_SCORER.snapshot(distanceKm, DriveScorer.VALET_MIN_MOVING_S);
    }

    /** Finalizes and resets the Valet interval's score (null if too short). */
    public static DriveScorer.Snapshot endValet(double distanceKm) {
        return VALET_SCORER.finish(distanceKm, DriveScorer.VALET_MIN_MOVING_S);
    }

    /** Drains {rmsZ, peakAbsZ} in m/s^2 accumulated since the last route point, or null. */
    public static float[] drainRouteSegment() {
        synchronized (SEG_LOCK) {
            if (segCount < 5) {
                segSumSqZ = 0; segPeakAbsZ = 0f; segCount = 0;
                return null;
            }
            float rms = (float) Math.sqrt(segSumSqZ / segCount);
            float peak = segPeakAbsZ;
            segSumSqZ = 0; segPeakAbsZ = 0f; segCount = 0;
            return new float[]{rms, peak};
        }
    }

    private static void resetRouteSegment() {
        synchronized (SEG_LOCK) {
            segSumSqZ = 0; segPeakAbsZ = 0f; segCount = 0;
        }
    }

    private static void syncRegistration(boolean wantActive) {
        if (sensorManager == null || accel == null || handler == null) return;
        int wantBatchUs = (liveListener != null) ? 0 : BG_BATCH_US;
        if (!wantActive) {
            if (registered) {
                sensorManager.unregisterListener(SENSOR_LISTENER);
                registered = false;
                registeredBatchUs = -1;
                handler.removeCallbacks(STALL_CHECK);
                listeningSinceMs = 0L;
                wakesThisDrive = 0;
                lastStrongBrakeMs = 0L;
                flushSummary(System.currentTimeMillis());
                releaseHeldJolt(System.currentTimeMillis(), 0L);   // no next second will decide it
                LOG.close();
                Listener l = liveListener;
                if (l != null) l.onImu(0f, 0f, 0f);
                publish(0f, 0f, 0f);
                com.geely.drivemem.car.CruiseHub.unregister(CarActor.get());
                Log.i(TAG, "imu: paused (parked or no CAN)");
            }
            return;
        }
        if (registered && registeredBatchUs == wantBatchUs) return;
        if (registered) {
            sensorManager.unregisterListener(SENSOR_LISTENER);
            registered = false;
        } else {
            FILTER.onResumeStream();
            lastSummaryMs = System.currentTimeMillis();
            listeningSinceMs = android.os.SystemClock.elapsedRealtime();
        }
        boolean ok = sensorManager.registerListener(
            SENSOR_LISTENER, accel, SAMPLING_PERIOD_US, wantBatchUs, handler);
        registered = ok;
        registeredBatchUs = ok ? wantBatchUs : -1;
        handler.removeCallbacks(STALL_CHECK);
        if (ok) {
            handler.postDelayed(STALL_CHECK, STALL_CHECK_MS);
            // The cruise state is read only while this stream runs.
            com.geely.drivemem.car.CruiseHub.register(CarActor.get());
        } else {
            listeningSinceMs = 0L;
        }
        Log.i(TAG, "imu: registered 16Hz batch=" + wantBatchUs + "us ok=" + ok);
    }

    private static final SensorEventListener SENSOR_LISTENER = new SensorEventListener() {
        @Override public void onSensorChanged(android.hardware.SensorEvent e) {
            if (e.sensor.getType() != Sensor.TYPE_ACCELEROMETER) return;
            onSampleSeen(android.os.SystemClock.elapsedRealtime());
            // No fresh speed, no sample: an old speed would spoil the calibration.
            Float speedKmh = CanEnergyReader.liveSpeedKmh();
            if (speedKmh == null) {
                // No summary comes without a speed: a held jolt is not left waiting.
                releaseHeldJolt(System.currentTimeMillis(), 2 * SUMMARY_INTERVAL_MS);
                return;
            }
            Integer pedal = readCachedBrake();
            if (pedal != null && pedal == 1) brakeInWindow = true;
            FILTER.onSpeedKmh(speedKmh, e.timestamp);
            FILTER.onAccel(e.values[0], e.values[1], e.values[2], e.timestamp, speedKmh);

            if (speedKmh >= DriveScorer.MIN_SPEED_KMH) {
                float az = FILTER.az();
                float absAz = Math.abs(az);
                synchronized (SEG_LOCK) {
                    segSumSqZ += (double) az * az;
                    if (absAz > segPeakAbsZ) segPeakAbsZ = absAz;
                    segCount++;
                }
            }

            Listener l = liveListener;
            if (l != null) {
                l.onImu(FILTER.axG(), FILTER.ayG(), FILTER.azG());
            }

            long nowMs = System.currentTimeMillis();
            if (lastSummaryMs == 0L) {
                lastSummaryMs = nowMs;
            } else if (nowMs - lastSummaryMs >= SUMMARY_INTERVAL_MS) {
                flushSummary(nowMs);
                lastSummaryMs = nowMs;
            }
        }

        @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}
    };

    /** Every sample, with or without a speed: the sensor is alive. After a
     * hole in the stream (a sensor that was woken) the filter starts fresh,
     * as it does after Park. */
    private static void onSampleSeen(long upMs) {
        if (ImuStall.afterGap(upMs, lastSampleMs)) {
            FILTER.onResumeStream();
            lastSummaryMs = System.currentTimeMillis();
        }
        lastSampleMs = upMs;
        if (awaitingWakeMs > 0L) {
            note("motion sensor: data back " + (upMs - awaitingWakeMs) / 1000 + " s after the wake request");
            awaitingWakeMs = 0L;
        }
    }

    // While listening: no sample for ImuStall.SILENT_MS means the sensor did
    // not come back from the head unit's sleep. ModeHelper restarts the chip.
    private static final Runnable STALL_CHECK = new Runnable() {
        @Override public void run() {
            if (!registered || handler == null) return;
            long up = android.os.SystemClock.elapsedRealtime();
            if (ImuStall.shouldWake(up, listeningSinceMs, lastSampleMs, lastWakeMs, wakesThisDrive)) {
                lastWakeMs = up;
                wakesThisDrive++;
                requestWake(up);
            }
            handler.postDelayed(this, STALL_CHECK_MS);
        }
    };

    private static void requestWake(long upMs) {
        final Context c = app;
        final Handler h = handler;
        if (c == null || h == null) return;
        final long silentS = (upMs - Math.max(listeningSinceMs, lastSampleMs)) / 1000;
        android.content.BroadcastReceiver back = new android.content.BroadcastReceiver() {
            @Override public void onReceive(Context ctx, android.content.Intent r) {
                // No result data: no ModeHelper, or one older than this command.
                String code = getResultData();
                if (code == null) code = "no_helper";
                android.os.Bundle b = getResultExtras(false);
                String chip = b != null && b.containsKey("stuck")
                    ? (b.getBoolean("stuck") ? ", chip log: stuck" : ", chip log: not stuck") : "";
                if (!"ok".equals(code)) awaitingWakeMs = 0L;
                note("motion sensor: no data for " + silentS + " s while driving, wake request: " + code + chip);
            }
        };
        // Set now: the samples can be back before the answer is.
        awaitingWakeMs = upMs;
        try {
            c.sendOrderedBroadcast(
                com.geely.drivemem.controls.HelperProof.attach(c,
                    new android.content.Intent(HELPER_WAKE).setPackage(com.geely.drivemem.net.Updater.HELPER_PKG)),
                null, back, h, android.app.Activity.RESULT_CANCELED, null, null);
        } catch (Throwable t) {
            awaitingWakeMs = 0L;
            Log.w(TAG, "imu: wake request: " + t);
        }
    }

    /** One line in files/car-events.log (and logcat). */
    private static void note(String line) {
        Context c = app;
        if (c != null) com.geely.drivemem.car.LockEventLog.write(c, line);
        else Log.i(TAG, line);
    }

    private static void flushSummary(long nowMs) {
        Context c = app;
        if (c == null) return;
        ImuFilter.Summary s = FILTER.drainWindow();
        if (s == null) {
            releaseHeldJolt(nowMs, 2 * SUMMARY_INTERVAL_MS);
            return;
        }
        maybePersistBasis(c, s.calZ, s.calXy);
        Float speedKmh = CanEnergyReader.liveSpeedKmh();
        Float driveKw = CanEnergyReader.liveDriveKw();
        publish(s.peakZ / ImuFilter.G, s.peakX / ImuFilter.G, s.peakY / ImuFilter.G);
        Integer brake = brakeInWindow ? Integer.valueOf(1) : readCachedBrake();
        brakeInWindow = false;
        if (speedKmh != null) {
            TRIP_SCORER.addSecond(s, speedKmh, driveKw, brake);
            if (ValetSession.isActive(c)) {
                VALET_SCORER.addSecond(s, speedKmh, driveKw, brake);
            }
        }
        LocationHub.Fix fix = LocationHub.get(c);
        Integer cruise = com.geely.drivemem.car.CruiseHub.latest();
        LOG.write(c, nowMs, s, speedKmh, driveKw, brake, cruise, fix);
        String sens = com.geely.drivemem.util.Prefs.getDiaryJoltSensitivity(c);
        boolean recentBraking = lastStrongBrakeMs > 0L && (nowMs - lastStrongBrakeMs) <= REBOUND_WINDOW_MS;
        HeldJolt was = heldJolt;
        heldJolt = null;
        int d = joltDecision(was != null, s, speedKmh, sens, brake, driveKw, recentBraking);
        if ((d & FIRE_HELD) != 0) {
            fireJolt(c, was.ms, was.s, was.speedKmh, was.driveKw, was.brake,
                was.cruise, was.fix, was.sensitivity, was.recentBraking, was.waveform);
        }
        if ((d & HOLD_NOW) != 0) {
            heldJolt = new HeldJolt(nowMs, s, speedKmh, driveKw, brake, cruise, fix,
                sens, recentBraking, FILTER.snapshotWaveform());
        }
        boolean emergBrake = shouldTriggerEmergencyBrake(s, speedKmh, brake, driveKw);
        if ((d & FIRE_NOW) != 0) {
            fireJolt(c, nowMs, s, speedKmh, driveKw, brake, cruise, fix,
                sens, recentBraking, FILTER.snapshotWaveform());
        } else if (emergBrake || isNotableHardBrake(s, speedKmh, sens, brake, driveKw)) {
            recordBrakingEvent(c, nowMs, s, speedKmh, driveKw, brake, cruise, fix,
                sens, recentBraking, emergBrake, FILTER.snapshotWaveform());
        }
        // Update recent-braking tracker AFTER evaluating this window so a hard stop
        // in Second 1 marks Second 2 as rebound-eligible.
        if (s.minX / ImuFilter.G <= REBOUND_PRIOR_BRAKE_G
                || (isBrakingActive(s, brake, driveKw) && s.meanX / ImuFilter.G <= -0.25f)) {
            lastStrongBrakeMs = nowMs;
        }
    }

    /** A held jolt waits for the next second to decide it. When that second
     * does not come (the speed signal went, the stream paused), it was a
     * hit: recorded once it is minAgeMs old, with its own time. */
    private static void releaseHeldJolt(long nowMs, long minAgeMs) {
        HeldJolt was = heldJolt;
        Context c = app;
        if (was == null || c == null || nowMs - was.ms < minAgeMs) {
            return;
        }
        heldJolt = null;
        fireJolt(c, was.ms, was.s, was.speedKmh, was.driveKw, was.brake,
            was.cruise, was.fix, was.sensitivity, was.recentBraking, was.waveform);
    }

    private static void recordBrakingEvent(Context c, long nowMs, ImuFilter.Summary s,
                                           Float speedKmh, Float driveKw, Integer brake,
                                           Integer cruise, LocationHub.Fix fix, String sensitivity,
                                           boolean recentBraking, boolean emergBrake, String waveform) {
        EventLearner.Prediction pred = classifyEvent(
            s, speedKmh, brake, driveKw, recentBraking, false, emergBrake, SensorEventStore.learner());
        SensorEvent.Features feat = SensorEvent.Features.fromSummary(s, speedKmh, brake, driveKw);
        SensorEvent ev = new SensorEvent(
            0L, java.util.UUID.randomUUID().toString(), nowMs, SensorEvent.SOURCE_IMU,
            pred.predictedLabel, pred.usedLearner ? pred.confidence : null,
            null, null, false, null, sensitivity,
            CarDiary.latestOdometerKm(c),
            fix != null ? fix.lat : null,
            fix != null ? fix.lon : null,
            cruise, feat, waveform, null, nowMs);
        SensorEventStore.record(c, ev);

        if (emergBrake && com.geely.drivemem.util.Prefs.getDashcamBrakeTrigger(c)
                && nowMs - lastEmergBrakeMs >= EMERG_BRAKE_COOLDOWN_MS) {
            lastEmergBrakeMs = nowMs;
            float brakeG = Math.abs(s.peakX / ImuFilter.G);
            Log.i(TAG, String.format(java.util.Locale.US,
                "imu: emergency brake detected peakX=%.2fg meanX=%.2fg speed=%.0fkm/h cruise=%s",
                s.peakX / ImuFilter.G, s.meanX / ImuFilter.G, speedKmh, cruise));
            DashEvents.triggerEvent(c, "brake",
                String.format(java.util.Locale.US, "EMERGENCY BRAKE %.1fg", brakeG) + cruiseCue(cruise), nowMs);
        }
    }

    private static void fireJolt(Context c, long nowMs, ImuFilter.Summary s, Float speedKmh,
                                 Float driveKw, Integer brake, Integer cruise, LocationHub.Fix fix,
                                 String sensitivity, boolean recentBraking, String waveform) {
        float zG = s.peakZ / ImuFilter.G;
        float xG = s.peakX / ImuFilter.G;
        float yG = s.peakY / ImuFilter.G;
        float rmsZG = s.rmsZ / ImuFilter.G;
        float jerkZGs = s.peakJerkZ / ImuFilter.G;
        String dir = classifyEventDirection(s, brake, driveKw, recentBraking);
        boolean emergBrake = shouldTriggerEmergencyBrake(s, speedKmh, brake, driveKw);
        EventLearner.Prediction pred = classifyEvent(
            s, speedKmh, brake, driveKw, recentBraking, true, emergBrake, SensorEventStore.learner());
        SensorEvent.Features feat = SensorEvent.Features.fromSummary(s, speedKmh, brake, driveKw);
        float maxG = feat.maxG();
        Log.i(TAG, String.format(java.util.Locale.US,
            "imu: event detected class=%s conf=%.2f dir=%s z=%.2fg jerkZ=%.1fg/s rmsZ=%.2fg x=%.2fg y=%.2fg pulse=%d speed=%.0fkm/h cruise=%s",
            pred.predictedLabel, pred.confidence, dir, zG, jerkZGs, rmsZG, xG, yG,
            s.pulseSamples, speedKmh, cruise));
        SensorEvent ev = new SensorEvent(
            0L, java.util.UUID.randomUUID().toString(), nowMs, SensorEvent.SOURCE_IMU,
            pred.predictedLabel, pred.usedLearner ? pred.confidence : null,
            dir, null, false, null, sensitivity,
            CarDiary.latestOdometerKm(c),
            fix != null ? fix.lat : null,
            fix != null ? fix.lon : null,
            cruise, feat, waveform, null, nowMs);
        SensorEventStore.record(c, ev);

        // Learned benign normal driving / speed bumps are recorded quietly without
        // firing a dashcam impact alarm (guardrail events are always POSSIBLE_IMPACT).
        if (pred.predictedLabel == SensorEvent.PredictedLabel.NORMAL_DRIVING
                || pred.predictedLabel == SensorEvent.PredictedLabel.SPEED_BUMP) {
            return;
        }
        if (pred.predictedLabel == SensorEvent.PredictedLabel.HARD_BRAKE
                || pred.predictedLabel == SensorEvent.PredictedLabel.EMERGENCY_BRAKE) {
            if (emergBrake && com.geely.drivemem.util.Prefs.getDashcamBrakeTrigger(c)
                    && nowMs - lastEmergBrakeMs >= EMERG_BRAKE_COOLDOWN_MS) {
                lastEmergBrakeMs = nowMs;
                DashEvents.triggerEvent(c, "brake",
                    String.format(java.util.Locale.US, "EMERGENCY BRAKE %.1fg", Math.abs(xG)) + cruiseCue(cruise), nowMs);
            }
            return;
        }
        String cue;
        if ("bump".equals(dir)) {
            cue = String.format(java.util.Locale.US, "BUMP %.1fg", maxG);
        } else if (pred.predictedLabel == SensorEvent.PredictedLabel.POSSIBLE_IMPACT) {
            cue = String.format(java.util.Locale.US, "IMPACT %s %.1fg", dir.toUpperCase(java.util.Locale.US), maxG);
        } else {
            cue = String.format(java.util.Locale.US, "JOLT %s %.1fg", dir.toUpperCase(java.util.Locale.US), maxG);
        }
        DashEvents.triggerEvent(c, "jolt_" + dir, cue + cruiseCue(cruise), nowMs);
    }

    static final int FIRE_HELD = 1, FIRE_NOW = 2, HOLD_NOW = 4;

    /** Legacy 5-arg entry point preserved for tests. */
    static int joltDecision(boolean held, ImuFilter.Summary s, Float speedKmh, String sensitivity, Integer brake) {
        return joltDecision(held, s, speedKmh, sensitivity, brake, null, false);
    }

    /** Pure: what to do with this second, and with a jolt second held from
     * the second before (see {@link #isBrakeStart}). */
    static int joltDecision(boolean held, ImuFilter.Summary s, Float speedKmh, String sensitivity,
                            Integer brake, Float driveKw, boolean recentBraking) {
        float[] th = joltThresholds(sensitivity);
        if (th == null) {
            return 0;
        }
        if (held && brakeGoesOn(s, th, brake, driveKw)) {
            return 0;
        }
        boolean jolt = shouldTriggerJolt(s, speedKmh, sensitivity, brake, driveKw, recentBraking);
        boolean start = jolt && isBrakeStart(s, th, brake, driveKw);
        int d = 0;
        if (held && !jolt) {
            d |= FIRE_HELD;
        }
        if (start) {
            d |= HOLD_NOW;
        } else if (jolt) {
            d |= FIRE_NOW;
        }
        return d;
    }

    /** Pure: true when brakes or regen/AEB deceleration are active in this window. */
    public static boolean isBrakingActive(ImuFilter.Summary s, Integer brake, Float driveKw) {
        if (brake != null && brake == 1) {
            return true;
        }
        if (driveKw != null && Float.isFinite(driveKw) && driveKw <= REGEN_BRAKE_MAX_KW) {
            return true;
        }
        return s != null && Float.isFinite(s.canDvDt) && s.canDvDt <= CAN_DECEL_AEB_MPS2
            && (s.meanX / ImuFilter.G) <= -0.35f
            && (s.peakJerkX / ImuFilter.G) < BRAKE_MAX_JERK_X_GS;
    }

    /** Pure: true when the longitudinal (-ax) deceleration in this window is explained
     * by braking (sustained pedal brake, short sharp brake stab confirmed by pulse width
     * / CAN dv/dt, or strong regen / AEB braking). Evaluated independently of vertical
     * bumps so braking over a pothole is classified as a bump rather than a front impact. */
    public static boolean isLongitudinalBraking(ImuFilter.Summary s, Integer brake, Float driveKw) {
        if (s == null || !s.calXy) {
            return false;
        }
        if (!isBrakingActive(s, brake, driveKw)) {
            return false;
        }
        float xG = s.peakX / ImuFilter.G;
        if (xG >= 0f || xG < -PEDAL_BRAKE_MAX_G) {
            return false;
        }
        float jerkXGs = s.peakJerkX / ImuFilter.G;
        if (jerkXGs >= BRAKE_MAX_JERK_X_GS) {
            return false;
        }
        // 1. Classic sustained braking across the second.
        if (s.meanX <= s.peakX * PEDAL_BRAKE_MIN_MEAN_RATIO) {
            return true;
        }
        float meanXG = s.meanX / ImuFilter.G;
        boolean hasDv = Float.isFinite(s.canDvDt);
        // 2. Short sharp brake stab (< ~1 s): multi-sample pulse (~190+ ms) consistent with CAN speed drop.
        if (s.pulseSamples >= BRAKE_STAB_MIN_PULSE_SAMPLES && meanXG <= -0.20f
                && (!hasDv || s.canDvDt <= CAN_DECEL_BRAKE_MPS2)) {
            return true;
        }
        // 3. Strong CAN-confirmed deceleration stab (wheel speed dropped markedly in sync with braking).
        return hasDv && s.canDvDt <= CAN_DECEL_AEB_MPS2 && meanXG <= -0.22f
            && (s.pulseSamples == 0 || s.pulseSamples >= 2);
    }

    /** Pure: true when a positive (+ax) peak is hard-stop nose-dive suspension rebound
     * rather than a rear-end collision. */
    public static boolean isStopRebound(ImuFilter.Summary s, Integer brake, Float driveKw,
                                        boolean recentBraking) {
        if (s == null || !s.calXy) {
            return false;
        }
        float xG = s.peakX / ImuFilter.G;
        if (xG <= 0f || xG > PEDAL_BRAKE_MAX_G) {
            return false;
        }
        if ((s.peakJerkX / ImuFilter.G) >= BRAKE_MAX_JERK_X_GS) {
            return false;
        }
        boolean hadBraking = recentBraking || (s.minX / ImuFilter.G) <= REBOUND_PRIOR_BRAKE_G;
        if (!hadBraking) {
            return false;
        }
        if (Float.isFinite(s.canDvDt)) {
            return s.canDvDt <= 0.6f;
        }
        return (s.meanX / ImuFilter.G) <= 0.20f;
    }

    /** Pure: true when lateral acceleration during braking is a sustained corner/swerve
     * rather than a sharp side impact spike. */
    public static boolean isSustainedTurn(ImuFilter.Summary s, float[] th) {
        if (s == null || th == null || !s.calXy) {
            return false;
        }
        float absYG = Math.abs(s.peakY) / ImuFilter.G;
        if (absYG < th[1] || absYG > TURN_MAX_LAT_G) {
            return false;
        }
        return Math.abs(s.meanY) >= Math.abs(s.peakY) * TURN_MIN_MEAN_RATIO;
    }

    /** Pure: true when a non-jolt braking second is strong enough to log quietly
     * in the Sensor Events inbox as a hard deceleration. */
    public static boolean isNotableHardBrake(ImuFilter.Summary s, Float speedKmh, String sensitivity,
                                             Integer brake, Float driveKw) {
        float[] th = joltThresholds(sensitivity);
        if (th == null || s == null || !s.calZ || !s.calXy) {
            return false;
        }
        if (speedKmh == null || !Float.isFinite(speedKmh) || speedKmh < JOLT_MIN_SPEED_KMH) {
            return false;
        }
        return isLongitudinalBraking(s, brake, driveKw)
            && Math.abs(s.peakX) / ImuFilter.G >= th[1];
    }

    /** Pure: direction of a jolt after accounting for longitudinal braking so
     * braking over a pothole reports "bump" instead of "front". */
    public static String classifyEventDirection(ImuFilter.Summary s, Integer brake,
                                                Float driveKw, boolean recentBraking) {
        if (s == null) {
            return "bump";
        }
        boolean xExplained = isLongitudinalBraking(s, brake, driveKw)
            || isStopRebound(s, brake, driveKw, recentBraking);
        if (xExplained) {
            float absZ = Math.abs(s.peakZ);
            float absY = Math.abs(s.peakY);
            if (!s.calXy || absZ >= absY) {
                return "bump";
            }
            return s.peakY > 0f ? "left" : "right";
        }
        return ImuFilter.classifyImpactDirection(s);
    }

    /** Pure: tentative non-definitive event classification combining physics baseline
     * with the on-device learner and hard safety guardrails. */
    public static EventLearner.Prediction classifyEvent(
            ImuFilter.Summary s, Float speedKmh, Integer brake, Float driveKw,
            boolean recentBraking, boolean isJolt, boolean isEmergencyBrake, EventLearner learner) {
        SensorEvent.Features feat = SensorEvent.Features.fromSummary(s, speedKmh, brake, driveKw);
        SensorEvent.PredictedLabel physicsLabel;
        if (EventLearner.hitsSafetyGuardrail(feat)) {
            physicsLabel = SensorEvent.PredictedLabel.POSSIBLE_IMPACT;
        } else if (!isJolt) {
            physicsLabel = isEmergencyBrake
                ? SensorEvent.PredictedLabel.EMERGENCY_BRAKE
                : SensorEvent.PredictedLabel.HARD_BRAKE;
        } else {
            String dir = classifyEventDirection(s, brake, driveKw, recentBraking);
            if ("bump".equals(dir)) {
                boolean smoothLowSpeedBump = feat.peakJerkZGs < 10.0f
                    && feat.pulseSamples >= 4
                    && speedKmh != null && speedKmh <= 35.0f
                    && Math.abs(feat.peakZG) < 1.05f;
                physicsLabel = smoothLowSpeedBump
                    ? SensorEvent.PredictedLabel.SPEED_BUMP
                    : SensorEvent.PredictedLabel.SHARP_BUMP;
            } else if (feat.maxG() >= 1.45f) {
                physicsLabel = SensorEvent.PredictedLabel.POSSIBLE_IMPACT;
            } else {
                physicsLabel = SensorEvent.PredictedLabel.SUDDEN_JOLT;
            }
        }
        EventLearner active = learner != null ? learner : EventLearner.EMPTY;
        return active.resolveWithBaseline(feat, physicsLabel);
    }

    /** Pure: the second could be the start of hard braking (legacy 3-arg overload). */
    public static boolean isBrakeStart(ImuFilter.Summary s, float[] th, Integer brake) {
        return isBrakeStart(s, th, brake, null);
    }

    /** Pure: the second could be the start of hard braking. It has all of
     * {@link #isPedalBrake} but the hold: pedal or regen/AEB active, backward push
     * the tyres can give, and no un-explained vertical or sharp lateral hit. */
    public static boolean isBrakeStart(ImuFilter.Summary s, float[] th, Integer brake, Float driveKw) {
        if (s == null || th == null || !s.calXy) {
            return false;
        }
        if (!isBrakingActive(s, brake, driveKw)) {
            return false;
        }
        float xG = s.peakX / ImuFilter.G;
        if (xG >= 0f || xG < -PEDAL_BRAKE_MAX_G) {
            return false;
        }
        boolean zClear = Math.abs(s.peakZ) / ImuFilter.G < th[0];
        boolean yClear = Math.abs(s.peakY) / ImuFilter.G < th[1] || isSustainedTurn(s, th);
        return zClear && yClear;
    }

    /** Pure: the braking goes on in this second (legacy 3-arg overload). */
    public static boolean brakeGoesOn(ImuFilter.Summary s, float[] th, Integer brake) {
        return brakeGoesOn(s, th, brake, null);
    }

    /** Pure: the braking goes on in this second: brake/regen active, mean backward
     * push of {@link #PEDAL_BRAKE_GOES_ON_G} or more (or CAN deceleration confirming
     * ongoing braking), within tyre limits, nothing sharp to the side or up. */
    public static boolean brakeGoesOn(ImuFilter.Summary s, float[] th, Integer brake, Float driveKw) {
        if (s == null || th == null || !s.calXy) {
            return false;
        }
        if (!isBrakingActive(s, brake, driveKw)) {
            return false;
        }
        boolean sustainedX = s.meanX / ImuFilter.G <= -PEDAL_BRAKE_GOES_ON_G;
        boolean canSlowing = Float.isFinite(s.canDvDt) && s.canDvDt <= CAN_DECEL_BRAKE_MPS2
            && s.meanX / ImuFilter.G <= -0.15f;
        if (!sustainedX && !canSlowing) {
            return false;
        }
        if (Math.abs(s.peakX) / ImuFilter.G > PEDAL_BRAKE_MAX_G) {
            return false;
        }
        boolean zClear = Math.abs(s.peakZ) / ImuFilter.G < th[0];
        boolean yClear = Math.abs(s.peakY) / ImuFilter.G < th[1] || isSustainedTurn(s, th);
        return zClear && yClear;
    }

    /** Pure emergency-braking detector (legacy 3-arg overload). */
    public static boolean shouldTriggerEmergencyBrake(ImuFilter.Summary s, Float speedKmh, Integer brake) {
        return shouldTriggerEmergencyBrake(s, speedKmh, brake, null);
    }

    /** Pure emergency-braking detector: requires calibrated horizontal axis,
     * speed >= 15 km/h, active braking (brake pedal, strong regen, or CAN AEB decel),
     * and strong deceleration. */
    public static boolean shouldTriggerEmergencyBrake(ImuFilter.Summary s, Float speedKmh,
                                                      Integer brake, Float driveKw) {
        if (s == null || !s.calZ || !s.calXy) {
            return false;
        }
        if (speedKmh == null || !Float.isFinite(speedKmh) || speedKmh < EMERG_BRAKE_MIN_SPEED_KMH) {
            return false;
        }
        if (!isBrakingActive(s, brake, driveKw)) {
            return false;
        }
        return (s.peakX / ImuFilter.G) <= EMERG_BRAKE_PEAK_X_G
            || (s.meanX / ImuFilter.G) <= EMERG_BRAKE_MEAN_X_G;
    }

    /** Pure jolt detector for Car Diary pending incident queue (default medium sensitivity). */
    public static boolean shouldTriggerJolt(ImuFilter.Summary s, Float speedKmh) {
        return shouldTriggerJolt(s, speedKmh, JOLT_MEDIUM);
    }

    /** The end of an event cue: says when cruise control was on. Pure. */
    public static String cruiseCue(Integer cruise) {
        return com.geely.drivemem.car.CruiseHub.isOn(cruise) ? " CRUISE ON" : "";
    }

    /** The jolt detector that knows the brake pedal (legacy 4-arg overload). */
    public static boolean shouldTriggerJolt(ImuFilter.Summary s, Float speedKmh, String sensitivity, Integer brake) {
        return shouldTriggerJolt(s, speedKmh, sensitivity, brake, null, false);
    }

    /** Full physics jolt detector accounting for pedal braking, short brake stabs,
     * regen/AEB braking, sustained cornering while braking, and hard-stop suspension
     * rebound, while preserving hard safety guardrails for unmistakable high-G impacts. */
    public static boolean shouldTriggerJolt(ImuFilter.Summary s, Float speedKmh, String sensitivity,
                                            Integer brake, Float driveKw, boolean recentBraking) {
        if (!shouldTriggerJolt(s, speedKmh, sensitivity)) {
            return false;
        }
        float[] th = joltThresholds(sensitivity);
        if (th == null) {
            return false;
        }
        SensorEvent.Features feat = SensorEvent.Features.fromSummary(s, speedKmh, brake, driveKw);
        if (EventLearner.hitsSafetyGuardrail(feat)) {
            return true;
        }
        float absZG = Math.abs(s.peakZ) / ImuFilter.G;
        float absXG = Math.abs(s.peakX) / ImuFilter.G;
        float absYG = Math.abs(s.peakY) / ImuFilter.G;

        boolean zTriggers = absZG >= th[0];
        boolean xExplained = isLongitudinalBraking(s, brake, driveKw)
            || isStopRebound(s, brake, driveKw, recentBraking);
        boolean xTriggers = absXG >= th[1] && !xExplained;
        boolean yExplained = isBrakingActive(s, brake, driveKw) && isSustainedTurn(s, th);
        boolean yTriggers = absYG >= th[1] && !yExplained;

        return zTriggers || xTriggers || yTriggers;
    }

    /** Pure: true when the brakes alone explain the second, so it is braking
     * and not an impact. */
    public static boolean isPedalBrake(ImuFilter.Summary s, float[] th, Integer brake) {
        if (!isBrakeStart(s, th, brake, null)) {
            return false;
        }
        return isLongitudinalBraking(s, brake, null);
    }

    /** Pure jolt detector with configurable sensitivity preset ("off", "low", "medium", "high"). */
    public static boolean shouldTriggerJolt(ImuFilter.Summary s, Float speedKmh, String sensitivity) {
        float[] th = joltThresholds(sensitivity);
        if (th == null) return false;
        if (s == null || !s.calZ || speedKmh == null || !Float.isFinite(speedKmh)) return false;
        if (speedKmh < JOLT_MIN_SPEED_KMH) return false;
        float absZG = Math.abs(s.peakZ) / ImuFilter.G;
        float absXG = Math.abs(s.peakX) / ImuFilter.G;
        float absYG = Math.abs(s.peakY) / ImuFilter.G;
        return absZG >= th[0] || absXG >= th[1] || absYG >= th[1];
    }

    private static void maybePersistBasis(Context c, boolean calZ, boolean calXy) {
        if ((calZ && !savedCalZ) || (calXy && !savedCalXy)) {
            savedCalZ = calZ;
            savedCalXy = calXy;
            SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            p.edit().putString(PREF_BASIS, FILTER.serializeBasis()).apply();
            Log.i(TAG, "imu: saved calibrated basis calZ=" + calZ + " calXy=" + calXy);
        }
    }

    /** The hub's 1 Hz copy, in 0.1 g steps so road buzz does not republish. */
    private static void publish(float vertG, float longG, float latG) {
        CarActor a = CarActor.get();
        if (a == null) return;
        a.inject(VERT_G, quantize(vertG));
        a.inject(LONG_G, quantize(longG));
        a.inject(LAT_G, quantize(latG));
    }

    static float quantize(float g) {
        return Float.isFinite(g) ? Math.round(g * 10f) / 10f : 0f;
    }

    private static Integer readCachedBrake() {
        CarActor a = CarActor.get();
        if (a == null) return null;
        CarActor.Reading r = a.get(CanHub.BRAKE);
        if (r != null && r.status == CarActor.Reading.Status.OK && r.value instanceof Number) {
            return ((Number) r.value).intValue();
        }
        return null;
    }
}
