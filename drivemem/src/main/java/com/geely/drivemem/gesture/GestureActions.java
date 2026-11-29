package com.geely.drivemem.gesture;

import android.content.Context;
import android.content.Intent;
import android.util.Log;

import com.geely.drivemem.car.CarAccess;
import com.geely.drivemem.car.CarActor;
import com.geely.drivemem.controls.HelperSync;
import com.geely.drivemem.controls.Purge;
import com.geely.drivemem.controls.RegenTap;
import com.geely.drivemem.controls.TurboMode;
import com.geely.drivemem.hvac.ComfortHub;
import com.geely.drivemem.sensors.DashEvents;
import com.geely.drivemem.state.CarplayState;
import com.geely.drivemem.state.ValetSession;
import com.geely.drivemem.ui.ComfortActivity;
import com.geely.drivemem.util.AppForeground;
import com.geely.drivemem.util.CarCaps;
import com.geely.drivemem.util.Prefs;

import java.util.ArrayList;
import java.util.List;

/**
 * What each finished gesture does. One place for our screens
 * ({@link GestureWindow}) and for the root reader ({@link GestureLink}).
 *
 * - 3 fingers up / down: the car's temperature 1 C up / down, or, with
 *   Config's "Drive Assist ruler" choice, one ruler mark warmer / cooler.
 * - 3 fingers right / left: the car's fan one level up / down (car mode only;
 *   the ruler has no second axis).
 * - 4 fingers sideways: Drive Assist and CarPlay (or Android Auto) swap places.
 * - 4 / 5 fingers tapped: the action picked in Config (none by default).
 *
 * Valet Mode turns them all off ({@link #active}).
 *
 * Every action may be called from any thread; car I/O goes to CarActor's
 * thread.
 */
public final class GestureActions {
    static final String TAG = CarAccess.TAG;

    // The actions a 4- or 5-finger tap can run (Prefs value = the id).
    public static final String NONE = "none";
    public static final String REAR_DEFROST = "rear_defrost";
    public static final String RECIRC = "recirc";
    public static final String PURGE = "purge";
    public static final String CLIMATE_OFF = "climate_off";
    public static final String TURBO = "turbo";
    public static final String REGEN = "regen";
    public static final String AVAS = "avas";
    public static final String DASHCAM_CLIP = "dashcam_clip";
    public static final String CARPLAY = "carplay";
    public static final String HOME = "home";

    private static final String[] ALL = {NONE, REAR_DEFROST, RECIRC, PURGE, CLIMATE_OFF,
            TURBO, REGEN, AVAS, DASHCAM_CLIP, CARPLAY, HOME};

    /** One window purge for the process: it remembers which glass it opened. */
    private static final Purge purge = new Purge();

    private GestureActions() {}

    /** The tap actions this car can run, in Config's order. What the car
     * cannot do is left out (Turbo off in Config, a trim without cameras). */
    public static List<String> tapChoices(Context ctx) {
        List<String> out = new ArrayList<>();
        for (String a : ALL) if (available(ctx, a)) out.add(a);
        return out;
    }

    static boolean available(Context ctx, String a) {
        if (TURBO.equals(a)) return Prefs.getTurboEnabled(ctx);
        if (DASHCAM_CLIP.equals(a)) return !CarCaps.blocksDashcam(CarCaps.read(ctx));
        return true;
    }

    /** Gestures run only while Config's switch is on and Valet Mode is off.
     * A valet gets no gestures at all: they reach Turbo, Regen, AVAS, the
     * dashcam and the phone, which Valet Mode hides. */
    public static boolean active(Context ctx) {
        return activeFor(Prefs.getGesturesOn(ctx), ValetSession.isActive(ctx));
    }

    static boolean activeFor(boolean gesturesOn, boolean valet) {
        return gesturesOn && !valet;
    }

