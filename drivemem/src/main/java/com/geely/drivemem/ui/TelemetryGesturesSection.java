package com.geely.drivemem.ui;

import android.app.Activity;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.geely.drivemem.R;
import com.geely.drivemem.controls.HelperSync;
import com.geely.drivemem.gesture.FingerGestures;
import com.geely.drivemem.gesture.GestureActions;
import com.geely.drivemem.util.Prefs;
import com.geely.drivemem.util.Style;

import java.util.List;

/** Config > Gestures: the multi-finger gestures (gesture/GestureActions).
 *
 * - on / off;
 * - also on other apps' screens (the root touch reader, started by modehelper);
 * - what the warmer / cooler / fan actions set: the car's own temperature and
 *   fan, or the ruler;
 * - the action of every gesture: 3, 4 and 5 fingers swiped four ways or
 *   tapped, and (our own screens only) 2 fingers tapped or pinched;
 * - the action of each switch tile of the Climate card.
 *
 * A change that decides whether the root reader runs goes to modehelper at
 * once (HelperSync.push), not at the next watchdog tick. */
public final class TelemetryGesturesSection extends LinearLayout {

    /** Swipe rows, in the order of FingerGestures.swipe's dir. */
    private static final int[] SWIPE_LABELS = {R.string.cfg_gestures_swipe_up, R.string.cfg_gestures_swipe_down,
        R.string.cfg_gestures_swipe_left, R.string.cfg_gestures_swipe_right};
    private static final int[] FINGER_CARDS = {R.string.cfg_gestures_card3, R.string.cfg_gestures_card4,
        R.string.cfg_gestures_card5};
    private static final int[] BUTTON_LABELS = {R.string.cfg_gestures_button1, R.string.cfg_gestures_button2,
        R.string.cfg_gestures_button3};

    /** Reads and saves one row's action. */
    private interface Slot { String get(); void set(String action); }

    public TelemetryGesturesSection(Activity activity) {
        super(activity);
        setOrientation(VERTICAL);

        addView(Style.header(activity, activity.getString(R.string.cfg_gestures_header)));
        LinearLayout col = ConfigCards.column(activity);
        LinearLayout col2 = ConfigCards.column(activity);
        addView(ConfigCards.columns(activity, col, col2));

        LinearLayout main = ConfigCards.card(activity, activity.getString(R.string.cfg_gestures_card));
        ConfigCards.add(col, main);
        main.addView(Style.toggleRow(activity, activity.getString(R.string.cfg_gestures_on),
            Prefs.getGesturesOn(activity), on -> {
                Prefs.setGesturesOn(activity, on);
                HelperSync.push(activity);
            }));
        main.addView(ConfigCards.hint(activity, activity.getString(R.string.cfg_gestures_on_hint)));
        main.addView(Style.toggleRow(activity, activity.getString(R.string.cfg_gestures_any_screen),
            Prefs.getGesturesAnyScreen(activity), on -> {
                Prefs.setGesturesAnyScreen(activity, on);
                HelperSync.push(activity);
            }));
        final String phone = com.geely.drivemem.state.CarplayState.phoneName(activity);
        main.addView(ConfigCards.hint(activity, activity.getString(R.string.cfg_gestures_any_screen_hint, phone)));

        // Warmer, cooler and the fan: the car's own climate, or the ruler.
        final String[] modes = {Prefs.GESTURES_CLIMATE_CAR, Prefs.GESTURES_CLIMATE_RULER};
        final String[] modeNames = {activity.getString(R.string.cfg_gestures_climate_car),
                                    activity.getString(R.string.cfg_gestures_climate_ruler)};
        LinearLayout climate = ConfigCards.card(activity, activity.getString(R.string.cfg_gestures_swipe3_card));
        ConfigCards.add(col, climate);
        TextView modeVal = ConfigCards.valueBox(activity, "", false);
        Runnable showMode = () -> ConfigCards.styleValue(modeVal,
            modeNames[indexOf(modes, Prefs.getGesturesClimate(activity))], false);
        showMode.run();
        Runnable flip = () -> {
            int i = indexOf(modes, Prefs.getGesturesClimate(activity));
            Prefs.setGesturesClimate(activity, modes[(i + 1) % modes.length]);
            showMode.run();
        };
        climate.addView(ConfigCards.stepRow(activity, activity.getString(R.string.cfg_gestures_climate),
            modeVal, flip, flip));
        climate.addView(ConfigCards.hint(activity, activity.getString(R.string.cfg_gestures_climate_hint)));

        // 3, 4 and 5 fingers: four swipes and a tap each.
        final List<String> choices = GestureActions.choices(activity);
        for (int fingers = 3; fingers <= 5; fingers++) {
            LinearLayout card = ConfigCards.card(activity, activity.getString(FINGER_CARDS[fingers - 3]));
            ConfigCards.add(fingers == 3 ? col : col2, card);
            for (int dir = 0; dir < 4; dir++) {
                card.addView(gestureRow(activity, FingerGestures.swipe(fingers, dir), SWIPE_LABELS[dir], choices));
            }
            card.addView(gestureRow(activity, FingerGestures.tap(fingers), R.string.cfg_gestures_tap, choices));
            if (fingers == 3) card.addView(ConfigCards.hint(activity, activity.getString(R.string.cfg_gestures_tap_hint)));
        }

        // 2 fingers: our own screens only.
        LinearLayout two = ConfigCards.card(activity, activity.getString(R.string.cfg_gestures_card2));
        ConfigCards.add(col, two);
        two.addView(gestureRow(activity, FingerGestures.TAP2, R.string.cfg_gestures_tap, choices));
        two.addView(gestureRow(activity, FingerGestures.PINCH_IN, R.string.cfg_gestures_pinch_in, choices));
        two.addView(gestureRow(activity, FingerGestures.PINCH_OUT, R.string.cfg_gestures_pinch_out, choices));
        two.addView(ConfigCards.hint(activity, activity.getString(R.string.cfg_gestures_card2_hint)));

        // The Climate card's switch tiles.
        final List<String> buttonChoices = GestureActions.buttonChoices(activity);
        LinearLayout buttons = ConfigCards.card(activity, activity.getString(R.string.cfg_gestures_buttons_card));
        ConfigCards.add(col2, buttons);
        for (int n = 1; n <= GestureActions.BUTTON_SLOTS; n++) {
            final int slot = n;
            buttons.addView(row(activity, BUTTON_LABELS[n - 1], buttonChoices, new Slot() {
                @Override public String get() { return GestureActions.buttonAction(activity, slot); }
                @Override public void set(String a) { Prefs.setClimateButton(activity, slot, a); }
            }));
        }
    }

