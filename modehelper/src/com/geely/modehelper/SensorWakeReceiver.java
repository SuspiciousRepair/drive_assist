package com.geely.modehelper;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.util.Log;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** {@code SENSOR_WAKE}: restarts the head unit's sensor chip, through the
 * local root shell, when Drive Assist sees that the motion sensor sends
 * nothing while the car drives (see {@link SensorWakePolicy} for the fault
 * and the command).
 *
 * Send it ordered: the result data is "ok", "wait" (one ran less than
 * {@link SensorWakePolicy#MIN_GAP_MS} ago), "no_file" (this head unit has no
 * such reset), "adb" (the root shell did not open) or "error". The result
 * extras carry {@code stuck} (boolean) when the chip's log was read.
 *
 * Exported because Drive Assist is another app. A caller cannot name a
 * file or a command: it can only ask for this one restart, and gets at most
 * one in five minutes. */
public class SensorWakeReceiver extends BroadcastReceiver {
    static final String TAG = "ModeHelper";
    static final String ACTION = "com.geely.modehelper.SENSOR_WAKE";

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final Object LOCK = new Object();
    private static long lastMs;

    @Override public void onReceive(Context ctx, Intent i) {
        if (i == null || !ACTION.equals(i.getAction())) return;
        if (!CallerProof.fromDriveAssist(i)) {
            Log.w(TAG, "sensor wake: ignored unauthenticated broadcast");
            return;
        }
        final Context app = ctx.getApplicationContext();
        long now = SystemClock.elapsedRealtime();
        synchronized (LOCK) {
            if (!SensorWakePolicy.allowed(now, lastMs)) {
                Log.i(TAG, "sensor wake: refused, one ran " + (now - lastMs) / 1000 + " s ago");
                if (isOrderedBroadcast()) setResult(Activity.RESULT_FIRST_USER, "wait", null);
                return;
            }
            // Taken now, not when it ends: a second request must not queue.
            lastMs = now;
        }
        // The root shell can take seconds (it may have to open ADB).
        final PendingResult pr = goAsync();
        try {
            WORKER.execute(() -> {
                String code = "error";
                Boolean stuck = null;
                try {
                    LocalAdbShell adb = OemText.openAdb(app);
                    if (adb == null) {
                        code = "adb";
                    } else {
                        String out = adb.execute(SensorWakePolicy.command());
                        code = SensorWakePolicy.result(out);
                        stuck = SensorWakePolicy.wasStuck(out);
                        if ("error".equals(code)) Log.w(TAG, "sensor wake: " + out.trim());
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "sensor wake: " + t);
                } finally {
                    Log.i(TAG, "sensor wake: " + code + (stuck != null ? ", chip log stuck=" + stuck : ""));
                    answer(pr, code, stuck);
                }
            });
        } catch (Throwable t) {
            answer(pr, "error", null);
        }
    }

    private static void answer(PendingResult pr, String code, Boolean stuck) {
        try {
            android.os.Bundle b = new android.os.Bundle();
            if (stuck != null) b.putBoolean("stuck", stuck);
            pr.setResult("ok".equals(code) ? Activity.RESULT_OK : Activity.RESULT_FIRST_USER, code, b);
        } catch (Throwable ignored) {
            // not sent ordered: there is no result to set
        }
        pr.finish();
    }
}
