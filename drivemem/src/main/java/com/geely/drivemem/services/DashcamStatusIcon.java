package com.geely.drivemem.services;

import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;

import java.util.Locale;

/** Helpers for dashcam status display.
 *
 * Recording status lives in Drive Assist's own left sidebar status area rather
 * than Geely's SystemUI status bar. {@link #clearStale(Context)} cancels any
 * leftover notification from an earlier build so SystemUI stays clean. */
public final class DashcamStatusIcon {
    private static final String CH = "drivemem_dash_icon";
    private static final int NID_ICON = 88;

    private DashcamStatusIcon() {}

    /** One-shot cleanup of any leftover notification/channel from earlier builds. */
    public static void clearStale(Context ctx) {
        if (ctx == null) return;
        try {
            NotificationManager nm = (NotificationManager)
                ctx.getApplicationContext().getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            nm.cancel(NID_ICON);
            if (Build.VERSION.SDK_INT >= 26) {
                nm.deleteNotificationChannel(CH);
            }
        } catch (Throwable ignored) {}
    }

    public static String formatTimer(long elapsedSec) {
        long s = Math.max(0L, elapsedSec);
        return String.format(Locale.US, "%d:%02d", s / 60L, s % 60L);
    }
}
