package com.geely.drivemem.sensors;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import com.geely.drivemem.car.CarAccess;
import com.geely.drivemem.net.Updater;
import com.geely.drivemem.util.Clips;
import com.geely.drivemem.util.Prefs;

import java.util.concurrent.CopyOnWriteArrayList;

/** Sends authenticated dashcam mode, buffer, event, and manual-recording
 * broadcasts to modehelper (same PendingIntent sender-proof pattern as
 * {@link DashBrake}). */
public final class DashEvents {
    public static final String ACTION_DASHCAM = "com.geely.modehelper.DASHCAM";
    public static final String ACTION_EVENT = "com.geely.modehelper.DASH_EVENT";
    public static final String EXTRA_ACTION = "action";
    public static final String EXTRA_TAG = "tag";
    public static final String EXTRA_CUE = "cue";
    public static final String EXTRA_TS_MS = "ts_ms";
    public static final String EXTRA_FROM = "from";

    public static final String EV_EVENT = "event";
    public static final String EV_MANUAL_START = "manual_start";
    public static final String EV_MANUAL_STOP = "manual_stop";

    public interface Listener { void onDashStateChanged(); }

    private static final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private static volatile PendingIntent senderProof;
    // Optimistic local manual state for instant UI feedback while modehelper
    // opens/closes the segment (within ASK_GRACE_MS).
    private static volatile long manualAskedAtMs;
    private static volatile boolean manualAskedOn;
    private static volatile long manualLocalSinceMs;

    private DashEvents() {}

    public static void addListener(Listener l) { if (l != null) listeners.addIfAbsent(l); }
    public static void removeListener(Listener l) { if (l != null) listeners.remove(l); }

    private static void notifyListeners() {
        for (Listener l : listeners) {
            try { l.onDashStateChanged(); } catch (Throwable ignored) {}
        }
    }

    private static PendingIntent proof(Context app) {
        PendingIntent p = senderProof;
        if (p == null) {
            p = PendingIntent.getBroadcast(app, 1,
                new Intent(ACTION_EVENT + ".FROM").setPackage(app.getPackageName()),
                PendingIntent.FLAG_IMMUTABLE);
            senderProof = p;
        }
        return p;
    }

    /** Switches dashcam mode ("off" | "events" | "continuous") in Prefs and modehelper. */
    public static void setMode(Context ctx, String mode) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext();
        Prefs.setDashcamMode(app, mode);
        Clips.askedMode(mode);
        int on = "off".equals(mode) ? 0 : "events".equals(mode) ? 2 : 1;
        try {
            app.sendBroadcast(com.geely.drivemem.controls.HelperProof.attach(app,
                new Intent(ACTION_DASHCAM)
                .setClassName(Updater.HELPER_PKG, "com.geely.modehelper.DashReceiver")
                .putExtra("mode", mode)
                .putExtra("on", on)));
        } catch (Throwable t) {
            Log.w(CarAccess.TAG, "dash mode broadcast failed: " + t);
        }
        notifyListeners();
    }

    /** Updates the Events-mode pre/post clip buffer (6, 10 or 30 s). */
    public static void setBufferSec(Context ctx, int sec) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext();
        int norm = Prefs.normalizeDashcamBufferSec(sec);
        Prefs.setDashcamBufferSec(app, norm);
        try {
            app.sendBroadcast(com.geely.drivemem.controls.HelperProof.attach(app,
                new Intent("com.geely.modehelper.SET_MODE")
                .setPackage(Updater.HELPER_PKG)
                .putExtra("dashcam_buffer_s", norm)));
        } catch (Throwable t) {
            Log.w(CarAccess.TAG, "dash buffer broadcast failed: " + t);
        }
    }

    /** Triggers an automatic dashcam event (impact, emergency brake, crash). */
    public static void triggerEvent(Context ctx, String tag, String cue, long tsMs) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext();
        try {
            app.sendBroadcast(new Intent(ACTION_EVENT)
                .setPackage(Updater.HELPER_PKG)
                .putExtra(EXTRA_ACTION, EV_EVENT)
                .putExtra(EXTRA_TAG, tag)
                .putExtra(EXTRA_CUE, cue)
                .putExtra(EXTRA_TS_MS, tsMs)
                .putExtra(EXTRA_FROM, proof(app)));
        } catch (Throwable t) {
            Log.w(CarAccess.TAG, "dash event broadcast failed: " + t);
        }
        notifyListeners();
    }

    /** Starts a manual long recording (auto-held in keep/). */
    public static void startManual(Context ctx) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext();
        long now = System.currentTimeMillis();
        manualAskedOn = true;
        manualAskedAtMs = now;
        manualLocalSinceMs = now;
        try {
            app.sendBroadcast(new Intent(ACTION_EVENT)
                .setPackage(Updater.HELPER_PKG)
                .putExtra(EXTRA_ACTION, EV_MANUAL_START)
                .putExtra(EXTRA_FROM, proof(app)));
        } catch (Throwable t) {
            Log.w(CarAccess.TAG, "dash manual start failed: " + t);
        }
        notifyListeners();
    }

    /** Stops an active manual long recording. */
    public static void stopManual(Context ctx) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext();
        manualAskedOn = false;
        manualAskedAtMs = System.currentTimeMillis();
        manualLocalSinceMs = 0L;
        try {
            app.sendBroadcast(new Intent(ACTION_EVENT)
                .setPackage(Updater.HELPER_PKG)
                .putExtra(EXTRA_ACTION, EV_MANUAL_STOP)
                .putExtra(EXTRA_FROM, proof(app)));
        } catch (Throwable t) {
            Log.w(CarAccess.TAG, "dash manual stop failed: " + t);
        }
        notifyListeners();
    }

    /** Toggles manual long recording on/off and returns the new target state. */
    public static boolean toggleManual(Context ctx) {
        boolean active = isManualActive(ctx);
        if (active) stopManual(ctx); else startManual(ctx);
        return !active;
    }

    /** Non-null during ASK_GRACE_MS after a manual toggle (zero disk I/O). */
    public static Boolean optimisticManualActive() {
        long age = System.currentTimeMillis() - manualAskedAtMs;
        if (manualAskedAtMs > 0 && age >= 0 && age < Clips.ASK_GRACE_MS) return manualAskedOn;
        return null;
    }

    /** Local start timestamp for the current manual request (zero disk I/O). */
    public static long localManualSinceMs() {
        return manualLocalSinceMs;
    }

    /** Honest manual-recording state: optimistic during ASK_GRACE_MS, then recorder.state. */
    public static boolean isManualActive(Context ctx) {
        if (ctx == null) return false;
        Boolean opt = optimisticManualActive();
        if (opt != null) return opt;
        Clips.Status st = Clips.recorderStatus(ctx);
        return st != null && st.isManual();
    }

    /** Start wall-clock ms of the active manual recording, or 0 when inactive. */
    public static long manualSinceMs(Context ctx) {
        if (!isManualActive(ctx)) return 0L;
        Clips.Status st = Clips.recorderStatus(ctx);
        if (st != null && st.isManual() && st.manualSinceMs > 0) return st.manualSinceMs;
        return manualLocalSinceMs;
    }
}
