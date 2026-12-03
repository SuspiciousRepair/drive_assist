package com.geely.drivemem.car;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.SystemClock;
import android.util.Log;

import com.geely.drivemem.controls.LightGate;
import com.geely.drivemem.controls.SunSchedule;

/** The light around the car, as its 360 cameras see it, in the hub.
 *
 * modehelper owns the cameras (its dashcam recorder). While "Sun and
 * cameras" is picked it keeps them on, also with the dashcam Off, and sends
 * the mean grey of the four-camera picture every 5 seconds: 0 (black) to
 * 255 (white). This puts it in the hub as {@link #LEVEL} and, through
 * {@link LightGate}, as {@link #DARK}. A change of {@link #DARK} makes
 * SunSchedule set the car to its Dark look or back to its schedule
 * (SunSchedule.darkPlace), and writes one line in files/car-events.log.
 *
 * No reading comes with the car off or on a car with no 360 cameras; the
 * two keys then say "not available" ({@link #expire}).
 *
 * The sender is proven the same way as in {@link HelperEvents}. */
public final class CameraLight {
    private CameraLight() {}

    /** Hub key: light level 0..255, in steps of {@link #STEP} (Integer). */
    public static final String LEVEL = "light.camera";
    /** Hub key: 1 when it is dark around the car, else 0 (Integer). */
    public static final String DARK = "light.dark";

    static final String ACTION = "com.geely.drivemem.CAR_LIGHT";
    static final String EXTRA_LEVEL = "level";
    /** The hub gets the level in steps, so camera noise does not republish. */
    static final int STEP = 4;

    private static final LightGate gate = new LightGate();
    private static volatile boolean registered;

    /** Registers the receiver; idempotent. */
    public static void ensureRegistered(Context ctx) {
        if (registered) return;
        registered = true;
        final Context app = ctx.getApplicationContext();
        try {
            app.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent it) {
                    String from = null;
                    try {
                        PendingIntent pi = it.getParcelableExtra(HelperEvents.EXTRA_FROM);
                        if (pi != null) from = pi.getCreatorPackage();
                    } catch (Throwable ignored) {}
                    Integer level = clean(from, it.getIntExtra(EXTRA_LEVEL, -1));
                    // Not picked (any more): a late level is not taken.
                    if (level != null && SunSchedule.choice(app) == SunSchedule.LIGHT) onLevel(app, level);
                }
            }, new IntentFilter(ACTION));
        } catch (Throwable t) {
            Log.w(CarAccess.TAG, "camera light receiver: " + t);
        }
    }

    /** Pure: the level to take, or null when the sender is not ModeHelper
     * or the level is not 0..255. */
    static Integer clean(String creatorPackage, int level) {
        return HelperEvents.HELPER.equals(creatorPackage) && level >= 0 && level <= 255 ? level : null;
    }

    /** Pure: the level as the hub gets it. */
    static int step(int level) {
        return Math.min(255, (level + STEP / 2) / STEP * STEP);
    }

    private static void onLevel(Context app, int level) {
        long now = SystemClock.elapsedRealtime();
        boolean changed, dark, first;
        synchronized (gate) {
            first = gate.stale(now);
            changed = gate.update(level, now);
            dark = gate.dark(now);
        }
        CarActor hub = CarActor.get(app);
        hub.inject(LEVEL, step(level));
        if (first || changed) hub.inject(DARK, dark ? 1 : 0);
        if (changed) {
            LockEventLog.write(app, "light: " + (dark ? "dark" : "light") + " around the car, level " + level);
            SunSchedule.sync(app);
        } else if (!dark && com.geely.drivemem.util.Prefs.getSunCameraDark(app)) {
            // The car is still on the Dark we set and the cameras do not say
            // dark: a gate that started again (readings stopped for a while,
            // the app was updated) has no change to report. Put it right now.
            SunSchedule.sync(app);
        }
        // And when the readings stop while the car is on our Dark: the gate
        // goes stale without a reading to say so.
        STALE.removeCallbacks(STALE_SYNC);
        if (dark) {
            staleApp = app;
            STALE.postDelayed(STALE_SYNC, LightGate.STALE_MS + 1_000L);
        }
    }

    private static final android.os.Handler STALE = new android.os.Handler(android.os.Looper.getMainLooper());
    private static volatile Context staleApp;
    private static final Runnable STALE_SYNC = () -> {
        Context app = staleApp;
        if (app != null) SunSchedule.sync(app);
    };

    /** The choice left "Sun and cameras": the old readings say nothing any
     * more, and the two keys say "not available" at once. */
    public static void reset(Context ctx) {
        boolean had;
        synchronized (gate) { had = !gate.stale(SystemClock.elapsedRealtime()); gate.reset(); }
        STALE.removeCallbacks(STALE_SYNC);
        if (!had) return;
        CarActor hub = CarActor.get(ctx);
        hub.injectReading(LEVEL, CarActor.Reading.NOT_AVAILABLE);
        hub.injectReading(DARK, CarActor.Reading.NOT_AVAILABLE);
    }

    /** Whether the cameras say it is dark around the car now. */
    public static boolean dark() {
        synchronized (gate) { return gate.dark(SystemClock.elapsedRealtime()); }
    }

    /** With no reading for a while, the hub keys say "not available". For
     * the watchdog tick; cheap, and the hub drops a reading that is no change. */
    public static void expire(Context ctx) {
        boolean stale;
        synchronized (gate) { stale = gate.stale(SystemClock.elapsedRealtime()); }
        if (!stale) return;
        CarActor hub = CarActor.get(ctx);
        hub.injectReading(LEVEL, CarActor.Reading.NOT_AVAILABLE);
        hub.injectReading(DARK, CarActor.Reading.NOT_AVAILABLE);
    }
}
