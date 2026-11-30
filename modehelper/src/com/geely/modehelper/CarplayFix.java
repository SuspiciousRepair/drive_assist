package com.geely.modehelper;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.DropBoxManager;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The "CarPlay night fix" integration: the car's lamps no longer make
 * CarPlay go dark. See {@link CarplayFixPolicy} for the change itself.
 *
 * Off until the owner turns it on. On: a copy of the car's phone projection
 * service is made on the car, with the one call removed, and bind-mounted
 * over the original through the local root shell. /system is never written.
 *
 * Easy to undo:
 *  - Off unmounts the copy and deletes {@link CarplayFixPolicy#DIR};
 *  - a reboot drops the mount; {@link #reapply} puts it back, with the same
 *    checks, only while the switch is on;
 *  - a crash of the service (DropBox) while the switch is on takes the copy
 *    away at once and turns the switch off. The service then starts again
 *    from the factory file.
 *
 * Only in Park: mounting and unmounting restart the service, and a phone
 * session that is open at that moment drops. On, Off and the reapply after
 * a boot wait for Park when the car is not in it ({@link #onGear}). The
 * crash removal does not wait: the service is down already.
 *
 * The service is installed as a file in a place the package manager
 * scanned at boot, and it is started from that path. An install as an
 * update of the system app was tried first and does not work on this car:
 * the service then fails to find its own classes, also with the factory
 * file (2026-11-29).
 *
 * All work runs on one worker thread, in order. State is in our prefs: this
 * app owns it; Drive Assist asks with STATUS and keeps nothing. */
final class CarplayFix {
    private CarplayFix() {}

    static final String TAG = "ModeHelper";
    static final String PREFS = "modehelper";
    static final String K_ON = "cpfix_on";
    static final String K_RESULT = "cpfix_result";    // last result code, see below
    static final String K_NOTE = "cpfix_note";
    static final String K_PENDING = "cpfix_pending";  // a job waiting for Park: install, remove or reapply

    // Result codes, given to Drive Assist in STATUS. NONE: the car's file is
    // not the known one. CRASH: taken off after the service crashed.
    static final String OK = "ok", NONE = "none", ADB = "adb", CRASH = "crash", ERROR = "error";

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    /** "patch", "mount" or "remove" while a job runs, else null. */
    private static volatile String step;
    /** The last gear ModeHelperService read; null until its first poll. */
    private static volatile Integer gear;

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }

    static boolean busy() { return step != null; }

    static void turnOn(Context ctx) { request(ctx.getApplicationContext(), OemTextPolicy.INSTALL); }

    static void turnOff(Context ctx) { request(ctx.getApplicationContext(), OemTextPolicy.REMOVE); }

    /** After a boot, or after this app was updated: puts the copy back while
     * the switch is on. A copy that is still mounted is left alone, so
     * calling it again does no harm. */
    static void reapply(Context ctx) {
        final Context app = ctx.getApplicationContext();
        if (!prefs(app).getBoolean(K_ON, false)) return;
        request(app, OemTextPolicy.REAPPLY);
    }

    /** Runs the job now in Park, else keeps it until Park. */
    private static synchronized void request(Context app, String job) {
        if (OemTextPolicy.mayRestartApps(gear)) {
            prefs(app).edit().remove(K_PENDING).commit();
            start(app, job);
            return;
        }
        String next = OemTextPolicy.nextPending(prefs(app).getString(K_PENDING, null), job);
        prefs(app).edit().putString(K_PENDING, next).commit();
        Log.i(TAG, "carplay fix: " + next + " waits for Park (gear " + gear + ")");
    }

    private static void start(Context app, String job) {
        step = OemTextPolicy.REMOVE.equals(job) ? "remove" : "patch";
        WORKER.execute(() -> {
            try {
                if (OemTextPolicy.REMOVE.equals(job)) remove(app);
                else apply(app, job);
            } catch (Throwable t) {
                Log.w(TAG, "carplay fix " + job + ": " + t);
                result(app, ERROR, String.valueOf(t.getMessage()));
            } finally {
                step = null;
            }
        });
    }

    /** Every poll of ModeHelperService: the gear, and in Park the job that
     * waited for it. Cheap when nothing waits: one prefs read. */
    static void onGear(Context ctx, Integer g) {
        gear = g;
        if (!OemTextPolicy.mayRestartApps(g)) return;
        final Context app = ctx.getApplicationContext();
        String job;
        synchronized (CarplayFix.class) {
            job = prefs(app).getString(K_PENDING, null);
            if (job == null || job.isEmpty()) return;
            prefs(app).edit().remove(K_PENDING).commit();
        }
        if (OemTextPolicy.REAPPLY.equals(job) && !prefs(app).getBoolean(K_ON, false)) return;
        Log.i(TAG, "carplay fix: in Park, running " + job);
        start(app, job);
    }

    /** True in Park. Out of Park the job stops here and waits for Park. */
    private static boolean stillParked(Context app, String job) {
        if (OemTextPolicy.mayRestartApps(gear)) return true;
        synchronized (CarplayFix.class) {
            String next = OemTextPolicy.nextPending(prefs(app).getString(K_PENDING, null), job);
            prefs(app).edit().putString(K_PENDING, next).commit();
        }
        Log.i(TAG, "carplay fix: left Park, " + job + " waits for Park");
        return false;
    }

    private static void result(Context app, String code, String note) {
        prefs(app).edit().putString(K_RESULT, code).putString(K_NOTE, note == null ? "" : note).commit();
        Log.i(TAG, "carplay fix: " + code + (note == null || note.isEmpty() ? "" : " (" + note + ")"));
    }

    /** The car's file is not the known one: nothing was changed, and the
     * switch goes off, so a boot does not try again for nothing. */
    private static void none(Context app, String note) {
        prefs(app).edit().putBoolean(K_ON, false).commit();
        result(app, NONE, note);
    }

    private static void apply(Context app, String job) throws Exception {
        LocalAdbShell adb = OemText.openAdb(app);
        if (adb == null) { result(app, ADB, null); return; }
        // The owner's choice is saved first, so a job that then waits for
        // Park, or a boot before it ran, still ends with the switch on.
        if (OemTextPolicy.INSTALL.equals(job)) prefs(app).edit().putBoolean(K_ON, true).commit();

        if (CarplayFixPolicy.mounted(adb.execute(CarplayFixPolicy.mountedCommand()))) {
            result(app, OK, null);
            return;
        }
        if (!stillParked(app, OemTextPolicy.REAPPLY)) return;

        // The checks that protect the car. An update of the service in /data
        // (not from us) is another file at another path: left alone.
        String at = app.getPackageManager().getApplicationInfo(CarplayFixPolicy.PKG, 0).sourceDir;
        if (!CarplayFixPolicy.TARGET.equals(at)) { none(app, "service is at " + at); return; }
        File apk = new File(CarplayFixPolicy.TARGET);
        String sha = OemTextPolicy.sha256(apk);
        if (!CarplayFixPolicy.APK_SHA256.equals(sha)) { none(app, "other version (" + sha.substring(0, 12) + ")"); return; }

        File stage = new File(app.getFilesDir(), "carplay-fix-stage");
        if (!stage.isDirectory() && !stage.mkdirs()) throw new IOException("mkdir " + stage);
        File out = new File(stage, "ConnAdaptor.apk");
        try {
            byte[] dex = ApkRewrite.read(apk, CarplayFixPolicy.DEX);
            if (dex == null) { none(app, "no " + CarplayFixPolicy.DEX); return; }
            byte[] patched;
            try { patched = CarplayFixPolicy.patchDex(dex); }
            catch (IllegalArgumentException e) { none(app, e.getMessage()); return; }
            ApkRewrite.replace(apk, out, CarplayFixPolicy.DEX, patched);

            step = "mount";
            if (!stillParked(app, OemTextPolicy.REAPPLY)) return;
            String res = adb.execute(CarplayFixPolicy.mountCommand(out.getAbsolutePath()));
            if (!res.contains(CarplayFixPolicy.MOUNTED)) {
                // Nothing of ours stays half done.
                adb.execute(CarplayFixPolicy.unmountCommand(false));
                result(app, ERROR, "mount: " + res);
                return;
            }
            result(app, OK, null);
        } finally {
            out.delete();                                // gone already when the move worked
        }
    }

    private static void remove(Context app) throws Exception {
        if (!stillParked(app, OemTextPolicy.REMOVE)) return;
        LocalAdbShell adb = OemText.openAdb(app);
        if (adb == null) { result(app, ADB, null); return; }
        // Off first, so nothing mounts it again while this runs.
        prefs(app).edit().putBoolean(K_ON, false).commit();
        String out = adb.execute(CarplayFixPolicy.unmountCommand(true));
        if (!out.contains(CarplayFixPolicy.REMOVED)) throw new IOException("unmount: " + out);
        prefs(app).edit().remove(K_RESULT).remove(K_NOTE).commit();
        Log.i(TAG, "carplay fix: removed");
    }

    // ---------------------------------------------------------------- crashes

    /** Called once by ModeHelperService: watches DropBox for a crash of the
     * service while our copy is on. */
    static void watchCrashes(Context ctx) {
        final Context app = ctx.getApplicationContext();
        app.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                String tag = i.getStringExtra(DropBoxManager.EXTRA_TAG);
                if (!"system_app_crash".equals(tag)) return;
                if (!prefs(app).getBoolean(K_ON, false)) return;
                final long at = i.getLongExtra(DropBoxManager.EXTRA_TIME, 0);
                WORKER.execute(() -> {
                    try { onCrash(app, tag, at); }
                    catch (Throwable t) { Log.w(TAG, "carplay fix crash: " + t); }
                });
            }
        }, new IntentFilter(DropBoxManager.ACTION_DROPBOX_ENTRY_ADDED));
    }

    private static void onCrash(Context app, String tag, long at) throws Exception {
        DropBoxManager db = (DropBoxManager) app.getSystemService(Context.DROPBOX_SERVICE);
        if (db == null) return;
        DropBoxManager.Entry e = db.getNextEntry(tag, at - 1);
        String text = null;
        if (e != null) {
            try { text = e.getText(4096); } finally { e.close(); }
        }
        if (!CarplayFixPolicy.PKG.equals(OemTextPolicy.crashedPackage(text))) return;
        if (!prefs(app).getBoolean(K_ON, false)) return;
        Log.w(TAG, "carplay fix: the service crashed with our copy, taking it away");
        // No Park check and no restart: the service is down already, and it
        // opens the factory file when the car starts it again. The switch
        // goes off only once the copy is gone, so a failed try is repeated
        // at the next crash.
        LocalAdbShell adb = OemText.openAdb(app);
        if (adb == null) { result(app, ADB, "crashed, copy still mounted, next crash tries again"); return; }
        String out = adb.execute(CarplayFixPolicy.unmountCommand(false));
        if (!out.contains(CarplayFixPolicy.REMOVED)) {
            result(app, ERROR, "crashed, removal failed, next crash tries again: " + out);
            return;
        }
        prefs(app).edit().putBoolean(K_ON, false).remove(K_PENDING).commit();
        result(app, CRASH, null);
    }

    // ---------------------------------------------------------------- status

    /** For Drive Assist's page. state: "busy", "on", "off" or "error". */
    static Bundle status(Context ctx) {
        SharedPreferences p = prefs(ctx);
        Bundle b = new Bundle();
        String s = step;
        String pending = p.getString(K_PENDING, null);
        // A job waiting for Park shows as busy, step "park".
        if (s == null && pending != null && !pending.isEmpty()) s = "park";
        String res = p.getString(K_RESULT, "");
        String state = s != null ? "busy"
            : p.getBoolean(K_ON, false) ? (OK.equals(res) ? "on" : "error")
            : (res.isEmpty() || OK.equals(res) ? "off" : "error");
        b.putString("state", state);
        if (s != null) b.putString("step", s);
        b.putString("result", res);
        b.putString("note", p.getString(K_NOTE, ""));
        return b;
    }
}
