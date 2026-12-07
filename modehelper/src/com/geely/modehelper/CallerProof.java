package com.geely.modehelper;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

/** Verifies OS-authenticated {@link PendingIntent} caller proofs attached to
 * broadcasts targeting {@code modehelper}. */
final class CallerProof {
    private static final String ACTION_SELF_PROOF = "com.geely.modehelper.SELF_PROOF";
    private static volatile PendingIntent selfCached;

    private CallerProof() {}

    /** Extracts the creator package of {@code EXTRA_FROM}, or null if missing/invalid. */
    static String creatorOf(Intent intent) {
        if (intent == null) {
            return null;
        }
        try {
            PendingIntent pi = intent.getParcelableExtra(CallerProofPolicy.EXTRA_FROM);
            return pi != null ? pi.getCreatorPackage() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** True only if {@code intent} carries a {@link PendingIntent} created by Drive Assist. */
    static boolean fromDriveAssist(Intent intent) {
        return CallerProofPolicy.isDriveAssist(creatorOf(intent));
    }

    /** True if {@code intent} carries a {@link PendingIntent} created by Drive Assist or modehelper. */
    static boolean fromDriveAssistOrSelf(Intent intent) {
        return CallerProofPolicy.isDriveAssistOrSelf(creatorOf(intent));
    }

    /** Attaches {@code modehelper}'s own immutable {@link PendingIntent} proof (for internal alarms). */
    static Intent attachSelf(Context ctx, Intent intent) {
        if (ctx == null || intent == null) {
            return intent;
        }
        PendingIntent p = selfProof(ctx);
        if (p != null) {
            intent.putExtra(CallerProofPolicy.EXTRA_FROM, p);
        }
        return intent;
    }

    private static PendingIntent selfProof(Context ctx) {
        PendingIntent p = selfCached;
        if (p != null) {
            return p;
        }
        synchronized (CallerProof.class) {
            if (selfCached == null) {
                Context app = ctx.getApplicationContext();
                selfCached = PendingIntent.getBroadcast(app, 0,
                    new Intent(ACTION_SELF_PROOF).setPackage(app.getPackageName()),
                    PendingIntent.FLAG_IMMUTABLE);
            }
            return selfCached;
        }
    }
}