    /** Runs a finished gesture ({@link FingerGestures} result) as the owner set it. */
    public static void run(Context ctx, int gesture) {
        final Context app = ctx.getApplicationContext();
        if (!active(app)) return;
        boolean ruler = Prefs.GESTURES_CLIMATE_RULER.equals(Prefs.getGesturesClimate(app));
        Log.i(TAG, "gesture: " + FingerGestures.name(gesture));
        switch (gesture) {
            case FingerGestures.SWIPE3_UP:
                if (ruler) ComfortHub.get(app).tap(-1); else ComfortHub.get(app).nudge(+1f, 0);
                break;
            case FingerGestures.SWIPE3_DOWN:
                if (ruler) ComfortHub.get(app).tap(+1); else ComfortHub.get(app).nudge(-1f, 0);
                break;
            case FingerGestures.SWIPE3_RIGHT:
                if (!ruler) ComfortHub.get(app).nudge(0, +1);
                break;
            case FingerGestures.SWIPE3_LEFT:
                if (!ruler) ComfortHub.get(app).nudge(0, -1);
                break;
            case FingerGestures.SWIPE4_LEFT:
            case FingerGestures.SWIPE4_RIGHT:
                if (Prefs.getGesturesCarplaySwipe(app)) swapCarplay(app);
                break;
            case FingerGestures.TAP4:
                runTap(app, Prefs.getGestureTap(app, 4));
                break;
            case FingerGestures.TAP5:
                runTap(app, Prefs.getGestureTap(app, 5));
                break;
            default:
                break;
        }
    }

    /** Drive Assist on screen: CarPlay or Android Auto comes up (when one is connected).
     * Anything else on screen: Drive Assist comes up. */
    static void swapCarplay(Context app) {
        if (AppForeground.isForeground()) {
            if (CarplayState.phoneConnected()) CarplayState.openScreen(app);
        } else {
            openHome(app);
        }
    }

    static void runTap(Context app, String a) {
        if (a == null || NONE.equals(a) || !available(app, a)) return;
        final CarActor car = CarActor.get(app);
        switch (a) {
            case REAR_DEFROST:
                car.runOnCarThread(() -> {
                    Boolean on = car.rawAccess().readRearDefrost();
                    if (on != null) car.rawAccess().setRearDefrost(!on);
                });
                break;
            case RECIRC:
                // Read first: a flag write is a toggle on this car (ComfortRuler.apply).
                car.runOnCarThread(() -> {
                    Boolean on = car.rawAccess().readHvacFlag(CarAccess.HVAC_RECIRC_ON);
                    if (on != null) car.rawAccess().setHvacFlag(CarAccess.HVAC_RECIRC_ON, !on);
                });
                break;
            case PURGE:
                car.runOnCarThread(() -> {
                    CarAccess pc = car.rawAccess();
                    Boolean open = purge.anyOpen(pc, Purge.targetsFromPrefs(Prefs.file(app)));
                    if (open == null) return;
                    if (open) purge.close(pc); else purge.open(pc, Purge.targetsFromPrefs(Prefs.file(app)));
                });
                break;
            case CLIMATE_OFF:
                // Off only. "On" would have to pick hot or cold, and the ruler's
                // own taps already do that from what the car has.
                ComfortHub.get(app).set(0);
                break;
            case TURBO:
                TurboMode.get(app).start();
                break;
            case REGEN:
                RegenTap.tap(app, level -> {});
                break;
            case AVAS:
                HelperSync.toggleAvas(app);
                break;
            case DASHCAM_CLIP:
                DashEvents.toggleManual(app);
                break;
            case CARPLAY:
                CarplayState.openScreen(app);
                break;
            case HOME:
                openHome(app);
                break;
            default:
                break;
        }
    }

    static void openHome(Context app) {
        try {
            app.startActivity(new Intent(app, ComfortActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable t) {
            Log.w(TAG, "gesture: open home: " + t);
        }
    }
}
