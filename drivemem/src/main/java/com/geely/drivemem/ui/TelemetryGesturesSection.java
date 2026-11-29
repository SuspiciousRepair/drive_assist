package com.geely.drivemem.ui;

import android.app.Activity;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.geely.drivemem.R;
import com.geely.drivemem.controls.HelperSync;
import com.geely.drivemem.gesture.GestureActions;
import com.geely.drivemem.util.Prefs;
import com.geely.drivemem.util.Style;

import java.util.List;

/** Config > Gestures: the multi-finger gestures (gesture/GestureActions).
 *
 * - on / off;
 * - also on other apps' screens (the root touch reader, started by modehelper);
 * - what 3-finger swipes set: the car's own temperature and fan, or the ruler;
 * - the 4-finger sideways swipe to CarPlay;
 * - the actions of a 4- and a 5-finger tap.
 *
 * A change that decides whether the root reader runs goes to modehelper at
 * once (HelperSync.push), not at the next watchdog tick. */
public final class TelemetryGesturesSection extends LinearLayout {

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

        // 3 fingers: the car's own climate, or the ruler.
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

        // 4 and 5 fingers.
        LinearLayout more = ConfigCards.card(activity, activity.getString(R.string.cfg_gestures_more_card));
        ConfigCards.add(col2, more);
        more.addView(Style.toggleRow(activity, activity.getString(R.string.cfg_gestures_carplay, phone),
            Prefs.getGesturesCarplaySwipe(activity), on -> Prefs.setGesturesCarplaySwipe(activity, on)));
        more.addView(ConfigCards.hint(activity, activity.getString(R.string.cfg_gestures_carplay_hint, phone)));
        more.addView(tapRow(activity, 4, R.string.cfg_gestures_tap4));
        more.addView(tapRow(activity, 5, R.string.cfg_gestures_tap5));
        more.addView(ConfigCards.hint(activity, activity.getString(R.string.cfg_gestures_tap_hint)));
    }

    /** ‹ action › for an N-finger tap, over the actions this car can run. */
    private static LinearLayout tapRow(Activity a, int fingers, int label) {
        final List<String> choices = GestureActions.tapChoices(a);
        TextView val = ConfigCards.valueBox(a, "", false);
        Runnable show = () -> {
            String cur = Prefs.getGestureTap(a, fingers);
            ConfigCards.styleValue(val, actionName(a, cur), GestureActions.NONE.equals(cur));
        };
        show.run();
        Runnable down = () -> step(a, fingers, choices, -1, show);
        Runnable up = () -> step(a, fingers, choices, +1, show);
        return ConfigCards.stepRow(a, a.getString(label), val, down, up);
    }

    private static void step(Activity a, int fingers, List<String> choices, int dir, Runnable show) {
        int i = choices.indexOf(Prefs.getGestureTap(a, fingers));
        if (i < 0) i = 0;
        i = (i + dir + choices.size()) % choices.size();
        Prefs.setGestureTap(a, fingers, choices.get(i));
        show.run();
    }

    static String actionName(Activity a, String id) {
        switch (id) {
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
