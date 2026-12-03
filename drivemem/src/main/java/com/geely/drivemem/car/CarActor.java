package com.geely.drivemem.car;

import com.geely.drivemem.state.CarplayState;
import com.geely.drivemem.util.Modes;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Log;

import com.geely.drivemem.BuildConfig;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Single-threaded serializer for all car property reads and writes. Manages
 * a shared CarAccess connection, periodic polls, discrete property watches,
 * and publishes changes via EntityBus. All car I/O is serialized through one
 * thread to avoid race conditions when multiple components write.
 */
public final class CarActor {

    /** Front-windshield defogger button (MAX_DEFROST), true/false, on change. */
    public static final String HVAC_FRONT_DEFROST = "car.hvac_front_defrost";
    /** AEB (automatic emergency braking) on/off, watched so screens know it at once. */
    public static final String AEB = "car.aeb";
    /** Fan level, 0 (climate off) to 8. Feeds sensors.FanPower. */
    public static final String HVAC_FAN = "car.hvac_fan";

    public interface ResultCallback { void onResult(CarDataHub.WriteResult r); }
    public interface ReadCallback { void onRead(Object value); }
    public interface BoolCallback { void onResult(boolean ok); }

    // For testing: an interface that both Handler and TestHandler can satisfy.
    interface HandlerLike {
        void post(Runnable action);
        void postDelayed(Runnable action, long delayMillis);
        void removeCallbacks(Runnable action);
        // Null is a valid answer (e.g. a test double with no real thread) --
        // assertCarThread() already treats a null looper as "can't check, skip it".
        Looper getLooper();
        // True when the caller is on this handler's thread. With no thread
        // (null looper) there is nothing to hop to, so the answer is true.
        default boolean isCurrentThread() {
            Looper carLooper = getLooper();
            return carLooper == null || Looper.myLooper() == carLooper;
        }
    }

    /** Cached reading with explicit status (not_available/loading/ok/error). */
    public static final class Reading {
        public enum Status { NOT_AVAILABLE, LOADING, OK, ERROR }
        public final Status status;
        public final Object value;
        public final String error;
        private Reading(Status s, Object v, String e) { status = s; value = v; error = e; }
        public static final Reading NOT_AVAILABLE = new Reading(Status.NOT_AVAILABLE, null, null);
        public static final Reading LOADING = new Reading(Status.LOADING, null, null);
        public static Reading ok(Object v) { return new Reading(Status.OK, v, null); }
        public static Reading error(String msg) { return new Reading(Status.ERROR, null, msg); }
    }

    /** Extracts a plain Boolean from a "car.is_charging" Reading — null when
     * that poll hasn't produced an OK reading yet. The single conversion
     * point so every caller of Telemetry passes the same answer. */
    public static Boolean chargingFrom(Reading r) {
        return (r.status == Reading.Status.OK && r.value instanceof Integer)
            ? ((Integer) r.value == 1) : null;
    }

    /** Derives is_charging state from charge_a and plug_connected readings.
     * Requires both current flow (charge_a > 0.5A) AND physical connector engagement (plug_connected == 1). */
    public static Reading deriveIsCharging(Reading chargeA, Reading plugConnected) {
        if (chargeA.status != Reading.Status.OK || !(chargeA.value instanceof Number)) {
            return (chargeA.status == Reading.Status.ERROR) ? chargeA : Reading.error("no charge_a reading");
        }
        float a = ((Number) chargeA.value).floatValue();
        boolean plugged = plugConnected.status == Reading.Status.OK
            && plugConnected.value instanceof Number
            && ((Number) plugConnected.value).intValue() != 0;
        return Reading.ok((a > 0.5f && plugged) ? 1 : 0);
    }

    /** True only for a good plug reading that says "no cable". Anything
     * else (no reading yet, an error) is not proof, and the current is read. */
    static boolean unplugged(Reading plugConnected) {
        return plugConnected != null && plugConnected.status == Reading.Status.OK
            && plugConnected.value instanceof Number
            && ((Number) plugConnected.value).intValue() == 0;
    }

    // Per-key cached state and change-detection deadband.
    private static final class Cached {
        volatile Reading reading = Reading.LOADING;
        final double epsilon;
        Cached(double epsilon) { this.epsilon = epsilon; }
    }
    private final Map<String, Cached> state = new ConcurrentHashMap<>();

    private static volatile CarActor instance;