    private static LinearLayout gestureRow(Activity a, int gesture, int label, List<String> choices) {
        return row(a, label, choices, new Slot() {
            @Override public String get() { return GestureActions.actionFor(a, gesture); }
            @Override public void set(String action) { GestureActions.setActionFor(a, gesture, action); }
        });
    }

    /** ‹ action › for one gesture or button, over the actions this car can run. */
    private static LinearLayout row(Activity a, int label, List<String> choices, Slot slot) {
        TextView val = ConfigCards.valueBox(a, "", false);
        Runnable show = () -> {
            String cur = slot.get();
            ConfigCards.styleValue(val, actionName(a, cur), GestureActions.NONE.equals(cur));
        };
        show.run();
        Runnable down = () -> step(choices, -1, slot, show);
        Runnable up = () -> step(choices, +1, slot, show);
        return ConfigCards.stepRow(a, a.getString(label), val, down, up);
    }

    private static void step(List<String> choices, int dir, Slot slot, Runnable show) {
        int i = choices.indexOf(slot.get());
        if (i < 0) i = 0;
        i = (i + dir + choices.size()) % choices.size();
        slot.set(choices.get(i));
        show.run();
    }

    static String actionName(Activity a, String id) {
        switch (id) {
            case GestureActions.TEMP_UP: return a.getString(R.string.gesture_act_temp_up);
            case GestureActions.TEMP_DOWN: return a.getString(R.string.gesture_act_temp_down);
            case GestureActions.FAN_UP: return a.getString(R.string.gesture_act_fan_up);
            case GestureActions.FAN_DOWN: return a.getString(R.string.gesture_act_fan_down);
            case GestureActions.SWAP: return a.getString(R.string.gesture_act_swap,
                com.geely.drivemem.state.CarplayState.phoneName(a));
            case GestureActions.REAR_DEFROST: return a.getString(R.string.gesture_act_rear_defrost);
            case GestureActions.RECIRC: return a.getString(R.string.gesture_act_recirc);
            case GestureActions.PURGE: return a.getString(R.string.gesture_act_purge);
            case GestureActions.CLIMATE_OFF: return a.getString(R.string.gesture_act_climate_off);
            case GestureActions.TURBO: return a.getString(R.string.gesture_act_turbo);
            case GestureActions.REGEN: return a.getString(R.string.gesture_act_regen);
            case GestureActions.AVAS: return a.getString(R.string.gesture_act_avas);
            case GestureActions.DASHCAM_CLIP: return a.getString(R.string.gesture_act_dashcam);
            case GestureActions.CARPLAY: return a.getString(R.string.gesture_act_carplay,
                com.geely.drivemem.state.CarplayState.phoneName(a));
            case GestureActions.HOME: return a.getString(R.string.gesture_act_home);
            default: return a.getString(R.string.gesture_act_none);
        }
    }

    private static int indexOf(String[] a, String v) {
        for (int i = 0; i < a.length; i++) if (a[i].equals(v)) return i;
        return 0;
    }
}
