package com.geely.drivemem.controls;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import com.geely.drivemem.car.CarAccess;

/** Attaches an OS-verified {@link PendingIntent} proof ({@code "from"}) to
 * broadcasts sent from Drive Assist to {@code modehelper}.
 *
 * Android records the creating package on every {@link PendingIntent}; no
 * other app on the head unit can forge {@code getCreatorPackage()} =
 * {@code com.geely.drivemem}. This lets {@code modehelper} authenticate
 * privileged requests from Drive Assist even though the two apps use
 * different signing keys. */
public final class HelperProof {
    public static final String EXTRA_FROM = "from";
    private static final String ACTION_PROOF = "com.geely.drivemem.HELPER_PROOF";
    private static volatile PendingIntent cached;

    private HelperProof() {}

    /** Returns a cached immutable {@link PendingIntent} proving this package. */
    public static PendingIntent of(Context ctx) {
        PendingIntent p = cached;
        if (p != null || ctx == null) {
            return p;
        }
        synchronized (HelperProof.class) {
            if (cached == null) {
                Context app = ctx.getApplicationContext();
                if (app != null) {
                    try {
                        cached = PendingIntent.getBroadcast(app, 0,
                            new Intent(ACTION_PROOF).setPackage(app.getPackageName()),
                            PendingIntent.FLAG_IMMUTABLE);
                    } catch (Throwable t) {
                        Log.w(CarAccess.TAG, "helper proof: " + t);
                    }
                }
            }
            return cached;
        }
    }

    /** Attaches {@link #EXTRA_FROM} to {@code intent} and returns it. */
    public static Intent attach(Context ctx, Intent intent) {
        if (intent == null) {
            return null;
        }
        PendingIntent p = of(ctx);
        if (p != null) {
            intent.putExtra(EXTRA_FROM, p);
        }
        return intent;
    }
}
