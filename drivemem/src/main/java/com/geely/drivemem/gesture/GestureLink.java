package com.geely.drivemem.gesture;

import android.content.Context;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.geely.drivemem.car.CarAccess;
import com.geely.drivemem.util.AppForeground;
import com.geely.drivemem.util.Prefs;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * Drive Assist's side of the root gesture reader ({@link TouchDaemon}): reads
 * its gesture lines and runs them, while Config's "On any screen" is on.
 *
 * - It runs a gesture only while none of our screens is up: there
 *   {@link GestureWindow} already saw the same touch (and took it).
 * - It only listens to a socket whose owner is root: the abstract socket
 *   name is open to any app, and a fake "reader" must not be able to work the
 *   car's climate.
 * - Like CanEnergyReader: one daemon thread for the process, reconnects with
 *   a backoff (5 s doubling to 60 s), a quiet 5 s look while the switch is off.
 *
 * Starting and stopping the reader itself is modehelper's job (HelperSync).
 */
public final class GestureLink {
    static final String TAG = CarAccess.TAG;
    private static volatile Thread thread;

    private GestureLink() {}

    /** Wanted: gestures on, and on any screen. HelperSync sends this to modehelper. */
    public static boolean wanted(Context ctx) {
        return Prefs.getGesturesOn(ctx) && Prefs.getGesturesAnyScreen(ctx);
    }

    public static synchronized void ensureStarted(Context ctx) {
        if (thread != null) return;
        final Context app = ctx.getApplicationContext();
        Thread t = new Thread(() -> loop(app), "gesture-link");
        t.setDaemon(true);
        thread = t;
        t.start();
    }

    private static void loop(Context app) {
        Handler main = new Handler(Looper.getMainLooper());
        long backoff = 5_000;
        while (true) {
            if (!wanted(app)) { sleep(5_000); backoff = 5_000; continue; }
            LocalSocket s = new LocalSocket();
            try {
                s.connect(new LocalSocketAddress(TouchDaemon.SOCKET, LocalSocketAddress.Namespace.ABSTRACT));
                if (s.getPeerCredentials().getUid() != 0) throw new java.io.IOException("socket not owned by root");
                BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
                Log.i(TAG, "gesture link: connected");
                backoff = 5_000;
                for (String line; (line = r.readLine()) != null; ) {
                    if (!line.startsWith("g ")) continue;
                    final int g = FingerGestures.fromName(line.substring(2).trim());
                    if (!FingerGestures.isGesture(g) || FingerGestures.isTwoFinger(g) || !wanted(app) || AppForeground.isForeground()) continue;
                    main.post(() -> GestureActions.run(app, g));
                }
                Log.i(TAG, "gesture link: reader closed the socket");
            } catch (Exception e) {
                // No reader yet (modehelper starts it within a minute), or it restarted.
            } finally {
                try { s.close(); } catch (Exception ignored) {}
            }
            sleep(backoff);
            backoff = Math.min(60_000, backoff * 2);
        }
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
    }
}
