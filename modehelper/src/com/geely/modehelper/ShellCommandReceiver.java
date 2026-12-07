package com.geely.modehelper;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** ADB/shell-only entry point for documented {@code adb shell am broadcast}
 * commands ({@code SET_ADB}, {@code SET_ADB_ALWAYS}, {@code SET_TRUSTED_WIFI},
 * {@code DASHCAM}, {@code INSTALL_APK}).
 *
 * Protected by {@code android.permission.DUMP} in {@code AndroidManifest.xml}:
 * {@code adb} / {@code root} holds {@code DUMP}, while normal apps (including
 * Drive Assist and untrusted third-party apps) do not. Drive Assist reaches
 * the regular receivers directly with an OS-verified {@link CallerProof}
 * {@code PendingIntent}, so neither path double-executes and untrusted apps
 * are blocked from both. */
public final class ShellCommandReceiver extends BroadcastReceiver {
    private static final String TAG = "ModeHelper";

    @Override public void onReceive(Context ctx, Intent i) {
        if (ctx == null || i == null) {
            return;
        }
        String action = i.getAction();
        if (AdbControl.ACTION_SET.equals(action) || AdbControl.ACTION_SET_ALWAYS.equals(action)) {
            AdbReceiver.handleTrusted(ctx, i);
        } else if (WifiGuardReceiver.ACTION_SET_TRUSTED.equals(action)) {
            WifiGuardReceiver.handleTrustedSsid(ctx.getApplicationContext(), i);
        } else if ("com.geely.modehelper.DASHCAM".equals(action)) {
            DashReceiver.handleTrusted(ctx, i);
        } else if (InstallReceiver.INSTALL_APK.equals(action)) {
            InstallReceiver.handleTrusted(ctx, i);
        } else {
            Log.w(TAG, "shell cmd: unknown action " + action);
        }
    }
}