    public static CarActor get() { return instance; }

    public static CarActor get(Context ctx) {
        CarActor i = instance;
        if (i == null) {
            synchronized (CarActor.class) {
                if (instance == null && ctx != null) instance = new CarActor(ctx.getApplicationContext());
                i = instance;
            }
        }
        return i;
    }

    public Looper getLooper() { return h != null ? h.getLooper() : null; }

    /** False only when a real car thread exists and the caller is not on it.
     * EntityBus.publish uses this to hop onto that thread first. */
    boolean isOnCarThread() { return h == null || h.isCurrentThread(); }

    public CarActor(Handler h) {
        this.ctx = null;
        this.car = null;
        this.h = (h != null) ? new HandlerAdapter(h) : null;
    }

    public static void setInstanceForTesting(CarActor a) {
        instance = a;
    }

    public void putForTesting(String key, Reading reading) {
        Cached c = state.computeIfAbsent(key, k -> new Cached(0));
        c.reading = reading;
        recomputeDerivedFor(key);
    }

    private static volatile boolean strictThreadAssertion = false;
    public static void setStrictThreadAssertionForTesting(boolean strict) {
        strictThreadAssertion = strict;
    }

    public static void assertCarThread() {
        if (!BuildConfig.DEBUG && !strictThreadAssertion) return;
        CarActor a = instance;
        if (a != null && a.h != null) {
            Looper carLooper = a.h.getLooper();
            if (carLooper != null && Looper.myLooper() != carLooper) {
                String msg = "assertCarThread: expected CarActor thread ("
                    + carLooper.getThread().getName() + ") but called from "
                    + Thread.currentThread().getName();
                Log.w(CarAccess.TAG, msg);
                if (strictThreadAssertion) {
                    throw new IllegalStateException(msg);
                }
            }
        }
    }

    private final Context ctx;
    private final CarAccess car;
    private final HandlerLike h;

    private CarActor(Context ctx) {
        this(ctx, null, null);
    }

