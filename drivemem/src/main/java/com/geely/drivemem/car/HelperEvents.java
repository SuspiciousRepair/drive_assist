package com.geely.drivemem.car;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.util.Log;

/** Lines from ModeHelper for files/car-events.log.
 *
 * ModeHelper has no log that lasts (logcat keeps minutes). It sends
 * {@link #ACTION} with one line, for example what it sent to the cluster
 * after a car start, and this writes it next to the lock lines.
 *
 * Any app can send this broadcast, and on this Android (9) a receiver
 * cannot see who sent it. So each message carries {@link #EXTRA_FROM}, a
 * PendingIntent ModeHelper made: the system records which package made a
 * PendingIntent, and no other app can fake that. A line without one from
 * ModeHelper is dropped. */
public final class HelperEvents {
    static final String ACTION = "com.geely.drivemem.CAR_EVENT";
    static final String EXTRA_LINE = "line";
    static final String EXTRA_FROM = "from";
    static final String HELPER = "com.geely.modehelper";
    /** A line longer than this is cut: the log is for short lines. */
    static final int MAX_LINE = 300;

    private static volatile boolean registered;

    private HelperEvents() {}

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
                        PendingIntent pi = it.getParcelableExtra(EXTRA_FROM);
                        if (pi != null) from = pi.getCreatorPackage();
                    } catch (Throwable ignored) {}
                    String line = clean(from, it.getStringExtra(EXTRA_LINE));
                    if (line == null) {
                        Log.w("DriveMem", "car event ignored (from " + from + ")");
                        return;
                    }
                    LockEventLog.write(app, line);
                }
            }, new IntentFilter(ACTION));
        } catch (Throwable t) {
            Log.w("DriveMem", "car event receiver: " + t);
        }
    }

    /** Pure: the line to write, or null when the sender is not ModeHelper or
     * there is no line. One line only (no tab or line break), at most
     * MAX_LINE characters. */
    static String clean(String creatorPackage, String line) {
        if (!HELPER.equals(creatorPackage) || line == null) return null;
        String s = line.replaceAll("[\\t\\r\\n]+", " ").trim();
        if (s.isEmpty()) return null;
        return s.length() > MAX_LINE ? s.substring(0, MAX_LINE) : s;
    }
}
