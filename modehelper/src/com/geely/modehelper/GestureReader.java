package com.geely.modehelper;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.util.Log;

import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Keeps Drive Assist's root gesture reader (com.geely.drivemem.gesture.TouchDaemon)
 * running while Drive Assist's gestures "On any screen" switch is on. Drive
 * Assist reads it itself (GestureLink); this class only starts it, because
 * that needs the root adb shell, which only modehelper may open
 * (WRITE_SECURE_SETTINGS).
 *
 * The same rule for ADB as the CAN reader (CanReader): use a window that is
 * already open; only when the reader is gone AND ADB is closed, open ADB,
 * start it, and close ADB again within seconds. The reader exits by itself
 * when Drive Assist is updated (its apk path changes), so each update costs
 * one such start. Every opening is counted and logged. */
final class GestureReader {
    static final String TAG = "ModeHelper";
    static final String PREF_ENABLED = "gestures";

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "gesture-reader");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicBoolean busy = new AtomicBoolean(false);
    private static volatile long lastCheckMs = 0;

    private GestureReader() {}

    static boolean enabled(Context ctx) {
        return prefs(ctx).getBoolean(PREF_ENABLED, false);
    }

    static void setEnabled(Context ctx, boolean on) {
        if (enabled(ctx) == on) return;
        prefs(ctx).edit().putBoolean(PREF_ENABLED, on)
            .putInt("gest_fails", 0).putLong("gest_last_attempt", 0).apply();
        Log.i(TAG, "gestures: switch " + (on ? "ON" : "OFF"));
        lastCheckMs = 0;   // act on the next tick, not in a minute
    }

    /** From the 4 s poll loop. Real work about once a minute, on its own thread. */
    static void tick(Context ctx) {
        long now = System.currentTimeMillis();
        if (lastCheckMs != 0 && now - lastCheckMs < CanReaderPolicy.CHECK_EVERY_MS && now >= lastCheckMs) return;
        if (!busy.compareAndSet(false, true)) return;
        lastCheckMs = now;
        final Context app = ctx.getApplicationContext();
        WORKER.execute(() -> {
            try { check(app); }
            catch (Throwable t) { Log.w(TAG, "gestures: " + t); }
            finally { busy.set(false); }
        });
    }

    private static void check(Context ctx) throws Exception {
        boolean on = enabled(ctx);
        boolean adbOn = AdbControl.isEnabled(ctx);
        LocalAdbShell adb = new LocalAdbShell();

        if (!on) {
            // Stop it, but never open ADB just for that: it only reads, and
            // Drive Assist ignores it while the switch is off.
            if (prefs(ctx).getBoolean("gest_started", false) && adbOn && adb.portOpen(1000)) {
                try {
                    adb.execute(GestureReaderPolicy.stopCommand());
                    prefs(ctx).edit().remove("gest_started").apply();
                    Log.i(TAG, "gestures: switch is off, reader stopped");
                } catch (Exception ignored) {}
            }
            return;
        }
        if (probe()) return;

        SharedPreferences p = prefs(ctx);
        long now = System.currentTimeMillis();
        int fails = p.getInt("gest_fails", 0);
        if (now < CanReaderPolicy.nextAttemptAt(p.getLong("gest_last_attempt", 0), fails)) return;
        p.edit().putLong("gest_last_attempt", now).apply();

        boolean weOpened = false;
        int openToken = 0;
        try {
            if (!adbOn) {
                if (!AdbControl.set(ctx, true, CanReaderPolicy.ADB_WINDOW_MINUTES)) { fail(ctx, "could not switch ADB on"); return; }
                weOpened = true;
                openToken = AdbControl.openCount();
                int opens = p.getInt("gest_adb_opens", 0) + 1;
                p.edit().putInt("gest_adb_opens", opens).putLong("gest_adb_opened_at", now).apply();
                Log.i(TAG, "gestures: opened ADB to start the touch reader (opening #" + opens + ")");
            }
            if (!waitPort(adb, 15_000)) { fail(ctx, "nothing on 127.0.0.1:5555"); return; }
            start(ctx, adb);
        } finally {
            if (weOpened) closeIfStillOurs(ctx, openToken);
        }
    }

    private static void start(Context ctx, LocalAdbShell adb) throws Exception {
        int h = ctx.getResources().getDisplayMetrics().heightPixels;
        String out = adb.execute(GestureReaderPolicy.launchCommand(h));
        if (out.contains(GestureReaderPolicy.NO_APK)) { fail(ctx, "Drive Assist apk not found"); return; }
        if (!out.contains(GestureReaderPolicy.LAUNCHED)) { fail(ctx, "launch: " + out); return; }
        boolean up = false;
        for (int i = 0; i < 40 && !up; i++) { Thread.sleep(250); up = probe(); }
        if (!up) { fail(ctx, "@" + GestureReaderPolicy.SOCKET + " did not come up"); return; }
        String inspect = adb.execute(GestureReaderPolicy.inspectCommand());
        if (!CanReaderPolicy.inspectOk(inspect)) { fail(ctx, "not root/su outside adbd's group: " + inspect); return; }
        prefs(ctx).edit().putBoolean("gest_started", true).putInt("gest_fails", 0).apply();
        Log.i(TAG, "gestures: touch reader started");
    }

    private static void fail(Context ctx, String why) {
        SharedPreferences p = prefs(ctx);
        int fails = p.getInt("gest_fails", 0) + 1;
        p.edit().putInt("gest_fails", fails).apply();
        Log.w(TAG, "gestures: start failed (#" + fails + "): " + why);
    }

    /** The reader answers on its socket with "hello 1". */
    static boolean probe() {
        LocalSocket s = new LocalSocket();
        try {
            s.connect(new LocalSocketAddress(GestureReaderPolicy.SOCKET, LocalSocketAddress.Namespace.ABSTRACT));
            s.setSoTimeout(2000);
            InputStream in = s.getInputStream();
            byte[] b = new byte[8];
            int n = 0;
            while (n < b.length) {
                int r = in.read(b, n, b.length - n);
                if (r < 0) break;
                n += r;
            }
            return n == 8 && new String(b, "US-ASCII").equals("hello 1\n");
        } catch (Exception e) {
            return false;
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    private static void closeIfStillOurs(Context ctx, int token) {
        if (AdbControl.openCount() != token || WifiGuardReceiver.isActive()) {
            Log.i(TAG, "gestures: ADB was claimed by something else meanwhile, leaving it on");
            return;
        }
        AdbControl.set(ctx, false, 0);
        Log.i(TAG, "gestures: closed ADB again");
    }

    private static boolean waitPort(LocalAdbShell adb, long ms) throws InterruptedException {
        long until = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < until) {
            if (adb.portOpen(1000)) return true;
            Thread.sleep(500);
        }
        return false;
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("modehelper", Context.MODE_PRIVATE);
    }
}