    // Package-private testing constructor for dependency injection.
    CarActor(Context ctx, HandlerLike testHandler, CarAccess testCar) {
        try {
        this.ctx = ctx;
        if (testCar != null) {
            car = testCar;
        } else {
            car = new CarAccess();
        }
        if (testHandler != null) {
            h = testHandler;
        } else {
            HandlerThread t = new HandlerThread("car-actor");
            t.start();
            h = new HandlerAdapter(new Handler(t.getLooper()));
        }
        h.post(this::tick);

        // Ground truth for "is a cable physically in the port" — a real
        // connector-engagement property, not derived from current flow like
        // car.is_charging above. Still published on its own too:
        // ChargeSession also uses this directly, to force-close a session
        // the moment the plug is pulled rather than waiting for the next
        // is_charging tick.
        registerPoll("car.plug_connected", 2000, c -> {
            String v = c.readAny(557887621, 0, 'i');   // same prop Telemetry.java's plug_connected reads
            if (v == null) return Reading.error("no reading");
            try {
                return Reading.ok(Integer.parseInt(v) != 0 ? 1 : 0);
            } catch (NumberFormatException e) {
                return Reading.error("bad value: " + v);
            }
        });

        // Raw charging current: 2s poll. Input for car.is_charging derivation.
        // Not read while the plug poll (registered first, so it runs first in
        // the same tick) says there is no cable: no cable, no charging
        // current, and car.is_charging is 0 without a plug whatever this
        // says. The car's value is known to latch at its last reading after
        // the cable is out (docs/incidents.md, 2026-09-14): no poll cures
        // that, the plug is the cross-check, and without a cable this key is
        // now 0 and not the latched value. Both stay polls on purpose:
        // charge detection is not changed here.
        registerPoll("car.charge_a", 2000, c -> {
            if (unplugged(get("car.plug_connected"))) return Reading.ok(0f);
            String v = c.readAny(605291008, 0, 'f');   // same raw prop Telemetry.FIELDS reads
            if (v == null) return Reading.error("no reading");
            try {
                return Reading.ok(Float.parseFloat(v));
            } catch (NumberFormatException e) {
                return Reading.error("bad value: " + v);
            }
        });

        // Charging status: derived from car.charge_a and car.plug_connected.
        // Rule: car.is_charging requires both current flow (charge_a > 0.5A) AND
        // physical connector engagement (plug_connected == 1).
        // Invariant: prevents a latched current sensor from falsely reporting active
        // charging and missing fresh 0->1 edges on subsequent charges.
        // See docs/incidents.md#2026-09-18-charge-latch
        deriveFrom("car.is_charging", new String[]{"car.charge_a", "car.plug_connected"},
            CarActor::deriveIsCharging);

        // Always-on baseline (independent of OutTempService lifecycle).
        registerPoll("telemetry.outside_temp", 15000, c -> {
            Float outC = c.readOutsideTempC();
            return (outC != null) ? Reading.ok(outC) : Reading.error("read failed");
        });

        // Ambient light, polled whichever app is in front, but not while the
        // screen is asleep (car off, lights off): see registerScreenPoll.
        // ambient_color_set is the colour picked by hand; the light's mode
        // says whether the light shows it or follows the drive mode, and
        // telemetry.ambient_color is the colour really shown (#17).
        registerScreenPoll("telemetry.ambient_color_set", 4000, c -> {
            Integer v = c.readAmbientColor();
            return (v != null) ? Reading.ok(v) : Reading.error("read failed");
        });
        registerScreenPoll("telemetry.ambient_mode", 4000, c -> {
            Integer v = c.readAmbientMode();
            return (v != null) ? Reading.ok(v) : Reading.error("read failed");
        });
        deriveFrom("telemetry.ambient_color",
            new String[]{"telemetry.ambient_color_set", "telemetry.ambient_mode", "car.drive_mode"},
            (DeriveFn) deps -> AmbientLight.derive(deps[0], deps[1], deps[2]));
        registerScreenPoll("telemetry.ambient_brightness", 4000, c -> {
            Integer v = c.readAmbientBrightness();
            return (v != null) ? Reading.ok(v) : Reading.error("read failed");
        });

        // Not a car property -- CarplayState owns the actual subscription (the
        // OEM phone app's own CarPlay and Android Auto broadcasts) and the
        // Bluetooth-recovery action.
        // This just puts its state on the same bus everything else reads from.
        registerPoll(CarplayState.HUB_KEY, 4000, c ->
            Reading.ok(CarplayState.phoneConnected() ? 1 : 0));

        // The car's soft-tyre warning, per wheel (indirect: no pressures).
        TireWarning.register(this);
        // Auxiliary 12V rail voltage & low-battery warning flags (VHAL).
        Aux12vHub.register(this);
        // The head unit's screen temperature, raw (VHAL), every 60 s.
        ScreenTempHub.register(this);
        } catch (Throwable t) {
            Log.w(CarAccess.TAG, "car actor init failed: " + t, t);
            throw t;
        }
    }

    // Main heartbeat: reads all Telemetry.FIELDS on cadence. 30s, not faster:
    // the no-OBD2 battery estimate (Telemetry.POWER_WINDOW_MS) only has a
    // fresh SoC delta every 30s -- ticking faster than that just meant every
    // other tick's fallback energy calc used a mismatched (half-length)
    // duration against a reading that hadn't actually changed yet.
    private static final int TICK_INTERVAL_MS = 30000;
    volatile long lastTelemetryMs = -1;

    /** Callback for a registered periodic property poll. Runs on actor's thread. */
    public interface Poller { Reading poll(CarAccess car); }

    /** Callback for computing a derived reading from dependency readings. */
    public interface DeriveFn { Reading derive(Reading... deps); }
    /** Binary callback for computing a derived reading from two dependency readings. */
    public interface DeriveFn2 { Reading derive(Reading a, Reading b); }

    private static final class PollEntry {
        final String key; final int intervalMs; final Poller poller;
        final boolean screenOnly;
        volatile long lastRunMs = -1;
        PollEntry(String key, int intervalMs, Poller poller, boolean screenOnly) {
            this.key = key; this.intervalMs = intervalMs; this.poller = poller;
            this.screenOnly = screenOnly;
        }
    }
    private final java.util.List<PollEntry> polls = new java.util.concurrent.CopyOnWriteArrayList<>();

    private static final class DeriveEntry {
        final String key; final String[] depKeys; final DeriveFn fn;
        DeriveEntry(String key, String[] depKeys, DeriveFn fn) {
            this.key = key; this.depKeys = depKeys; this.fn = fn;
        }
    }
    private final java.util.List<DeriveEntry> derivations = new java.util.concurrent.CopyOnWriteArrayList<>();

