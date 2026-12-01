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
 * Every gesture runs the action the owner picked for it in Config, from one
 * list ({@link #choices}). The same list (less what makes no sense on a
 * button) fills the switch tiles of the Climate card ({@link #buttonSlots}).
 * One setting per gesture: the key is the gesture's name.
 *
 * At first ({@link #defaultFor}):
 * - 3 fingers up / down: warmer / cooler. That is the car's temperature 1 C
 *   up / down, or, with Config's "Comfort ruler" choice, one ruler mark.
 * - 3 fingers right / left: the car's fan one level up / down (car mode only;
 *   the ruler has no second axis).
 * - 4 fingers sideways: Drive Assist and CarPlay (or Android Auto) swap places.
 * - everything else: nothing.
 *
 * Two-finger gestures (tap, pinch) exist only on our own screens.
 *
 * Valet Mode turns them all off ({@link #active}).
 *
 * Every action may be called from any thread; car I/O goes to CarActor's
 * thread.
 */
public final class GestureActions {
    static final String TAG = CarAccess.TAG;

    // The actions a gesture or a Climate card button can run (Prefs value = the id).
    public static final String NONE = "none";
    public static final String TEMP_UP = "temp_up";
    public static final String TEMP_DOWN = "temp_down";
    public static final String FAN_UP = "fan_up";
    public static final String FAN_DOWN = "fan_down";
    public static final String SWAP = "carplay_swap";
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

    private static final String[] ALL = {NONE, TEMP_UP, TEMP_DOWN, FAN_UP, FAN_DOWN,
            RECIRC, REAR_DEFROST, PURGE, CLIMATE_OFF,
            TURBO, REGEN, AVAS, DASHCAM_CLIP, SWAP, CARPLAY, HOME};
    /** What a Climate card button can be. Not the rest: the card has its own
     * warmer / cooler tiles, and the card is already Drive Assist's screen. */
    private static final String[] BUTTONS = {NONE, RECIRC, PURGE, REAR_DEFROST, CLIMATE_OFF,
            TURBO, REGEN, AVAS, DASHCAM_CLIP, CARPLAY};
    /** The Climate card has this many switch tiles. */
    public static final int BUTTON_SLOTS = 3;

    /** One window purge for the process: it remembers which glass it opened. */
    private static final Purge purge = new Purge();

    private GestureActions() {}

    /** The actions this car can run, in Config's order. What the car
     * cannot do is left out (Turbo off in Config, a trim without cameras). */
    public static List<String> choices(Context ctx) {
        List<String> out = new ArrayList<>();
        for (String a : ALL) if (available(ctx, a)) out.add(a);
        return out;
    }

    /** The same, for a Climate card button. */
    public static List<String> buttonChoices(Context ctx) {
        List<String> out = new ArrayList<>();
        for (String a : BUTTONS) if (available(ctx, a)) out.add(a);
        return out;
    }

    /** The action a gesture has before the owner picks one: what it did
     * before every gesture had a choice. carplaySwipe is the old switch of
     * the 4-finger sideways swipe, for an owner who turned it off. */
    static String defaultFor(int gesture, boolean carplaySwipe) {
        switch (gesture) {
            case FingerGestures.SWIPE3_UP: return TEMP_UP;
            case FingerGestures.SWIPE3_DOWN: return TEMP_DOWN;
            case FingerGestures.SWIPE3_RIGHT: return FAN_UP;
            case FingerGestures.SWIPE3_LEFT: return FAN_DOWN;
            case FingerGestures.SWIPE4_LEFT:
            case FingerGestures.SWIPE4_RIGHT: return carplaySwipe ? SWAP : NONE;
            default: return NONE;
        }
    }

    /** The action the owner has on a gesture. */
    public static String actionFor(Context ctx, int gesture) {
        return Prefs.getGestureAction(ctx, FingerGestures.name(gesture),
            defaultFor(gesture, Prefs.getGesturesCarplaySwipe(ctx)));
    }

    public static void setActionFor(Context ctx, int gesture, String action) {
        Prefs.setGestureAction(ctx, FingerGestures.name(gesture), action);
    }

    /** True while a two-finger gesture has an action: only then our screens
     * take two-finger touches for themselves. */
    public static boolean wantsTwoFingers(Context ctx) {
        return !NONE.equals(actionFor(ctx, FingerGestures.TAP2))
            || !NONE.equals(actionFor(ctx, FingerGestures.PINCH_IN))
            || !NONE.equals(actionFor(ctx, FingerGestures.PINCH_OUT));
    }

    /** The action of Climate card button `slot` (1..BUTTON_SLOTS): at first
     * recirculation, the window purge, and the rear defroster when the old
     * "rear defroster button" switch was on. */
    public static String buttonAction(Context ctx, int slot) {
        String def = slot == 1 ? RECIRC : slot == 2 ? PURGE
            : Prefs.getRearDefrostTile(ctx) ? REAR_DEFROST : NONE;
        return Prefs.getClimateButton(ctx, slot, def);
    }

    /** The tiles the Climate card shows, in order, for what the owner
     * picked: no "nothing", no action twice, nothing this car cannot do, and
     * in Valet Mode only the climate ones (Valet hides Turbo, Regen, AVAS,
     * the dashcam and the phone). */
    public static List<String> buttonSlots(Context ctx) {
        String[] picked = new String[BUTTON_SLOTS];
        for (int i = 0; i < BUTTON_SLOTS; i++) picked[i] = buttonAction(ctx, i + 1);
        List<String> out = new ArrayList<>();
        for (String a : slotsFor(picked, ValetSession.isActive(ctx))) if (available(ctx, a)) out.add(a);
        return out;
    }

    static List<String> slotsFor(String[] picked, boolean valet) {
        List<String> out = new ArrayList<>();
        for (String a : picked) {
            if (a == null || NONE.equals(a) || out.contains(a)) continue;
            if (valet && !isClimate(a)) continue;
            out.add(a);
        }
        return out;
    }

    private static boolean isClimate(String a) {
        return RECIRC.equals(a) || PURGE.equals(a) || REAR_DEFROST.equals(a) || CLIMATE_OFF.equals(a);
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
        if (!active(app) || !FingerGestures.isGesture(gesture)) return;
        Log.i(TAG, "gesture: " + FingerGestures.name(gesture));
        runAction(app, actionFor(app, gesture));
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

    /** Runs one action of the list. Also the Climate card's plain buttons. */
    public static void runAction(Context ctx, String a) {
        final Context app = ctx.getApplicationContext();
        if (a == null || NONE.equals(a) || !available(app, a)) return;
        final CarActor car = CarActor.get(app);
        boolean ruler = Prefs.GESTURES_CLIMATE_RULER.equals(Prefs.getGesturesClimate(app));
        switch (a) {
            case TEMP_UP:
                if (ruler) ComfortHub.get(app).tap(-1); else ComfortHub.get(app).nudge(+1f, 0);
                break;
            case TEMP_DOWN:
                if (ruler) ComfortHub.get(app).tap(+1); else ComfortHub.get(app).nudge(-1f, 0);
                break;
            case FAN_UP:
                if (!ruler) ComfortHub.get(app).nudge(0, +1);
                break;
            case FAN_DOWN:
                if (!ruler) ComfortHub.get(app).nudge(0, -1);
                break;
            case SWAP:
                swapCarplay(app);
                break;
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
