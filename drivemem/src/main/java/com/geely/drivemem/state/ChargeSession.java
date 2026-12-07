package com.geely.drivemem.state;

import com.geely.drivemem.R;

import com.geely.drivemem.car.CarAccess;
import com.geely.drivemem.car.CarActor;
import com.geely.drivemem.car.CarDb;
import com.geely.drivemem.car.EntityBus;
import com.geely.drivemem.car.SyncJournal;
import com.geely.drivemem.car.SyncUids;

import android.content.Context;
import android.content.SharedPreferences; // pii: allow (17-char identifier, not a VIN)
import android.database.Cursor;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;

/** Tracks one charging session at a time using CarActor's telemetry tick.
 * Bounded by 0->1 (start) and 1->0 (end) edge on the charging flag; integrates
 * charge_a, charge_v, and battery data from each tick between edges. Completed
 * sessions are stored in CarDb's charge_session table (migrated from legacy
 * flat file). readLog() provides access to charging history. */
public final class ChargeSession {
    static final String TAG = CarAccess.TAG;
    // Legacy flat file name (migration only; data now in CarDb.charge_session).
    static final String NAME = "charge.log";

    private static final ThreadLocal<SimpleDateFormat> FMT =
        ThreadLocal.withInitial(() -> new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US));

    public interface Listener { void onSession(Summary s); }
    private static volatile Listener listener;
    public static void setListener(Listener l) { listener = l; }

    private static volatile boolean subscribed = false;

    /** Subscribes to charging state and telemetry ticks; idempotent. */
    public static synchronized void ensureSubscribed(Context ctx) {
        if (subscribed) return;
        subscribed = true;
        Context app = ctx.getApplicationContext();
        recoverOpenSession(app);
        EntityBus.subscribe("car.is_charging", (key, reading) -> {
            if (reading.status != CarActor.Reading.Status.OK || !(reading.value instanceof Integer)) return;
            boolean charging = (Integer) reading.value == 1;
            onChargingEdge(app, charging);
        });
        EntityBus.subscribe("telemetry.tick", (key, reading) -> {
            if (reading.status == CarActor.Reading.Status.OK) {
                @SuppressWarnings("unchecked")
                Map<String, Object> data = (Map<String, Object>) reading.value;
                onTelemetryTick(app, data);
            }
        });
        CarState.ensureSubscribed();
        CarState.addListener(parked -> {
            if (!parked) onParkExit(app);
        });
    }

    // Live updates while a session is in progress — separate from Listener,
    // which only fires once, at the end. A card wanting to show "charging
    // now" subscribes here; onIdle() fires whenever there is no active
    // session, so the card knows to hide without waiting for a 1->0 edge it
    // may never see (e.g. cold app start with the car not charging).
    public interface ProgressListener {
        void onProgress(int socStart, int socNow, long startWallMs, long nowWallMs);
        default void onCompleted(Summary s) {}
        void onIdle();
    }
    private static volatile ProgressListener progressListener;
    public static void setProgressListener(ProgressListener l) { progressListener = l; }

    public static final class Summary {
        public final long id;
        public final long startWallMs, endWallMs;
        public final int socStart, socEnd;
        public final double kwh, avgPowerW, maxChargeV;
        public final int samples;
        public final double odoStart;   // km, -1 if unknown — for a future "km driven since" stat
        public final Double cost;       // nullable: user-inputted total cost in currency units
        public final boolean dismissed; // whether the user dismissed the dashboard card

        public Summary(long startWallMs, long endWallMs, int socStart, int socEnd,
                double kwh, double avgPowerW, int samples, double odoStart) {
            this(-1, startWallMs, endWallMs, socStart, socEnd, kwh, avgPowerW,
                Double.NaN, samples, odoStart, null, false);
        }

        public Summary(long id, long startWallMs, long endWallMs, int socStart, int socEnd,
                double kwh, double avgPowerW, int samples, double odoStart, Double cost, boolean dismissed) {
            this(id, startWallMs, endWallMs, socStart, socEnd, kwh, avgPowerW,
                Double.NaN, samples, odoStart, cost, dismissed);
        }

        public Summary(long id, long startWallMs, long endWallMs, int socStart, int socEnd,
                double kwh, double avgPowerW, double maxChargeV, int samples,
                double odoStart, Double cost, boolean dismissed) {
            this.id = id;
            this.startWallMs = startWallMs; this.endWallMs = endWallMs;
            this.socStart = socStart; this.socEnd = socEnd;
            this.kwh = kwh; this.avgPowerW = avgPowerW; this.maxChargeV = maxChargeV;
            this.samples = samples;
            this.odoStart = odoStart;
            this.cost = cost;
            this.dismissed = dismissed;
        }

        /** Port voltage is the authoritative charging-type discriminator (~240V AC vs ~400V DC). */
        public boolean isDcfc() { return ChargeSession.isDcfc(maxChargeV); }
        public boolean hasChargeVoltage() { return !Double.isNaN(maxChargeV) && maxChargeV > 0; }

        public long durationS() { return Math.max(0, (endWallMs - startWallMs) / 1000); }

        // Compact clock-style label: "H:MM" (e.g., "0:45", "2:15").
        // Numbers only, no string resource needed.
        public String durationLabel() {
            long s = durationS();
            long h = s / 3600, m = (s % 3600) / 60;
            return h + ":" + String.format(Locale.US, "%02d", m);
        }

        private static final ThreadLocal<SimpleDateFormat> ROW_FMT =
            ThreadLocal.withInitial(() -> new SimpleDateFormat("d MMM  HH:mm", Locale.getDefault()));

        // Numbers and dates only, same as Clips.Clip.title() — no words, so
        // no string resource needed here.
        public String title() {
            SimpleDateFormat t = new SimpleDateFormat("HH:mm", Locale.getDefault());
            return ROW_FMT.get().format(new Date(startWallMs)) + " → " + t.format(new Date(endWallMs));
        }

        // Duration is already on the bar (durationLabel()) — not repeated
        // here. Power in kW, not W, so the row has exactly two units: kWh
        // and kW, matching each other instead of switching scale mid-row.
        public String subtitle(Context ctx) {
            return ctx.getString(R.string.charge_row_subtitle,
                socStart, socEnd, kwh, avgPowerW / 1000.0);
        }

        public String costLabel() {
            if (cost == null) return null;
            return com.geely.drivemem.util.Prefs.formatMoney(cost);
        }

        public String costPerKwhLabel() {
            if (cost == null || kwh <= 0) return null;
            return com.geely.drivemem.util.Prefs.formatMoneyPerKwh(cost / kwh);
        }
    }

    private static final String PREFS = "drivemem";
    private static final String PREF_CHARGE_OPEN_START_MS = "charge_open_start_ms";
    private static final String PREF_CHARGE_OPEN_START_SOC = "charge_open_start_soc";
    private static final String PREF_CHARGE_OPEN_SOC_END = "charge_open_soc_end";
    private static final String PREF_CHARGE_OPEN_START_SAMPLE_ID = "charge_open_start_sample_id";
    private static final String PREF_CHARGE_OPEN_WH_ACCUM = "charge_open_wh_accum";
    private static final String PREF_CHARGE_OPEN_ROW_ID = "charge_open_row_id";
    private static final String PREF_CHARGE_OPEN_UID = "charge_open_uid";
    private static final String PREF_CHARGE_OPEN_ODO_START = "charge_open_odo_start";
    private static final String PREF_CHARGE_OPEN_MAX_V = "charge_open_max_v";
    private static final String PREF_CHARGE_OPEN_SAMPLE_COUNT = "charge_open_sample_count";
    private static final String PREF_CHARGE_OPEN_COST = "charge_open_cost";
    private static final String PREF_CHARGE_OPEN_BATT_WH = "charge_open_batt_wh";
    private static final String PREF_CHARGE_OPEN_BATT_SAMPLES = "charge_open_batt_samples";

    public static final class SessionSnapshot {
        public final long sessionRowId;
        public final long startWallMs, endWallMs, startSampleId;
        public final int socStart, socEnd, sampleCount;
        public final double kwh, avgPowerW, maxChargeV, odoStart;
        public final Double cost;

        public SessionSnapshot(long sessionRowId, long startWallMs, long endWallMs, long startSampleId,
                int socStart, int socEnd, double kwh, double avgPowerW, double maxChargeV,
                int sampleCount, double odoStart, Double cost) {
            this.sessionRowId = sessionRowId;
            this.startWallMs = startWallMs;
            this.endWallMs = endWallMs;
            this.startSampleId = startSampleId;
            this.socStart = socStart;
            this.socEnd = socEnd;
            this.kwh = kwh;
            this.avgPowerW = avgPowerW;
            this.maxChargeV = maxChargeV;
            this.sampleCount = sampleCount;
            this.odoStart = odoStart;
            this.cost = cost;
        }

        public Summary toSummary(long rowId) {
            return new Summary(rowId, startWallMs, endWallMs, socStart, socEnd,
                kwh, avgPowerW, maxChargeV, sampleCount, odoStart, cost, false);
        }
    }

    public static SessionSnapshot captureSnapshot(long endWallMs) {
        long durationMs = Math.max(0, endWallMs - startWallMs);
        double kwh = whAccum / 1000.0;
        double durationH = durationMs / 3_600_000.0;
        double avgPowerW = (durationH > 0) ? whAccum / durationH : 0;
        return new SessionSnapshot(currentSessionRowId, startWallMs, endWallMs, startSampleId,
            socStart, socEnd, kwh, avgPowerW, maxChargeV, sampleCount, odoStart, currentCost);
    }

    public static final long CHARGE_GRACE_PERIOD_MS = 180_000L;
    public static final double MIN_CHARGE_KWH = 0.05;
    public static final long MIN_CHARGE_DURATION_MS = 60_000L;
    // Once the battery is full the car stops charging, but it keeps
    // reporting the last charge current and voltage, frozen, until the cable
    // comes out. Counted, that added ~9 kWh to a night charge left plugged
    // in for two hours after 100% (2026-09-22 and -23). So stop counting
    // once the battery has read 100% for this long.
    // At that point the charge is also over: it ends at the time the battery
    // first read 100%, not when the cable comes out. Without that, a charge
    // full at 01:00 and unplugged at 04:00 showed "charging" until 04:00,
    // and its "Time at 100%" started only at 04:00 (2026-11-29).
    public static final long FULL_TAIL_MS = 10 * 60_000L;

    // The longest time one tick's power may stand for: three tick periods
    // (CarActor.TICK_INTERVAL_MS is 30 s). The tick clock is
    // SystemClock.elapsedRealtime(), which keeps counting while the head unit
    // is suspended. Without this bound, the first tick after an 8 h sleep
    // counted its power for all 8 h (-6.5 kW gave about 52 kWh of charge
    // that never happened). A longer gap adds no energy: nothing measured it.
    public static final long MAX_SAMPLE_GAP_MS = 90_000L;

    // Ongoing-session state. Only ever touched from TelemetryService's own
    // loop thread / CarActor's serialized HandlerThread.
    private static long startWallMs = 0, pauseWallMs = 0, lastSampleMonoMs = 0, startSampleId = -1;
    private static long fullSinceMonoMs = 0;   // when the battery first read 100%, 0 if not full
    private static long fullSinceWallMs = 0;   // the same moment, wall clock
    // The charge ended at full (FULL_TAIL_MS) but car.is_charging still reads
    // 1 on the frozen current. Until it reads 0 (the cable comes out), that 1
    // is not a new charge. Not in resetSessionState: it outlives the session.
    private static boolean endedAtFull = false;
    private static int socStart = -1, socEnd = -1;
    private static double whAccum = 0;   // running energy, Wh
    // Battery side of the same charge, from measured pack V x I (CAN, or the
    // OBD2 dongle when CAN is off; EnergyHub picks).
    // whAccum is the port/wall side (charge_a x charge_v); the difference is
    // charger loss. Only counted on ticks where the CAN reader was live, so
    // battSamples == 0 means "unknown", stored as NULL, never as 0 kWh.
    private static double battWhAccum = 0;
    private static int battSamples = 0;
    private static double maxChargeV = Double.NaN;
    private static double lastPowerKw = Double.NaN;
    private static final int MAX_CURVE_POINTS = 64;
    private static final java.util.List<Float> powerCurveKw = new java.util.ArrayList<>();
    private static double odoStart = -1;
    private static int sampleCount = 0;
    private static boolean wasCharging = false;
    private static volatile boolean sessionActive = false;
    private static volatile long currentSessionRowId = -1;
    private static volatile String currentSessionUid = null;
    private static volatile Double currentCost = null;
    private static final java.util.concurrent.atomic.AtomicReference<Runnable> chargeGraceRunnable =
        new java.util.concurrent.atomic.AtomicReference<>();

    private ChargeSession() {}

    /**
     * Distinguishes AC charging (~240V mains) from DC fast charging (~400V pack)
     * by the session's PEAK port voltage. The cut sits at 300 V, midway between
     * the two: mains swings above its nominal (a home overnight charge peaked at
     * 250.1 V for one sample out of 985), and the old 250 V cut turned that one
     * sample into a "DC fast charge" for the whole session.
     */
    static final double DCFC_MIN_V = 300.0;

    public static boolean isDcfc(double chargeV) {
        return !Double.isNaN(chargeV) && chargeV >= DCFC_MIN_V;
    }

    /** Returns whether charging current is actively flowing right now. */
    public static boolean isCharging() { return wasCharging; }
    public static boolean isSessionActive() { return sessionActive; }
    public static boolean isCurrentFlowing() { return wasCharging; }
    public static boolean isChargeGraceScheduled() { return chargeGraceRunnable.get() != null; }
    public static long activeRowId() { return currentSessionRowId; }
    public static int currentSocStart() { return socStart; }
    /** The odometer (km) when the open charge began, -1 when unknown. */
    public static double currentOdoStart() { return odoStart; }
    public static int currentSocEnd() { return socEnd; }
    public static long currentStartWallMs() { return startWallMs; }
    public static long currentPauseWallMs() { return pauseWallMs; }
    public static double currentKwh() { return whAccum / 1000.0; }
    public static double currentPowerKw() { return lastPowerKw; }
    public static double currentMaxChargeV() { return maxChargeV; }
    public static boolean currentIsDcfc() { return isDcfc(maxChargeV); }
    public static boolean currentHasChargeVoltage() { return !Double.isNaN(maxChargeV) && maxChargeV > 0; }

    public static synchronized float[] currentPowerCurveKw() {
        float[] out = new float[powerCurveKw.size()];
        for (int i = 0; i < out.length; i++) out[i] = powerCurveKw.get(i);
        return out;
    }

    private static synchronized void appendCurvePoint(float kw) {
        if (!Float.isFinite(kw) || kw <= 0f) return;
        if (powerCurveKw.size() >= MAX_CURVE_POINTS) {
            for (int i = 0; i < powerCurveKw.size() / 2; i++) {
                powerCurveKw.set(i, powerCurveKw.get(i * 2));
            }
            while (powerCurveKw.size() > MAX_CURVE_POINTS / 2) {
                powerCurveKw.remove(powerCurveKw.size() - 1);
            }
        }
        powerCurveKw.add(kw);
    }

    private static synchronized void clearCurvePoints() {
        powerCurveKw.clear();
    }

    // Nameplate pack capacity: 39.6 kWh (used for time-to-full estimation).
    // See field-catalog.md for details.
    private static final double CAPACITY_WH = 39_600;

    /** Estimates time to 100% based on observed charge rate.
     * Returns null if insufficient data; 0 if already at 100%. */
    public static Long estimateRemainingMs(int socNow, long elapsedMs) {
        if (socNow >= 100) return 0L;
        if (whAccum <= 0 || elapsedMs <= 0) return null;
        double avgPowerW = whAccum / (elapsedMs / 3_600_000.0);
        if (avgPowerW <= 0) return null;
        double remainingWh = (100 - socNow) / 100.0 * CAPACITY_WH;
        return (long) (remainingWh / avgPowerW * 3_600_000.0);
    }

    /** Debug helper: returns in-progress session state. */
    public static String debugState() {
        return "sessionActive=" + sessionActive
            + " wasCharging=" + wasCharging
            + " inGrace=" + (chargeGraceRunnable.get() != null)
            + " startWallMs=" + startWallMs
            + " socStart=" + socStart + " socEnd=" + socEnd
            + " whAccum=" + String.format(Locale.US, "%.3f", whAccum)
            + " samples=" + sampleCount;
    }

    public static void onParkExit(Context ctx) {
        CarActor.assertCarThread();
        if (chargeGraceRunnable.get() != null || (sessionActive && !wasCharging)) {
            Log.i(TAG, "chargesession: car shifted out of Park during pause — finalizing session immediately");
            finalizeGracePeriod(ctx);
        } else if (sessionActive && wasCharging) {
            Log.i(TAG, "chargesession: car shifted out of Park while charging — finalizing session immediately");
            wasCharging = false;
            pauseWallMs = System.currentTimeMillis();
            commitOrUpdateSession(ctx, pauseWallMs);
            finalizeGracePeriod(ctx);
        }
    }

    // Fast edge detection — from CarActor's dedicated "car.is_charging"
    // poll (2s, cross-checking current and plug state, independent of the
    // CarActor.TICK_INTERVAL_MS telemetry cadence).
    // Handles session start/stop bookkeeping and the onProgress/onIdle/
    // onSession notifications that make the live card show/hide promptly.
    public static void onChargingEdge(Context ctx, boolean charging) {
        onChargingEdge(ctx, charging, System.currentTimeMillis(), SystemClock.elapsedRealtime());
    }

    public static void onChargingEdge(Context ctx, boolean charging, long nowWallMs, long nowMonoMs) {
        CarActor.assertCarThread();
        if (endedAtFull) {
            if (charging) return;              // the frozen current, not a charge
            endedAtFull = false;               // cable out: the next 1 is a new charge
            Log.i(TAG, "chargesession: charging flag cleared after a charge that ended at full");
        }
        if (charging == wasCharging) return;   // no edge, nothing to do
        if (charging) {
            // 0 -> 1
            Runnable prevGrace = chargeGraceRunnable.getAndSet(null);
            if (prevGrace != null || (sessionActive && currentSessionRowId > 0)) {
                if (prevGrace != null && ctx != null) {
                    CarActor.get(ctx).cancelOnCarThread(prevGrace);
                }
                pauseWallMs = 0;
                lastSampleMonoMs = nowMonoMs;
                wasCharging = true;
                sessionActive = true;
                if (ctx != null) persistOpenSession(ctx);
                Log.i(TAG, "chargesession: charge resumed within grace period, merging into session id=" + currentSessionRowId);
                ProgressListener pl = progressListener;
                if (pl != null) pl.onProgress(socStart, socEnd, startWallMs, nowWallMs);
            } else {
                startWallMs = nowWallMs;
                pauseWallMs = 0;
                startSampleId = (ctx != null) ? CarDb.get(ctx).latestSampleId() : -1;
                lastSampleMonoMs = nowMonoMs;
                CarActor.Reading r = (ctx != null) ? CarActor.get(ctx).get("telemetry.battery") : null;
                Integer soc = (r != null && r.status == CarActor.Reading.Status.OK && r.value instanceof Integer)
                    ? (Integer) r.value : null;
                socStart = (soc != null) ? soc : -1;
                socEnd = socStart;
                whAccum = 0;
                battWhAccum = 0;
                battSamples = 0;
                fullSinceMonoMs = 0;
                fullSinceWallMs = 0;
                maxChargeV = Double.NaN;
                lastPowerKw = Double.NaN;
                clearCurvePoints();
                if (ctx != null) {
                    CarActor actor = CarActor.get(ctx);
                    if (actor != null) {
                        Float a = asFloat(actor.get("car.charge_a") != null ? actor.get("car.charge_a").value : null);
                        Float v = asFloat(actor.get("telemetry.charge_v") != null ? actor.get("telemetry.charge_v").value : null);
                        if (v != null && v > 0) maxChargeV = v;
                        if (a != null && v != null && a > 0 && v > 0) {
                            lastPowerKw = (a * v) / 1000.0;
                            appendCurvePoint((float) lastPowerKw);
                        }
                    }
                }
                sampleCount = 0;
                odoStart = -1;
                currentSessionRowId = -1;
                currentSessionUid = SyncUids.newUid();
                currentCost = null;
                wasCharging = true;
                sessionActive = true;
                if (ctx != null) persistOpenSession(ctx);
                ProgressListener pl = progressListener;
                if (pl != null) pl.onProgress(socStart, socEnd, startWallMs, nowWallMs);
            }
        } else {
            // 1 -> 0: charging stopped. If qualified, commit/update immediately so card displays "Recarga Concluída"
            wasCharging = false;
            pauseWallMs = nowWallMs;
            long durationMs = Math.max(0, pauseWallMs - startWallMs);
            double kwh = whAccum / 1000.0;

            if (isQualified(kwh, durationMs)) {
                commitOrUpdateSession(ctx, pauseWallMs);
            }

            Runnable nextGrace = () -> finalizeGracePeriod(ctx);
            Runnable prevGrace = chargeGraceRunnable.getAndSet(nextGrace);
            if (prevGrace != null && ctx != null) {
                CarActor.get(ctx).cancelOnCarThread(prevGrace);
            }
            if (ctx != null) {
                CarActor.get(ctx).runOnCarThreadDelayed(nextGrace, CHARGE_GRACE_PERIOD_MS);
                persistOpenSession(ctx);
            }
            Log.i(TAG, "chargesession: charge stopped, 180s grace period started");
        }
    }

    /** The battery has read 100% for FULL_TAIL_MS: the charge is over. It ends
     * when the battery first read 100%. A session that began already full
     * (the app restarted on the frozen current) is no charge: dropped. */
    private static void endAtFull(Context ctx) {
        long endWallMs = Math.max(startWallMs, fullSinceWallMs);
        boolean keep = socStart < 100
            && isQualified(whAccum / 1000.0, Math.max(0, endWallMs - startWallMs));
        Log.i(TAG, "chargesession: full for " + FULL_TAIL_MS / 60_000 + " min, charge ends at "
            + FMT.get().format(new Date(endWallMs)) + (keep ? "" : " (dropped: began full)"));
        Runnable prevGrace = chargeGraceRunnable.getAndSet(null);
        if (prevGrace != null && ctx != null) {
            CarActor.get(ctx).cancelOnCarThread(prevGrace);
        }
        wasCharging = false;
        pauseWallMs = endWallMs;
        if (keep) {
            commitOrUpdateSession(ctx, endWallMs);
        } else {
            ProgressListener pl = progressListener;
            if (pl != null) pl.onIdle();
        }
        if (ctx != null) clearOpenSession(ctx);
        resetSessionState();
        endedAtFull = true;
    }

    /** Battery-side kWh of the open charge, or null if CAN never read it. */
    public static Double currentBatteryKwh() { return battSamples > 0 ? battWhAccum / 1000.0 : null; }

    private static void commitOrUpdateSession(Context ctx, long endWallMs) {
        final SessionSnapshot snap = captureSnapshot(endWallMs);
        final Double battKwh = currentBatteryKwh();
        if (ctx == null) {
            long rowId = snap.sessionRowId > 0 ? snap.sessionRowId : 1L;
            currentSessionRowId = rowId;
            Summary complete = snap.toSummary(rowId);
            Listener l = listener;
            if (l != null) l.onSession(complete);
            ProgressListener pl = progressListener;
            if (pl != null) pl.onCompleted(complete);
            com.geely.drivemem.sensors.DailyStatsProvider.forgetDays();
            EntityBus.publish("charge.completed", CarActor.Reading.ok(complete));
            return;
        }
        final long endSampleId = CarDb.get(ctx).latestSampleId();
        final String sessionUid = (currentSessionUid != null) ? currentSessionUid
            : SyncUids.newUid();
        currentSessionUid = sessionUid;
        CarDb.get(ctx).writeTx(db -> {
            long now = System.currentTimeMillis();
            android.content.ContentValues v = new android.content.ContentValues();
            v.put("start_ms", snap.startWallMs);
            v.put("end_ms", snap.endWallMs);
            v.put("start_sample_id", snap.startSampleId);
            v.put("end_sample_id", endSampleId);
            v.put("soc_start", snap.socStart);
            v.put("soc_end", snap.socEnd);
            v.put("kwh", snap.kwh);
            v.put("avg_power_w", snap.avgPowerW);
            if (!Double.isNaN(snap.maxChargeV)) {
                v.put("max_charge_v", snap.maxChargeV);
            }
            v.put("samples", snap.sampleCount);
            if (snap.odoStart >= 0) {
                v.put("odo_start_km", snap.odoStart);
            }
            v.put("dismissed", 0);
            if (snap.cost != null) {
                v.put("cost", snap.cost);
            }
            if (battKwh != null) {
                v.put("kwh_battery", battKwh);
            }
            v.put("updated_ms", now);
            String curve = ChargeCurveCodec.buildFromDb(db, snap.startWallMs, snap.endWallMs);
            if (curve != null) {
                v.put("curve_json", curve);
            }
            if (com.geely.drivemem.util.Prefs.getRecordRoutes(ctx)) {
                double[] place = null;
                android.database.Cursor pc = db.rawQuery(CarDb.CHARGE_PLACE_SQL,
                    new String[]{String.valueOf(snap.startWallMs), String.valueOf(snap.startWallMs)});
                try {
                    if (pc.moveToFirst()) {
                        place = new double[]{pc.getDouble(0), pc.getDouble(1)};
                    }
                } finally {
                    pc.close();
                }
                if (place == null) {
                    com.geely.drivemem.sensors.LocationHub.Fix fix =
                        com.geely.drivemem.sensors.LocationHub.get(ctx);
                    if (fix != null) {
                        place = new double[]{fix.lat, fix.lon};
                    }
                }
                if (place != null) {
                    v.put("lat", place[0]);
                    v.put("lon", place[1]);
                }
            }

            long rowId = snap.sessionRowId;
            String effectiveUid = sessionUid;
            if (rowId <= 0) {
                v.put("uid", effectiveUid);
                rowId = db.insert("charge_session", null, v);
            } else {
                String existingUid = uidForId(db, rowId);
                if (existingUid != null) {
                    effectiveUid = existingUid;
                } else {
                    v.put("uid", effectiveUid);
                }
                db.update("charge_session", v, "id = ?", new String[]{String.valueOf(rowId)});
            }

            Summary complete = snap.toSummary(rowId);
            android.content.ContentValues event = new android.content.ContentValues();
            event.put("session_id", rowId);
            event.put("occurred_ms", snap.endWallMs);
            event.put("soc", snap.socEnd);
            event.put("kwh", snap.kwh);
            db.insertWithOnConflict("charge_stop_event", null, event,
                android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE);
            SyncJournal.recordUpsert(db, SyncJournal.COL_CHARGE_SESSION, effectiveUid, now);
            SyncJournal.markTimestampDirty(db, snap.startWallMs, now);

            final long finalRowId = rowId;
            final String finalUid = effectiveUid;
            CarActor actor = CarActor.get(ctx);
            Runnable publishRunnable = () -> {
                if (currentSessionRowId <= 0 && sessionActive) {
                    currentSessionRowId = finalRowId;
                    currentSessionUid = finalUid;
                    persistOpenSession(ctx);
                }
                Listener l = listener;
                if (l != null) {
                    l.onSession(complete);
                }
                ProgressListener pl = progressListener;
                if (pl != null) {
                    pl.onCompleted(complete);
                }
                com.geely.drivemem.sensors.DailyStatsProvider.forgetDay(
                    SyncJournal.formatLocalDate(snap.startWallMs, java.time.ZoneId.systemDefault()));
                EntityBus.publish("charge.completed", CarActor.Reading.ok(complete));
            };
            if (actor != null) {
                actor.runOnCarThread(publishRunnable);
            } else {
                publishRunnable.run();
            }
        });
    }

    public static void finalizeGracePeriod(Context ctx) {
        CarActor.assertCarThread();
        Runnable prevGrace = chargeGraceRunnable.getAndSet(null);
        if (prevGrace != null && ctx != null) {
            CarActor.get(ctx).cancelOnCarThread(prevGrace);
        }

        if (!sessionActive) return;

        long endWallMs = (pauseWallMs > 0) ? pauseWallMs : System.currentTimeMillis();
        long durationMs = Math.max(0, endWallMs - startWallMs);
        double kwh = whAccum / 1000.0;

        if (isQualified(kwh, durationMs)) {
            if (currentSessionRowId <= 0) {
                commitOrUpdateSession(ctx, endWallMs);
            }
            Log.i(TAG, "chargesession: grace period expired, session finalized id=" + currentSessionRowId);
        } else {
            Log.i(TAG, String.format(Locale.US,
                "Charge discarded (below 0.05 kWh / 60s threshold): kwh=%.3f, duration=%.1fs",
                kwh, durationMs / 1000.0));
            ProgressListener pl = progressListener;
            if (pl != null) pl.onIdle();
        }

        if (ctx != null) clearOpenSession(ctx);
        resetSessionState();
    }

    public static boolean finalizeSession(Context ctx) {
        CarActor.assertCarThread();
        finalizeGracePeriod(ctx);
        return true;
    }

    public static boolean finalizeSession(Context ctx, long now) {
        CarActor.assertCarThread();
        finalizeGracePeriod(ctx);
        return true;
    }

    public static boolean isQualified(double kwh, long durationMs) {
        return (kwh >= MIN_CHARGE_KWH) || (durationMs >= MIN_CHARGE_DURATION_MS);
    }

    private static void resetSessionState() {
        sessionActive = false;
        wasCharging = false;
        chargeGraceRunnable.set(null);
        startWallMs = 0;
        pauseWallMs = 0;
        lastSampleMonoMs = 0;
        startSampleId = -1;
        socStart = -1;
        socEnd = -1;
        whAccum = 0;
        battWhAccum = 0;
        battSamples = 0;
        fullSinceMonoMs = 0;
        fullSinceWallMs = 0;
        maxChargeV = Double.NaN;
        lastPowerKw = Double.NaN;
        clearCurvePoints();
        sampleCount = 0;
        odoStart = -1;
        currentSessionRowId = -1;
        currentSessionUid = null;
        currentCost = null;
    }

    public static void setSessionStateForTesting(boolean active, boolean flowing, long startMs,
                                                 int socS, int socE, double wh, int samples) {
        sessionActive = active;
        wasCharging = flowing;
        startWallMs = startMs;
        socStart = socS;
        socEnd = socE;
        whAccum = wh;
        sampleCount = samples;
    }

    public static boolean endedAtFullForTesting() { return endedAtFull; }

    public static void resetForTesting() {
        endedAtFull = false;
        resetSessionState();
    }

    // Periodic sampling — from the regular telemetry tick (CarActor.TICK_INTERVAL_MS),
    // only while a session is active per the fast edge above. Self-corrects
    // against state drift by cross-checking CarActor's current cached is_charging.
    public static void onTelemetryTick(Map<String, Object> data) {
        onTelemetryTick(null, data);
    }

    public static void onTelemetryTick(Context ctx, Map<String, Object> data) {
        onTelemetryTick(ctx, data, SystemClock.elapsedRealtime());
    }

    public static void onTelemetryTick(Context ctx, Map<String, Object> data, long nowMono) {
        onTelemetryTick(ctx, data, nowMono, System.currentTimeMillis());
    }

    public static void onTelemetryTick(Context ctx, Map<String, Object> data, long nowMono, long nowWall) {
        CarActor.assertCarThread();
        CarActor actor = (ctx != null) ? CarActor.get(ctx) : CarActor.get();
        if (actor != null) {
            Boolean cachedCharging = CarActor.chargingFrom(actor.get("car.is_charging"));
            if (cachedCharging != null && (cachedCharging != wasCharging || (endedAtFull && !cachedCharging))) {
                onChargingEdge(ctx, cachedCharging, nowWall, nowMono);
            }
        }
        if (!wasCharging) return;
        Integer soc = asInt(data.get("battery"));
        Float a = asFloat(data.get("charge_a"));
        Float v = asFloat(data.get("charge_v"));
        Float odo = asFloat(data.get("odometer"));

        if (soc != null) socEnd = soc;
        if (soc != null && soc >= 100) {
            if (fullSinceMonoMs == 0) { fullSinceMonoMs = nowMono; fullSinceWallMs = nowWall; }
        } else if (soc != null) {
            fullSinceMonoMs = 0;
            fullSinceWallMs = 0;
        }
        boolean frozenTail = fullSinceMonoMs != 0 && nowMono - fullSinceMonoMs > FULL_TAIL_MS;
        if (frozenTail) {
            endAtFull(ctx);
            return;
        }
        if (odoStart < 0 && odo != null) odoStart = odo;
        if (v != null && v > 0 && (Double.isNaN(maxChargeV) || v > maxChargeV)) maxChargeV = v;
        if (a != null && v != null && a >= 0 && v > 0 && !frozenTail) {
            lastPowerKw = (a * v) / 1000.0;
            appendCurvePoint((float) lastPowerKw);
        }
        // Rectangular integration at the tick's own cadence (whatever it
        // actually was, measured via nowMono - lastSampleMonoMs — not
        // assumed): this tick's power held for the time since the last
        // one. Good enough for a session lasting tens of minutes+; not
        // trying to be a lab instrument.
        // A gap longer than MAX_SAMPLE_GAP_MS (the head unit slept) is not
        // counted at all, on either side.
        long gapMs = nowMono - lastSampleMonoMs;
        boolean gapOk = lastSampleMonoMs != 0 && gapMs >= 0 && gapMs <= MAX_SAMPLE_GAP_MS;
        if (a != null && v != null && gapOk && !frozenTail) {
            double hours = gapMs / 3_600_000.0;
            whAccum += a * v * hours;
            sampleCount++;
        }
        // Negative pack power = into the battery. Fresh = within the last 3 s.
        // Measured pack power from the hub (CLAUDE.md rule 7): CAN if live,
        // else the OBD2 dongle -- both measure the battery side. <= 2 s old.
        Float packKw = com.geely.drivemem.sensors.EnergyHub.get(com.geely.drivemem.sensors.EnergyHub.POWER_KW);
        if (packKw != null && gapOk && !frozenTail) {
            double hours = gapMs / 3_600_000.0;
            if (packKw < 0) battWhAccum += -packKw * 1000.0 * hours;
            battSamples++;
        }
        lastSampleMonoMs = nowMono;
        if (ctx != null) persistOpenSession(ctx);

        ProgressListener pl = progressListener;
        if (pl != null) pl.onProgress(socStart, socEnd, startWallMs, System.currentTimeMillis());
    }

    private static Integer asInt(Object o) {
        if (o instanceof Integer) return (Integer) o;
        if (o instanceof Float) return Math.round((Float) o);
        return null;
    }

    private static Float asFloat(Object o) {
        if (o instanceof Float) return (Float) o;
        if (o instanceof Integer) return ((Integer) o).floatValue();
        return null;
    }

    // Kept only so DbMigration can find and parse the old flat file exactly
    // once, on upgrade. Nothing live writes here any more.
    public static File file(Context ctx) {
        File dir = ctx.getExternalFilesDir(null);
        if (dir == null) dir = ctx.getFilesDir();
        return new File(dir, NAME);
    }

    public static File rotatedFile(Context ctx) {
        File f = file(ctx);
        return new File(f.getParentFile(), NAME + ".1");
    }

    /** Parses legacy flat-file format into Summaries (migration only).
     * Malformed lines are silently skipped. */
    public static void readOneFile(File f, java.util.List<Summary> out) {
        if (!f.exists()) return;
        java.io.BufferedReader r = null;
        try {
            r = new java.io.BufferedReader(new java.io.InputStreamReader(
                    new java.io.FileInputStream(f), java.nio.charset.StandardCharsets.UTF_8));
            String line;
            boolean first = true;
            while ((line = r.readLine()) != null) {
                if (first) { first = false; continue; }   // header
                Summary s = parseLine(line);
                if (s != null) out.add(s);
            }
        } catch (Throwable t) {
            Log.w(TAG, "chargesession: readOneFile " + f + ": " + t);
        } finally {
            if (r != null) try { r.close(); } catch (Throwable ignored) {}
        }
    }

    private static Summary parseLine(String line) {
        try {
            String[] c = line.split("\t", -1);
            if (c.length < 8) return null;
            long start = FMT.get().parse(c[0]).getTime();
            long end = FMT.get().parse(c[1]).getTime();
            int socStart = Integer.parseInt(c[3]);
            int socEnd = Integer.parseInt(c[4]);
            double kwh = Double.parseDouble(c[5]);   // the ctor stores kwh as-is, no unit conversion
            double avgPowerW = Double.parseDouble(c[6]);
            int samples = Integer.parseInt(c[7]);
            // Older log lines (before odo_start existed) have no 9th column —
            // fall back to -1 (unknown) rather than fail the whole row.
            double odoStart = (c.length > 8 && !c[8].isEmpty()) ? Double.parseDouble(c[8]) : -1;
            return new Summary(start, end, socStart, socEnd, kwh, avgPowerW, samples, odoStart);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Reads all charging sessions from the database (oldest first). */
    public static java.util.List<Summary> readLog(Context ctx) {
        java.util.List<Summary> out = new java.util.ArrayList<>();
        android.database.Cursor c = CarDb.get(ctx).db().rawQuery(
            "SELECT id, start_ms, end_ms, soc_start, soc_end, kwh, avg_power_w, max_charge_v, samples, odo_start_km, cost, dismissed "
          + "FROM charge_session ORDER BY start_ms ASC", null);
        try {
            while (c.moveToNext()) {
                double maxV = c.isNull(7) ? Double.NaN : c.getDouble(7);
                Double cost = c.isNull(10) ? null : c.getDouble(10);
                boolean dismissed = c.getInt(11) != 0;
                out.add(new Summary(c.getLong(0), c.getLong(1), c.getLong(2), c.getInt(3), c.getInt(4),
                    c.getDouble(5), c.getDouble(6), maxV, c.getInt(8), c.getDouble(9), cost, dismissed));
            }
        } finally { c.close(); }
        return out;
    }

    /** Returns the most recent completed charge that has not been dismissed yet. */
    public static Summary getLatestUndismissed(Context ctx) {
        android.database.Cursor c = CarDb.get(ctx).db().rawQuery(
            "SELECT id, start_ms, end_ms, soc_start, soc_end, kwh, avg_power_w, max_charge_v, samples, odo_start_km, cost, dismissed "
          + "FROM charge_session WHERE dismissed = 0 ORDER BY end_ms DESC LIMIT 1", null);
        try {
            if (c.moveToFirst()) {
                double maxV = c.isNull(7) ? Double.NaN : c.getDouble(7);
                Double cost = c.isNull(10) ? null : c.getDouble(10);
                boolean dismissed = c.getInt(11) != 0;
                return new Summary(c.getLong(0), c.getLong(1), c.getLong(2), c.getInt(3), c.getInt(4),
                    c.getDouble(5), c.getDouble(6), maxV, c.getInt(8), c.getDouble(9), cost, dismissed);
            }
        } finally { c.close(); }
        return null;
    }

    /** Sets one day's charge_cost (?, date ?) to the sum of its charges. Every charge
     * counts: {@code dismissed} only means the driver closed the charge card. */
    static final String DAY_CHARGE_COST_SQL =
        "UPDATE daily_stat SET charge_cost = ("
      + "  SELECT COALESCE(SUM(cost), 0) FROM charge_session "
      + "  WHERE date(charge_session.start_ms/1000,'unixepoch','localtime') = daily_stat.date"
      + "), updated_ms = ? WHERE date = ?";

    /** Updates the recorded monetary cost of a completed charge session. */
    public static void updateCost(Context ctx, long id, double cost) {
        if (id == currentSessionRowId) {
            currentCost = cost;
            if (ctx != null) {
                persistOpenSession(ctx);
            }
        }
        if (ctx == null) {
            return;
        }
        CarDb.get(ctx).writeTx(db -> {
            long now = System.currentTimeMillis();
            android.content.ContentValues v = new android.content.ContentValues();
            v.put("cost", cost);
            v.put("updated_ms", now);
            int updated = db.update("charge_session", v, "id = ?",
                new String[]{String.valueOf(id)});
            if (updated <= 0) {
                Log.w(TAG, "chargesession updateCost: session not found id=" + id);
                return;
            }
            String dayDate = startDateForId(db, id);
            db.execSQL(DAY_CHARGE_COST_SQL, new Object[]{now, dayDate});
            String uid = uidForId(db, id);
            SyncJournal.recordUpsert(db, SyncJournal.COL_CHARGE_SESSION, uid, now);
            if (dayDate != null) {
                SyncJournal.markDateDirty(db, dayDate, now);
                com.geely.drivemem.sensors.DailyStatsProvider.forgetDay(dayDate);
            } else {
                com.geely.drivemem.sensors.DailyStatsProvider.forgetDays();
            }
            CarActor actor = CarActor.get(ctx);
            if (actor != null) {
                actor.runOnCarThread(() -> EntityBus.publish("charge.cost_updated", CarActor.Reading.ok(id)));
            } else {
                EntityBus.publish("charge.cost_updated", CarActor.Reading.ok(id));
            }
        });
    }

    /** Dismisses a completed charge session from remaining on the main dashboard card. */
    public static void dismissSession(Context ctx, long id) {
        if (ctx == null) {
            return;
        }
        CarDb.get(ctx).writeTx(db -> {
            long now = System.currentTimeMillis();
            android.content.ContentValues v = new android.content.ContentValues();
            v.put("dismissed", 1);
            v.put("updated_ms", now);
            int updated = db.update("charge_session", v, "id = ?",
                new String[]{String.valueOf(id)});
            if (updated <= 0) {
                Log.w(TAG, "chargesession dismissSession: session not found id=" + id);
                return;
            }
            String uid = uidForId(db, id);
            SyncJournal.recordUpsert(db, SyncJournal.COL_CHARGE_SESSION, uid, now);
            String dayDate = startDateForId(db, id);
            if (dayDate != null) {
                SyncJournal.markDateDirty(db, dayDate, now);
                com.geely.drivemem.sensors.DailyStatsProvider.forgetDay(dayDate);
            }
            CarActor actor = CarActor.get(ctx);
            if (actor != null) {
                actor.runOnCarThread(() -> EntityBus.publish("charge.dismissed", CarActor.Reading.ok(id)));
            } else {
                EntityBus.publish("charge.dismissed", CarActor.Reading.ok(id));
            }
        });
    }

    private static String uidForId(android.database.sqlite.SQLiteDatabase db, long id) {
        try (android.database.Cursor c = db.rawQuery(
                "SELECT uid FROM charge_session WHERE id = ?",
                new String[]{String.valueOf(id)})) {
            return c.moveToFirst() ? c.getString(0) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String startDateForId(android.database.sqlite.SQLiteDatabase db, long id) {
        try (android.database.Cursor c = db.rawQuery(
                "SELECT start_ms FROM charge_session WHERE id = ?",
                new String[]{String.valueOf(id)})) {
            if (c.moveToFirst() && !c.isNull(0)) {
                return SyncJournal.formatLocalDate(c.getLong(0), java.time.ZoneId.systemDefault());
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void recoverOpenSession(Context ctx) {
        if (ctx == null) return;
        try {
            recoverOpenSessionUnsafe(ctx);
        } catch (Throwable t) {
            Log.w(TAG, "chargesession recovery: failed, continuing without it: " + t);
        }
    }

    private static void recoverOpenSessionUnsafe(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE); // pii: allow (17-char identifier, not a VIN)
        recoverFromPreferences(p, ctx);
    }

    public static boolean recoverFromPreferences(SharedPreferences p, Context ctx) {
        if (p == null) return false;
        long persistedStartMs = p.getLong(PREF_CHARGE_OPEN_START_MS, -1);
        if (persistedStartMs <= 0) return false;

        int persistedSocStart = p.getInt(PREF_CHARGE_OPEN_START_SOC, -1);
        int persistedSocEnd = p.getInt(PREF_CHARGE_OPEN_SOC_END, persistedSocStart);
        long persistedStartSampleId = p.getLong(PREF_CHARGE_OPEN_START_SAMPLE_ID, -1);
        double persistedWhAccum = Double.longBitsToDouble(p.getLong(PREF_CHARGE_OPEN_WH_ACCUM, 0L));
        long persistedRowId = p.getLong(PREF_CHARGE_OPEN_ROW_ID, -1);
        String persistedUid = p.getString(PREF_CHARGE_OPEN_UID, null);
        double persistedOdoStart = Double.longBitsToDouble(p.getLong(PREF_CHARGE_OPEN_ODO_START, Double.doubleToRawLongBits(-1.0)));
        double persistedMaxV = Double.longBitsToDouble(p.getLong(PREF_CHARGE_OPEN_MAX_V, Double.doubleToRawLongBits(Double.NaN)));
        int persistedSampleCount = p.getInt(PREF_CHARGE_OPEN_SAMPLE_COUNT, 0);
        float persistedCost = p.getFloat(PREF_CHARGE_OPEN_COST, -1f);

        sessionActive = true;
        startWallMs = persistedStartMs;
        socStart = persistedSocStart;
        socEnd = persistedSocEnd;
        startSampleId = persistedStartSampleId;
        whAccum = persistedWhAccum;
        battWhAccum = Double.longBitsToDouble(p.getLong(PREF_CHARGE_OPEN_BATT_WH, 0L));
        battSamples = p.getInt(PREF_CHARGE_OPEN_BATT_SAMPLES, 0);
        currentSessionRowId = persistedRowId;
        currentSessionUid = (persistedUid != null && !persistedUid.isEmpty()) ? persistedUid : null;
        odoStart = persistedOdoStart;
        maxChargeV = persistedMaxV;
        sampleCount = persistedSampleCount;
        currentCost = (persistedCost >= 0) ? (double) persistedCost : null;
        lastSampleMonoMs = SystemClock.elapsedRealtime();

        CarActor actor = (ctx != null) ? CarActor.get(ctx) : CarActor.get();
        Boolean cachedCharging = (actor != null) ? CarActor.chargingFrom(actor.get("car.is_charging")) : null;
        if (Boolean.TRUE.equals(cachedCharging)) {
            wasCharging = true;
            pauseWallMs = 0;
            chargeGraceRunnable.set(null);
        } else {
            wasCharging = false;
            pauseWallMs = System.currentTimeMillis();
            Runnable nextGrace = () -> finalizeGracePeriod(ctx);
            Runnable prevGrace = chargeGraceRunnable.getAndSet(nextGrace);
            if (prevGrace != null && ctx != null && actor != null) {
                actor.cancelOnCarThread(prevGrace);
            }
            if (ctx != null && actor != null) {
                actor.runOnCarThreadDelayed(nextGrace, CHARGE_GRACE_PERIOD_MS);
            }
        }

        if (ctx != null && persistedStartSampleId >= 0) {
            try {
                replaySamplesFromDb(ctx, persistedStartSampleId);
            } catch (Throwable t) {
                Log.w(TAG, "charge recovery: replay telemetry failed: " + t);
            }
        }

        Log.i(TAG, String.format(Locale.US,
            "charge recovery: restored open session from %d (wh=%.1f, socStart=%d, socEnd=%d, rowId=%d)",
            startWallMs, whAccum, socStart, socEnd, currentSessionRowId));

        ProgressListener pl = progressListener;
        if (pl != null) pl.onProgress(socStart, socEnd, startWallMs, System.currentTimeMillis());
        return true;
    }

    public static double[] replayTelemetry(Object[][] rows, double prevWh, int prevCount, double prevMaxV, int prevSoc) {
        return replayTelemetry(rows, prevWh, prevCount, prevMaxV, prevSoc, true);
    }

    /** The Wh a replay without the FULL_TAIL_MS rule counts after the battery
     * stayed full: energy the car never delivered. rows as replayTelemetry. */
    public static double frozenFullTailWh(Object[][] rows) {
        return replayTelemetry(rows, 0, 0, Double.NaN, -1, false)[0]
             - replayTelemetry(rows, 0, 0, Double.NaN, -1, true)[0];
    }

    private static double[] replayTelemetry(Object[][] rows, double prevWh, int prevCount, double prevMaxV,
                                            int prevSoc, boolean stopWhenFull) {
        double rederivedWh = 0;
        int rederivedCount = 0;
        double rederivedMaxV = prevMaxV;
        int latestSoc = prevSoc;
        long lastTs = -1, fullSinceTs = -1;
        for (Object[] r : rows) {
            long ts = ((Number) r[0]).longValue();
            Float a = r[1] != null ? ((Number) r[1]).floatValue() : null;
            Float v = r[2] != null ? ((Number) r[2]).floatValue() : null;
            if (r[3] != null) {
                latestSoc = ((Number) r[3]).intValue();
                if (latestSoc < 100) fullSinceTs = -1;
                else if (fullSinceTs < 0) fullSinceTs = ts;
            }
            boolean frozenTail = stopWhenFull && fullSinceTs >= 0 && ts - fullSinceTs > FULL_TAIL_MS;
            if (v != null && v > 0 && (Double.isNaN(rederivedMaxV) || v > rederivedMaxV)) {
                rederivedMaxV = v;
            }
            if (a != null && v != null && a > 0 && lastTs > 0 && !frozenTail) {
                double hours = (ts - lastTs) / 3_600_000.0;
                if (hours > 0 && hours < 1.0) {
                    rederivedWh += a * v * hours;
                    rederivedCount++;
                }
            }
            lastTs = ts;
        }
        return new double[]{
            Math.max(prevWh, rederivedWh),
            Math.max(prevCount, rederivedCount),
            rederivedMaxV,
            latestSoc
        };
    }

    private static void replaySamplesFromDb(Context ctx, long fromSampleId) {
        long endSampleId = CarDb.get(ctx).latestSampleId();
        if (endSampleId < fromSampleId) return;
        Cursor c = CarDb.get(ctx).db().rawQuery(
            "SELECT ts_ms, charge_a, charge_v, battery_pct FROM telemetry_sample "
          + "WHERE id BETWEEN ? AND ? ORDER BY id ASC",
            new String[]{String.valueOf(fromSampleId), String.valueOf(endSampleId)});
        try {
            clearCurvePoints();
            java.util.List<Object[]> rows = new java.util.ArrayList<>();
            while (c.moveToNext()) {
                long ts = c.getLong(0);
                Float a = c.isNull(1) ? null : c.getFloat(1);
                Float v = c.isNull(2) ? null : c.getFloat(2);
                Integer soc = c.isNull(3) ? null : c.getInt(3);
                rows.add(new Object[]{ts, a, v, soc});
                if (a != null && v != null && a > 0 && v > 0) {
                    lastPowerKw = (a * v) / 1000.0;
                    appendCurvePoint((float) lastPowerKw);
                }
            }
            double[] res = replayTelemetry(rows.toArray(new Object[0][]), whAccum, sampleCount, maxChargeV, socEnd);
            whAccum = res[0];
            sampleCount = (int) res[1];
            maxChargeV = res[2];
            socEnd = (int) res[3];
        } finally {
            c.close();
        }
    }

    public static void persistOpenSession(Context ctx) {
        if (ctx == null) return;
        persistOpenSession(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)); // pii: allow (17-char identifier, not a VIN)
    }

    public static void persistOpenSession(SharedPreferences p) {
        if (p == null) return;
        p.edit()
            .putLong(PREF_CHARGE_OPEN_START_MS, startWallMs)
            .putInt(PREF_CHARGE_OPEN_START_SOC, socStart)
            .putInt(PREF_CHARGE_OPEN_SOC_END, socEnd)
            .putLong(PREF_CHARGE_OPEN_START_SAMPLE_ID, startSampleId)
            .putLong(PREF_CHARGE_OPEN_WH_ACCUM, Double.doubleToRawLongBits(whAccum))
            .putLong(PREF_CHARGE_OPEN_ROW_ID, currentSessionRowId)
            .putString(PREF_CHARGE_OPEN_UID, currentSessionUid)
            .putLong(PREF_CHARGE_OPEN_ODO_START, Double.doubleToRawLongBits(odoStart))
            .putLong(PREF_CHARGE_OPEN_MAX_V, Double.doubleToRawLongBits(maxChargeV))
            .putInt(PREF_CHARGE_OPEN_SAMPLE_COUNT, sampleCount)
            .putFloat(PREF_CHARGE_OPEN_COST, currentCost != null ? currentCost.floatValue() : -1f)
            .putLong(PREF_CHARGE_OPEN_BATT_WH, Double.doubleToRawLongBits(battWhAccum))
            .putInt(PREF_CHARGE_OPEN_BATT_SAMPLES, battSamples)
            .apply();
    }

    public static void clearOpenSession(Context ctx) {
        if (ctx == null) return;
        clearOpenSession(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)); // pii: allow (17-char identifier, not a VIN)
    }

    public static void clearOpenSession(SharedPreferences p) {
        if (p == null) return;
        p.edit()
            .remove(PREF_CHARGE_OPEN_START_MS)
            .remove(PREF_CHARGE_OPEN_START_SOC)
            .remove(PREF_CHARGE_OPEN_SOC_END)
            .remove(PREF_CHARGE_OPEN_START_SAMPLE_ID)
            .remove(PREF_CHARGE_OPEN_WH_ACCUM)
            .remove(PREF_CHARGE_OPEN_ROW_ID)
            .remove(PREF_CHARGE_OPEN_UID)
            .remove(PREF_CHARGE_OPEN_ODO_START)
            .remove(PREF_CHARGE_OPEN_MAX_V)
            .remove(PREF_CHARGE_OPEN_SAMPLE_COUNT)
            .remove(PREF_CHARGE_OPEN_COST)
            .remove(PREF_CHARGE_OPEN_BATT_WH)
            .remove(PREF_CHARGE_OPEN_BATT_SAMPLES)
            .apply();
    }
}