    // Loop tick interval adapts to shortest registered poll interval.
    private volatile int masterTickMs = TICK_INTERVAL_MS;

    /** Registers a periodic poll, replacing any existing entry for the key. */
    public void registerPoll(String key, int intervalMs, Poller poller) {
        registerPoll(key, intervalMs, poller, false);
    }

    /** A poll that rests while the screen is asleep (the car is off): for
     * values that only mean something to a person in the car. The vendor
     * VHAL logs every read, so a read nobody uses costs log CPU all night.
     * The cache keeps the last value; the first tick after the screen wakes
     * reads again. */
    public void registerScreenPoll(String key, int intervalMs, Poller poller) {
        registerPoll(key, intervalMs, poller, true);
    }

    /** True while the screen is awake. The darkest-mode "panel off" is a
     * backlight level, not sleep, so it counts as awake. */
    interface ScreenState { boolean awake(); }
    private volatile ScreenState screenState = this::screenAwake;
    void setScreenStateForTesting(ScreenState s) { screenState = s; }

    private boolean screenAwake() {
        try {
            if (ctx == null) return true;
            android.os.PowerManager pm =
                (android.os.PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Throwable t) { return true; }   // when in doubt, read
    }

    private void registerPoll(String key, int intervalMs, Poller poller, boolean screenOnly) {
        h.post(() -> {
            polls.removeIf(p -> p.key.equals(key));
            PollEntry pe = new PollEntry(key, intervalMs, poller, screenOnly);
            polls.add(pe);
            recomputeMasterTick();
            // Read immediately instead of waiting for next loop tick.
            ensureConnected();
            Reading r;
            try { r = poller.poll(car); } catch (Throwable t) { r = Reading.error(String.valueOf(t)); }
            pe.lastRunMs = android.os.SystemClock.elapsedRealtime();
            ingest(key, r);
        });
    }

    /** Unregisters a periodic poll by key. */
    public void unregisterPoll(String key) {
        h.post(() -> { polls.removeIf(p -> p.key.equals(key)); recomputeMasterTick(); });
    }

    /** Declares a derived value computed from cached values of dependency keys.
     * Recomputed whenever any dependency's poll cycle or ingest runs. */
    public void deriveFrom(String key, String[] depKeys, DeriveFn fn) {
        Runnable r = () -> {
            derivations.removeIf(d -> d.key.equals(key));
            DeriveEntry de = new DeriveEntry(key, depKeys, fn);
            derivations.add(de);
            recomputeDerived(de);
        };
        if (h != null) h.post(r);
        else r.run();
    }

    public void deriveFrom(String key, String[] depKeys, DeriveFn2 fn) {
        deriveFrom(key, depKeys, (DeriveFn) deps -> fn.derive(deps[0], deps[1]));
    }

    /** Unregisters a derived property by key. */
    public void unregisterDerivation(String key) {
        Runnable r = () -> derivations.removeIf(d -> d.key.equals(key));
        if (h != null) h.post(r);
        else r.run();
    }

    private void recomputeDerived(DeriveEntry d) {
        Reading[] depReadings = new Reading[d.depKeys.length];
        for (int i = 0; i < d.depKeys.length; i++) {
            depReadings[i] = get(d.depKeys[i]);
        }
        Reading derived;
        try {
            derived = d.fn.derive(depReadings);
        } catch (Throwable t) {
            derived = Reading.error(String.valueOf(t));
        }
        ingest(d.key, derived);
    }

    private void recomputeDerivedFor(String depKey) {
        for (DeriveEntry d : derivations) {
            for (String k : d.depKeys) {
                if (k.equals(depKey)) {
                    recomputeDerived(d);
                    break;
                }
            }
        }
    }

    private void recomputeMasterTick() {
        int m = TICK_INTERVAL_MS;
        for (PollEntry p : polls) m = Math.min(m, p.intervalMs);
        masterTickMs = m;
    }

    private void tick() {
        try {
            ensureConnected();
            long now = android.os.SystemClock.elapsedRealtime();
            // Due polls first, the telemetry snapshot after. The cache has no
            // age: after a long suspend it still holds the values from before
            // the sleep, and telemetry.tick listeners (ChargeSession, the 30 s
            // sampler) read it. Polling first gives them this tick's values.
            Boolean awake = null;   // asked once a tick, and only if a poll needs it
            for (PollEntry p : polls) {
                if (p.lastRunMs < 0 || now - p.lastRunMs >= p.intervalMs) {
                    if (p.screenOnly) {
                        if (awake == null) awake = screenState.awake();
                        if (!awake) continue;   // stays due: read on the first tick awake
                    }
                    p.lastRunMs = now;
                    Reading r;
                    try { r = p.poller.poll(car); }
                    catch (Throwable t) { r = Reading.error(String.valueOf(t)); }
                    ingest(p.key, r);
                }
            }
            if (lastTelemetryMs < 0 || now - lastTelemetryMs >= TICK_INTERVAL_MS) {
                lastTelemetryMs = now;
                java.util.LinkedHashMap<String, Object> data =
                    Telemetry.tick(car, chargingFrom(get("car.is_charging")));
                if (!data.isEmpty()) {
                    for (Map.Entry<String, Object> e : data.entrySet())
                        ingest("telemetry." + e.getKey(), Reading.ok(e.getValue()));
                    // Full snapshot for subscribers that need all fields at once
                    // (e.g., MQTT, ChargeSession). Published on every tick
                    // regardless of changes (not subject to change-detection).
                    Cached c = state.computeIfAbsent("telemetry.tick", k -> new Cached(0));
                    c.reading = Reading.ok(data);
                    EntityBus.publish("telemetry.tick", c.reading);
                }
            }
        } catch (Throwable t) {
            Log.w(CarAccess.TAG, "car actor tick: " + t);
        }
        h.postDelayed(this::tick, masterTickMs);
    }

    /** Injects a synthetic value into the cache (for testing/emulation). */
    public void inject(String key, Object value) {
        h.post(() -> ingest(key, Reading.ok(value)));
    }

    /** Injects any reading (e.g. NOT_AVAILABLE when a source is switched
     * off), published on EntityBus if it differs from the cached one. */
    public void injectReading(String key, Reading reading) {
        h.post(() -> ingest(key, reading));
    }

    /** Writes a property value asynchronously. */
    public void cast(String key, Object value) { cast(key, value, null); }

    /** Writes a property value asynchronously with a result callback. */
    public void cast(String key, Object value, ResultCallback cb) {
        h.post(() -> {
            ensureConnected();
            CarDataHub.WriteResult r = CarDataHub.apply(car, key, value);
            if (!r.applied) Log.w(CarAccess.TAG, "car actor: " + key + " rejected: " + r.error);
            if (cb != null) cb.onResult(r);
        });
    }

    /** Reads a property value, delivering it to the callback. */
    public void read(String key, ReadCallback cb) {
        h.post(() -> {
            ensureConnected();
            cb.onRead(CarDataHub.read(car, key));
        });
    }

    // For ordered sequences of I/O (e.g., ComfortRuler). Posts to the actor's
    // thread, so it is safe from any thread; EntityBus.publish uses it for
    // publishes made off that thread. No ensureConnected() wrapper: caller is
    // responsible for checking car.isReady() first.
    public void runOnCarThread(Runnable r) {
        if (h != null) h.post(r);
        else r.run();
    }
    /** Posts a runnable to be executed on the actor's thread after a delay. */
    public void runOnCarThreadDelayed(Runnable r, long delayMs) {
        if (h != null) h.postDelayed(r, delayMs);
        else r.run();
    }

    /** Cancels a previously posted runnable. */
    public void cancelOnCarThread(Runnable r) {
        if (h != null) h.removeCallbacks(r);
    }

    /** Returns direct access to the shared CarAccess (for use only on actor's thread). */
    public CarAccess rawAccess() { return car; }

    // Testing seams (package-private).
    void resetTimingForTesting() {
        lastTelemetryMs = -1;
        for (PollEntry p : polls) p.lastRunMs = -1;
    }
    java.util.List<PollEntry> getRegisteredPollsForTesting() { return new java.util.ArrayList<>(polls); }
    void tickNowForTesting() { tick(); }

    /** Returns the cached reading for a key, or NOT_AVAILABLE if never registered. */
    public Reading get(String key) {
        Cached c = state.get(key);
        return (c != null) ? c.reading : Reading.NOT_AVAILABLE;
    }

    /** Ingests a reading into cache and publishes if changed. */
    private void ingest(String key, Reading next) {
        Cached c = state.computeIfAbsent(key, k -> new Cached(epsilonFor(k)));
        boolean changed = !sameReading(c.reading, next, c.epsilon);
        c.reading = next;
        if (changed) EntityBus.publish(key, next);
        recomputeDerivedFor(key);
    }

    // Change-detection deadband: exact match for discrete properties or
    // pre-quantized floats; 0.05 for raw unrounded values (sensor jitter).
    // Cache keys are "telemetry.speed", FIELDS keys are "speed": strip the
    // prefix, or no field ever matched and raw floats (speed jitter) published
    // on every tick (review finding 12).
    static double epsilonFor(String key) {
        String field = key.startsWith("telemetry.") ? key.substring("telemetry.".length()) : key;
        Integer round = Telemetry.roundFor(field);
        return (round == null || round >= 0) ? 0 : 0.05;
    }

    private static boolean sameReading(Reading a, Reading b, double epsilon) {
        if (a.status != b.status) return false;
        if (a.status == Reading.Status.ERROR) return java.util.Objects.equals(a.error, b.error);
        if (a.status != Reading.Status.OK) return true;   // NOT_AVAILABLE/LOADING, no value to compare
        if (epsilon <= 0) return java.util.Objects.equals(a.value, b.value);
        double av = ((Number) a.value).doubleValue(), bv = ((Number) b.value).doubleValue();
        return Math.abs(av - bv) <= epsilon;
    }

    // --- raw layer: for what CarDataHub's closed registry doesn't cover ---

    /** Registers a continuous watch on a single-area property. */
    public void watchRaw(String key, int prop, int area) {
        h.post(() -> {
            ensureConnected();
            watchRawNow(key, prop, area);
        });
    }

    // Car thread only. armDiscreteWatches() calls this directly, not through
    // h.post(): a posted watch ran AFTER the tick that connected, so that
    // tick's telemetry.tick (and its telemetry_sample row) had no drive mode
    // or regen level yet. Seen after every app restart (2026-11-15).
    private void watchRawNow(String key, int prop, int area) { watchRawNow(key, prop, area, false); }

    /** {@code anyArea}: take change events from every area. For a property
     * that has one value but whose events may carry another area id than
     * the one it is read with (the fan: read at 75, configured at 117). */
    private void watchRawNow(String key, int prop, int area, boolean anyArea) {
        android.car.hardware.property.CarPropertyManager.CarPropertyEventCallback cb =
            new android.car.hardware.property.CarPropertyManager.CarPropertyEventCallback() {
                @Override public void onChangeEvent(android.car.hardware.CarPropertyValue v) {
                    if (!anyArea && v.getAreaId() != area) return;
                    h.post(() -> ingest(key, Reading.ok(v.getValue())));
                }
                @Override public void onErrorEvent(int p, int a) {
                    if (!anyArea && a != area) return;
                    h.post(() -> ingest(key, Reading.error("prop " + p + " area " + a)));
                }
            };
        if (!car.watch(prop, cb)) {
            ingest(key, Reading.error("watch failed"));
        } else {
            Integer initial = car.readIntRaw(prop, area);
            if (initial != null) {
                ingest(key, Reading.ok(initial));
            } else {
                Boolean boolInitial = car.readHvacFlag(prop);
                if (boolInitial != null) ingest(key, Reading.ok(boolInitial));
            }
        }
    }

    /** Registers a continuous watch on a multi-area property. Each area change
     * publishes to the same key as {areaId, value}. */
    public void watchRawMultiArea(String key, int prop) {
        h.post(() -> {
            ensureConnected();
            watchRawMultiAreaNow(key, prop);
        });
    }

    /** The hub key for an event's area id, or null to drop the event. */
    interface AreaKey { String keyFor(int areaId); }

    /** One watch for a property that has a hub key per area. Only an addition
     * to that key's poll: a watch that fails or never fires is not an error,
     * the poll still reads. */
    private void watchByAreaNow(int prop, AreaKey keys) {
        android.car.hardware.property.CarPropertyManager.CarPropertyEventCallback cb =
            new android.car.hardware.property.CarPropertyManager.CarPropertyEventCallback() {
                @Override public void onChangeEvent(android.car.hardware.CarPropertyValue v) {
                    Object val = v.getValue();
                    String key = keys.keyFor(v.getAreaId());
                    if (key == null || !(val instanceof Integer)) return;
                    h.post(() -> ingest(key, Reading.ok(val)));
                }
                @Override public void onErrorEvent(int p, int a) { }   // the poll reports errors
            };
        if (!car.watch(prop, cb)) Log.i(CarAccess.TAG, "watch " + prop + " failed, poll only");
    }

    private void watchRawMultiAreaNow(String key, int prop) {
        android.car.hardware.property.CarPropertyManager.CarPropertyEventCallback cb =
            new android.car.hardware.property.CarPropertyManager.CarPropertyEventCallback() {
                @Override public void onChangeEvent(android.car.hardware.CarPropertyValue v) {
                    Object val = v.getValue();
                    if (!(val instanceof Integer)) return;
                    int area = v.getAreaId(); int iv = (Integer) val;
                    h.post(() -> ingest(key, Reading.ok(new int[]{area, iv})));
                }
                @Override public void onErrorEvent(int p, int a) {
                    h.post(() -> ingest(key, Reading.error("prop " + p + " area " + a)));
                }
            };
        if (!car.watch(prop, cb)) ingest(key, Reading.error("watch failed"));
    }

    /** Reads a property once without caching (debug/one-shot use). */
    // TODO: find spurious uses of this and replace with CarDataHub.read() or registerPoll(). Ok for debug. NOK for anything else.
    public void readRawOnce(int prop, int area, ReadCallback cb) {
        h.post(() -> { ensureConnected(); cb.onRead(car.readIntRaw(prop, area)); });
    }

    /** Reads a property of unknown type once, without caching (debug use). */
    // TODO: find spurious uses of this and replace with CarDataHub.read() or registerPoll(). Ok for debug. NOK for anything else.
    public void readAnyOnce(int prop, int area, char type, ReadCallback cb) {
        h.post(() -> { ensureConnected(); cb.onRead(car.readAny(prop, area, type)); });
    }

    /** Writes a property once without caching (debug/one-shot use). */
    // TODO: find spurious uses of this and replace with CarDataHub.apply() or cast(). Ok for debug. NOK for anything else.
    public void castRawOnce(int prop, int area, int value, BoolCallback cb) {
        h.post(() -> {
            ensureConnected();
            boolean ok = car.setIntRaw(prop, area, value);
            if (cb != null) cb.onResult(ok);
        });
    }

    // Connects if needed and re-arms discrete watches on reconnect.
    private void ensureConnected() {
        if (!car.isReady() && car.connect(ctx)) armDiscreteWatches();
    }

    // Runs on the car thread (ensureConnected is only called there), so the
    // watches and their first values are in the cache before the caller goes
    // on -- see watchRawNow().
    private void armDiscreteWatches() {
        // Register push watches for properties that support it.
        watchRawNow("car.gear", 289408001, 0);
        watchRawNow("car.park_mode", CarAccess.PARK_MODE, 0);
        watchRawNow("car.drive_mode", Modes.PROP_DRIVE, 0);
        watchRawNow("car.regen_mode", Modes.PROP_REGEN, 0);
        watchRawMultiAreaNow("car.door_pos", CarAccess.DOOR_POS);
        watchRawMultiAreaNow("car.window_pos", CarAccess.WINDOW_POS);
        watchRawMultiAreaNow("car.door_lock", CarAccess.DOOR_LOCK);
        watchRawNow("car.hvac_recirc", CarAccess.HVAC_RECIRC_ON, 75);
        watchRawNow("car.hvac_direction", 557846560, 0);
        watchRawNow("car.hvac_rear_defrost", CarAccess.HVAC_ELECTRIC_DEFROSTER_ON, 2);
        watchRawNow(HVAC_FRONT_DEFROST, CarAccess.HVAC_MAX_DEFROST, 75);
        watchRawNow(AEB, CarAccess.AEB_PROP, 0);
        watchRawNow(HVAC_FAN, Modes.HVAC_FAN, 75, true);
        watchByAreaNow(TireWarning.PROP, TireWarning::keyFor);
    }

    // Adapter from real Handler to HandlerLike interface (production code path).
    private static class HandlerAdapter implements HandlerLike {
        final Handler delegate;
        HandlerAdapter(Handler h) { delegate = h; }
        public void post(Runnable action) { delegate.post(action); }
        public void postDelayed(Runnable action, long delayMillis) { delegate.postDelayed(action, delayMillis); }
        public void removeCallbacks(Runnable action) { delegate.removeCallbacks(action); }
        public Looper getLooper() { return delegate.getLooper(); }
    }
}
