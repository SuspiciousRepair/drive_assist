package com.geely.drivemem.gesture;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.util.Log;

import com.geely.drivemem.R;
import com.geely.drivemem.car.CarAccess;
import com.geely.drivemem.car.CarActor;
import com.geely.drivemem.controls.HelperSync;
import com.geely.drivemem.controls.Purge;
import com.geely.drivemem.controls.RegenTap;
import com.geely.drivemem.controls.TurboMode;
import com.geely.drivemem.hvac.ComfortHub;
import com.geely.drivemem.sensors.DashEvents;
import com.geely.drivemem.services.DarkestOverlayService;
import com.geely.drivemem.state.CarplayState;
import com.geely.drivemem.state.GateState;
import com.geely.drivemem.state.HaAction;
import com.geely.drivemem.state.MusicState;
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
 * A swipe has one setting per finger count and axis (up / down, left /
 * right), from a short list of things with two ways ({@link #axisChoices}):
 * up or right is "more", down or left is "less". A tap or a pinch runs one
 * action of the list {@link #choices}. The same list (less what makes no
 * sense on a button) fills the switch tiles of the Climate card
 * ({@link #buttonSlots}).
 *
 * At first ({@link #defaultAxis}):
 * - 3 fingers up / down: the car's temperature 1 C up / down (or one ruler
 *   mark, for an owner who had the old "Comfort ruler" choice).
 * - 3 fingers right / left: the car's fan one level up / down (nothing with
 *   the old ruler choice).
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
    // Swipe axes only: one way is more, the other is less.
    public static final String TEMP = "temp";
    public static final String RULER = "ruler";
    public static final String FAN = "fan";
    public static final String VOLUME = "volume";
    /** The car's own screen brightness, one step a swipe. */
    public static final String BRIGHTNESS = "brightness";
    /** Right or up is the next song, left or down the previous one. */
    public static final String TRACK = "track";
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
    public static final String PLAY_PAUSE = "play_pause";
    /** The garage gate, only while Home Assistant offers it (GateState). */
    public static final String GATE = "gate";
    /** One screen back, on Drive Assist screens. Never out of the main page. */
    public static final String BACK = "back";
    /** Darkest mode at once, at any hour (ui/ExtraDark's Try). A touch or a
     * gear change brings the light back. */
    public static final String DARKEST = "darkest";
    /** "ha1".."ha4": the car only tells Home Assistant (state/HaAction). */
    public static final String HA = "ha";

    /** What a swipe axis can be. SWAP and DARKEST do the same both ways. */
    private static final String[] AXES = {NONE, TEMP, RULER, FAN, VOLUME, BRIGHTNESS, DARKEST, TRACK, SWAP,
            "ha1", "ha2", "ha3", "ha4"};
    /** What a tap or a pinch can run. */
    private static final String[] ALL = {NONE, RECIRC, REAR_DEFROST, PURGE, CLIMATE_OFF,
            TURBO, REGEN, AVAS, DASHCAM_CLIP, PLAY_PAUSE, DARKEST,
            SWAP, CARPLAY, HOME, BACK, GATE, "ha1", "ha2", "ha3", "ha4"};
    /** What a Climate card button can be. Not the rest: the card is already
     * Drive Assist's screen. */
    static final String[] BUTTONS = {NONE, RECIRC, PURGE, REAR_DEFROST, CLIMATE_OFF,
            TURBO, REGEN, AVAS, DASHCAM_CLIP, CARPLAY, "ha1", "ha2", "ha3", "ha4"};
    /** The Climate card has this many switch tiles. */
    public static final int BUTTON_SLOTS = 3;

    private static final Purge purge = Purge.shared();

    private GestureActions() {}

    /** The actions this car can run, in Config's order. What the car
     * cannot do is left out (Turbo off in Config, a trim without cameras). */
    public static List<String> choices(Context ctx) {
        List<String> out = new ArrayList<>();
        for (String a : ALL) if (available(ctx, a)) out.add(a);
        return out;
    }

    /** What a swipe axis can be, in Config's order. */
    public static List<String> axisChoices(Context ctx) {
        List<String> out = new ArrayList<>();
        for (String a : AXES) if (available(ctx, a)) out.add(a);
        return out;
    }

    /** 1..4 for "ha1".."ha4", else 0. */
    public static int haSlot(String a) {
        if (a == null || a.length() != 3 || !a.startsWith(HA)) return 0;
        int n = a.charAt(2) - '0';
        return n >= 1 && n <= HaAction.SLOTS ? n : 0;
    }

    /** The same, for a Climate card button. */
    public static List<String> buttonChoices(Context ctx) {
        List<String> out = new ArrayList<>();
        for (String a : BUTTONS) if (available(ctx, a)) out.add(a);
        return out;
    }

    static boolean isSwipe(int gesture) {
        return gesture >= FingerGestures.SWIPE3_UP && gesture <= FingerGestures.SWIPE5_RIGHT;
    }

    static int fingersOf(int swipe) { return 3 + (swipe - FingerGestures.SWIPE3_UP) / 4; }

    /** True for a swipe left or right. */
    static boolean horizontal(int swipe) { return (swipe - FingerGestures.SWIPE3_UP) % 4 >= 2; }

    /** +1 for a swipe up or right (more), -1 for down or left (less). */
    static int stepOf(int swipe) {
        int dir = (swipe - FingerGestures.SWIPE3_UP) % 4;
        return dir == 0 || dir == 3 ? +1 : -1;
    }

    /** What a swipe axis does before the owner picks: what it did before
     * the axes had a choice. ruler and carplaySwipe are the old settings
     * ("These swipes set: Comfort ruler", the 4-finger swipe's switch). */
    static String defaultAxis(int fingers, boolean horizontal, boolean ruler, boolean carplaySwipe) {
        if (fingers == 3) return horizontal ? (ruler ? NONE : FAN) : (ruler ? RULER : TEMP);
        if (fingers == 4 && horizontal) return carplaySwipe ? SWAP : NONE;
        return NONE;
    }

    private static String axisKey(int fingers, boolean horizontal) {
        return "swipe" + fingers + (horizontal ? "_h" : "_v");
    }

    /** What the owner has on the swipes of `fingers` fingers along one axis. */
    public static String axisFor(Context ctx, int fingers, boolean horizontal) {
        return Prefs.getGestureAction(ctx, axisKey(fingers, horizontal),
            defaultAxis(fingers, horizontal,
                Prefs.GESTURES_CLIMATE_RULER.equals(Prefs.getGesturesClimate(ctx)),
                Prefs.getGesturesCarplaySwipe(ctx)));
    }

    public static void setAxisFor(Context ctx, int fingers, boolean horizontal, String axis) {
        Prefs.setGestureAction(ctx, axisKey(fingers, horizontal), axis);
    }

    /** The action the owner has on a tap or a pinch. Nothing at first. */
    public static String actionFor(Context ctx, int gesture) {
        return Prefs.getGestureAction(ctx, FingerGestures.name(gesture), NONE);
    }

    public static void setActionFor(Context ctx, int gesture, String action) {
        Prefs.setGestureAction(ctx, FingerGestures.name(gesture), action);
    }

    /** True while a two-finger gesture has an action: only then our screens
     * take two-finger touches for themselves. */
    public static boolean wantsTwoFingers(Context ctx) {
        return runs(ctx, FingerGestures.TAP2) || runs(ctx, FingerGestures.PINCH_IN)
            || runs(ctx, FingerGestures.PINCH_OUT);
    }

    /** The gesture has an action that can run now (not a Home Assistant
     * action with MQTT off: the touch would be taken and nothing done). */
    private static boolean runs(Context ctx, int gesture) {
        String a = actionFor(ctx, gesture);
        return !NONE.equals(a) && available(ctx, a);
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

    /** The icon of an action on a Climate card button. */
    private static volatile boolean dashcamKnown;

    /** The car's capability file is read from storage. This runs on the UI
     * thread at each resume, so a "yes" is kept for the process: a car does
     * not lose its cameras. A "no" or "not read yet" is asked again. */
    private static boolean hasDashcam(Context ctx) {
        if (dashcamKnown) return true;
        boolean has = !CarCaps.blocksDashcam(CarCaps.read(ctx));
        if (has) dashcamKnown = true;
        return has;
    }

    public static int icon(String a) {
        if (haSlot(a) > 0) return R.drawable.ic_home_assistant;
        switch (a) {
            case RECIRC: return R.drawable.ic_hvac_cycle_on;
            case PURGE: return R.drawable.ic_window_lower;
            case REAR_DEFROST: return R.drawable.ic_hvac_rear_defrost;
            case TURBO: return R.drawable.ic_flash;
            case REGEN: return R.drawable.ic_regen_mid;
            case AVAS: return R.drawable.ic_volume_off;
            case DASHCAM_CLIP: return R.drawable.ic_dashcam;
            case CARPLAY: return R.drawable.ic_phone_projection;
            default: return R.drawable.ic_close;   // climate off
        }
    }

    static boolean available(Context ctx, String a) {
        if (TURBO.equals(a)) return Prefs.getTurboEnabled(ctx);
        // Nothing to tell without the MQTT link.
        if (haSlot(a) > 0 || GATE.equals(a)) return Prefs.getTeleEnabled(ctx);
        if (DASHCAM_CLIP.equals(a)) return hasDashcam(ctx);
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
        if (isSwipe(gesture)) {
            runAxis(app, axisFor(app, fingersOf(gesture), horizontal(gesture)), stepOf(gesture));
        } else {
            runAction(app, actionFor(app, gesture));
        }
    }

    /** One step of a swipe axis: step +1 is more (up, right), -1 is less. */
    static void runAxis(Context app, String axis, int step) {
        if (axis == null || !available(app, axis)) return;
        if (haSlot(axis) > 0) { HaAction.fire(haSlot(axis), step); return; }
        switch (axis) {
            case TEMP: ComfortHub.get(app).nudge(step, 0); break;
            // The ruler counts the other way: a lower mark is warmer.
            case RULER: ComfortHub.get(app).tap(-step); break;
            case FAN: ComfortHub.get(app).nudge(0, step); break;
            case VOLUME:
                try {
                    AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                        step > 0 ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
                } catch (Throwable t) {
                    Log.w(TAG, "gesture: volume: " + t);
                }
                break;
            case BRIGHTNESS: HelperSync.screenBrightnessStep(app, step); break;
            case TRACK:
                if (step > 0) MusicState.next(); else MusicState.previous();
                break;
            case SWAP: swapCarplay(app); break;
            case DARKEST: darkestNow(app); break;
            default: break;
        }
    }

    /** Which of the two Darkest modes a gesture uses: the Dashboard's own
     * (true) only while the Dashboard is the screen in front and "On every
     * screen" is off; the window over every app (false) everywhere else.
     * Never the two at once: they would stack. */
    static boolean darkestOnDashboard(boolean dashboardInFront, boolean everyScreen) {
        return dashboardInFront && !everyScreen;
    }

    /** Darkest mode now, on the screen in front, with Config's Darkness. It
     * does not need the mode's switch, its hours or a gear. */
    static void darkestNow(Context app) {
        final Activity top = AppForeground.resumedActivity();
        if (darkestOnDashboard(top instanceof ComfortActivity, Prefs.getExtraDarkGlobal(app))) {
            top.runOnUiThread(((ComfortActivity) top)::darkestNow);
            return;
        }
        try {
            app.startForegroundService(new Intent(app, DarkestOverlayService.class)
                .setAction(DarkestOverlayService.ACTION_TRY));
        } catch (Throwable t) {
            Log.w(TAG, "gesture: darkest: " + t);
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

    /** Runs one action of the list. Also the Climate card's plain buttons. */
    // The three toggles below are the one place that moves these: a gesture
    // runs them with no callback, the Climate card's tile with one, to show
    // the new state and its hint. Callbacks come on the car thread.

    /** Recirculation to the other state. done: the new state, or null when
     * the car gave no reading or refused. */
    public static void toggleRecirc(Context ctx, java.util.function.Consumer<Boolean> done) {
        final CarActor car = CarActor.get(ctx.getApplicationContext());
        // Read first: a flag write is a toggle on this car (ComfortRuler.apply).
        car.runOnCarThread(() -> {
            Boolean on = car.rawAccess().readHvacFlag(CarAccess.HVAC_RECIRC_ON);
            boolean ok = on != null && car.rawAccess().setHvacFlag(CarAccess.HVAC_RECIRC_ON, !on);
            if (done != null) done.accept(ok ? Boolean.valueOf(!on) : null);
        });
    }

    /** The rear defroster to the other state. done: as {@link #toggleRecirc}. */
    public static void toggleRearDefrost(Context ctx, java.util.function.Consumer<Boolean> done) {
        final CarActor car = CarActor.get(ctx.getApplicationContext());
        car.runOnCarThread(() -> {
            Boolean on = car.rawAccess().readRearDefrost();
            boolean ok = on != null && car.rawAccess().setRearDefrost(!on);
            if (done != null) done.accept(ok ? Boolean.valueOf(!on) : null);
        });
    }

    /** The window purge: opens the windows, or closes the ones it opened.
     * Which way is read from the glass, never remembered. done: (was any
     * window open, or null when not readable; how many panes moved). */
    public static void togglePurge(Context ctx, java.util.function.BiConsumer<Boolean, Integer> done) {
        final Context app = ctx.getApplicationContext();
        final CarActor car = CarActor.get(app);
        car.runOnCarThread(() -> {
            CarAccess pc = car.rawAccess();
            Boolean open = purge.anyOpen(pc, Purge.targetsFromPrefs(Prefs.file(app)));
            int moved = open == null ? 0
                : open ? purge.close(pc) : purge.open(pc, Purge.targetsFromPrefs(Prefs.file(app)));
            if (done != null) done.accept(open, moved);
        });
    }

    public static void runAction(Context ctx, String a) {
        final Context app = ctx.getApplicationContext();
        if (a == null || NONE.equals(a) || !available(app, a)) return;
        if (haSlot(a) > 0) { HaAction.fire(haSlot(a), 0); return; }
        final CarActor car = CarActor.get(app);
        switch (a) {
            case SWAP:
                swapCarplay(app);
                break;
            case REAR_DEFROST:
                toggleRearDefrost(app, null);
                break;
            case RECIRC:
                toggleRecirc(app, null);
                break;
            case PURGE:
                togglePurge(app, null);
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
            case PLAY_PAUSE:
                MusicState.playPause();
                break;
            case DARKEST:
                darkestNow(app);
                break;
            case GATE:
                // Only while Home Assistant offers the gate, as the gate card does.
                if (GateState.available() && GateState.connected()) GateState.press();
                break;
            case BACK: {
                final Activity top = AppForeground.resumedActivity();
                // Back on the main page would close Drive Assist.
                if (top != null && !(top instanceof ComfortActivity)) top.runOnUiThread(top::onBackPressed);
                break;
            }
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
