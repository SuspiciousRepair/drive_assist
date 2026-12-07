package com.geely.modehelper;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** Receives install requests (INSTALL_APK action) with an APK URL. Exported to be
 * callable from other apps (drivemem). Safe because Installer verifies the payload
 * (HTTPS, package name, signature) rather than trusting the caller. */
public class InstallReceiver extends BroadcastReceiver {
    static final String TAG = "ModeHelper";
    public static final String INSTALL_APK = "com.geely.modehelper.INSTALL_APK";

    @Override public void onReceive(Context ctx, Intent i) {
        if (i == null || !INSTALL_APK.equals(i.getAction())) return;
        if (!CallerProof.fromDriveAssist(i)) {
            Log.w(TAG, "install: ignored unauthenticated INSTALL_APK broadcast");
            return;
        }
        handleTrusted(ctx, i);
    }

    static void handleTrusted(Context ctx, Intent i) {
        String url = i.getStringExtra("url");
        boolean force = i.getBooleanExtra("force", false);
        Log.i(TAG, "install: asked for " + url + (force ? " (forced)" : ""));
        // goAsync is not used: Installer spawns its own thread and the download
        // outlives any receiver window we could hold open anyway.
        Installer.install(ctx.getApplicationContext(), url, force);
    }
}
