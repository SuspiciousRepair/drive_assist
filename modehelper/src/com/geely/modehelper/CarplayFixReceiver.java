package com.geely.modehelper;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

/** Drive Assist's "CarPlay night fix" page talks to {@link CarplayFix} here.
 *
 *  - {@code CARPLAY_FIX_ON}: make the copy and mount it;
 *  - {@code CARPLAY_FIX_OFF}: take the copy away, delete the folder;
 *  - {@code CARPLAY_FIX_STATUS}: no change.
 *
 * On and Off only start the job; it runs on {@link CarplayFix}'s worker.
 * Send them ordered: the result data is "started" or "busy", and the result
 * extras are {@link CarplayFix#status} (STATUS answers the same way, with
 * the state as result data).
 *
 * Exported because Drive Assist is another app. A caller can only turn the
 * one fixed change on or off; it cannot name a file, an app or a byte. */
public class CarplayFixReceiver extends BroadcastReceiver {
    static final String ON = "com.geely.modehelper.CARPLAY_FIX_ON";
    static final String OFF = "com.geely.modehelper.CARPLAY_FIX_OFF";
    static final String STATUS = "com.geely.modehelper.CARPLAY_FIX_STATUS";

    @Override public void onReceive(Context ctx, Intent i) {
        if (i == null || !CallerProof.fromDriveAssist(i)) {
            android.util.Log.w("ModeHelper", "carplay fix: ignored unauthenticated broadcast");
            return;
        }
        String a = i.getAction();
        String code;
        if (ON.equals(a) || OFF.equals(a)) {
            if (CarplayFix.busy()) {
                code = "busy";
            } else {
                if (ON.equals(a)) CarplayFix.turnOn(ctx); else CarplayFix.turnOff(ctx);
                code = "started";
            }
        } else if (STATUS.equals(a)) {
            code = null;
        } else {
            return;
        }
        if (!isOrderedBroadcast()) return;
        Bundle b = CarplayFix.status(ctx);
        // A job just queued may not have set its step yet: say busy now, so
        // the page does not flash the old state.
        if ("started".equals(code)) b.putString("state", "busy");
        setResult(Activity.RESULT_OK, code != null ? code : b.getString("state"), b);
    }
}
