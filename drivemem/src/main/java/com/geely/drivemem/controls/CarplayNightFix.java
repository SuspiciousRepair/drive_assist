package com.geely.drivemem.controls;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.geely.drivemem.car.CarAccess;
import com.geely.drivemem.net.Updater;

/** The "CarPlay night fix" integration (Config > Integrations): the car's
 * lamps no longer make CarPlay go dark under a bridge.
 *
 * modehelper does all of it (its CarplayFix: make a copy of the car's phone
 * projection service with one call removed, bind-mount the copy, put it back
 * after a reboot, take it away when the service crashes) and owns the state.
 * We only ask, with ordered broadcasts, and keep the last answer in memory
 * to draw the tile. */
public final class CarplayNightFix {
    private CarplayNightFix() {}

    static final String TURN_ON = "com.geely.modehelper.CARPLAY_FIX_ON";
    static final String TURN_OFF = "com.geely.modehelper.CARPLAY_FIX_OFF";
    static final String STATUS = "com.geely.modehelper.CARPLAY_FIX_STATUS";

    public static final String OFF = "off", BUSY = "busy", ON = "on", ERROR = "error";
    /** modehelper did not answer: not installed, or older than this feature. */
    public static final String NO_HELPER = "no_helper";

    /** modehelper's answer. */
    public static final class Status {
        public final String state;     // OFF, BUSY, ON, ERROR or NO_HELPER
        public final String step;      // while BUSY: patch, mount, remove, park
        public final String result;    // last result: ok, none (another version), adb, crash, error

        Status(Bundle b) {
            state = b != null ? b.getString("state", NO_HELPER) : NO_HELPER;
            step = b != null ? b.getString("step", "") : "";
            result = b != null ? b.getString("result", "") : "";
        }
    }

    public interface Done { void done(Status s, String code); }

    private static volatile Status last;

    /** The last answer, or null before the first one. */
    public static Status last() { return last; }

    public static void turnOn(Context ctx, Done cb) { send(ctx, TURN_ON, cb); }

    /** Takes the copy away: the car's own service runs again. */
    public static void turnOff(Context ctx, Done cb) { send(ctx, TURN_OFF, cb); }

    /** Asks for the state; cb may be null. */
    public static void refresh(Context ctx, Done cb) { send(ctx, STATUS, cb); }

    private static void send(Context ctx, String action, Done cb) {
        Intent i = new Intent(action).setPackage(Updater.HELPER_PKG);
        BroadcastReceiver back = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent r) {
                Bundle b = getResultCode() == Activity.RESULT_OK ? getResultExtras(false) : null;
                Status s = new Status(b);
                last = s;
                if (cb != null) cb.done(s, b != null ? getResultData() : NO_HELPER);
            }
        };
        try {
            ctx.sendOrderedBroadcast(HelperProof.attach(ctx, i), null, back, new Handler(Looper.getMainLooper()),
                Activity.RESULT_CANCELED, null, null);
        } catch (Throwable t) {
            Log.w(CarAccess.TAG, "carplay night fix: " + t);
            Status s = new Status(null);
            last = s;
            if (cb != null) cb.done(s, NO_HELPER);
        }
    }
}
