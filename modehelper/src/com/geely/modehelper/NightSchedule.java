package com.geely.modehelper;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.provider.Settings;

/**
 * Writes the two times of the car's own day/night schedule, for Drive
 * Assist's "Sun" and "Sun and cameras".
 *
 * How the car does it: CarService (CarNightService) keeps the schedule in two
 * Settings.System keys, {@link #KEY_LIGHT} and {@link #KEY_DARK} ("HH:mm";
 * the car ships 06:30 and 18:00). It reads both again every minute and at
 * once when one changes, and goes light when light start < now < dark start.
 * It does so only while the car's own day/night choice is on its schedule; a
 * car set to fixed Light or Dark ignores both keys. The car's code also has a
 * sunrise/sunset schedule, but it is never used (its switch always answers
 * "manual"). Read from CarService and tried on the car on 2026-11-30: a new
 * light start changed the head unit's mode within a second.
 *
 * Drive Assist does the sun math (it has the place) and sends the two times
 * in SET_MODE on every watchdog tick; a plain app cannot write these keys, so
 * the write is here. The first write keeps the times the car had, and
 * {@link #EXTRA_CAR} (the switch off) and Cleanup put them back.
 *
 * The decisions are in {@link NightSchedulePolicy}, plain Java, tested on a
 * desktop JVM.
 */
final class NightSchedule {
    private NightSchedule() {}

    /** Settings.System: when the car goes light, "HH:mm". */
    static final String KEY_LIGHT = "control_board_manu_holo_start_time";
    /** Settings.System: when the car goes dark, "HH:mm". */
    static final String KEY_DARK = "control_board_manu_dark_start_time";

    /** SET_MODE extras: the two times to write. */
    static final String EXTRA_LIGHT = "night_light";
    static final String EXTRA_DARK = "night_dark";
    /** SET_MODE extra: "Car's times" is picked, the car's own times come back. */
    static final String EXTRA_CAR = "night_follow_car";

    /** True while the keys hold our times and the prefs below hold the car's. */
    static final String PREF_ON = "night_sun";
    static final String PREF_CAR_LIGHT = "night_car_light";
    static final String PREF_CAR_DARK = "night_car_dark";

    /** One SET_MODE message. Returns a line for the car-events log when a
     * time was written, else null. */
    static String onSetMode(Context ctx, Intent it) {
        if (it.getBooleanExtra(EXTRA_CAR, false)) return followCar(ctx);
        if (it.hasExtra(EXTRA_LIGHT) || it.hasExtra(EXTRA_DARK)) {
            return followSun(ctx, it.getStringExtra(EXTRA_LIGHT), it.getStringExtra(EXTRA_DARK));
        }
        return null;
    }

    static String followSun(Context ctx, String light, String dark) {
        ContentResolver cr = ctx.getContentResolver();
        String curLight = Settings.System.getString(cr, KEY_LIGHT);
        String curDark = Settings.System.getString(cr, KEY_DARK);
        String[] w = NightSchedulePolicy.sunWrites(curLight, curDark, light, dark);
        if (w == null) return null;
        SharedPreferences p = prefs(ctx);
        if (!p.getBoolean(PREF_ON, false)) {
            // commit, not apply: the car's times must be safe before they are replaced
            p.edit().putBoolean(PREF_ON, true)
                .putString(PREF_CAR_LIGHT, curLight).putString(PREF_CAR_DARK, curDark).commit();
        }
        if (w[0] == null && w[1] == null) return null;
        if (w[0] != null) Settings.System.putString(cr, KEY_LIGHT, w[0]);
        if (w[1] != null) Settings.System.putString(cr, KEY_DARK, w[1]);
        return NightSchedulePolicy.sunLine(light, dark);
    }

    /** The car's own times back, when we replaced them. Also for Cleanup. */
    static String followCar(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (!p.getBoolean(PREF_ON, false)) return null;
        ContentResolver cr = ctx.getContentResolver();
        String light = p.getString(PREF_CAR_LIGHT, null), dark = p.getString(PREF_CAR_DARK, null);
        // A key the car did not have is written back as "not set" (null).
        Settings.System.putString(cr, KEY_LIGHT, light);
        Settings.System.putString(cr, KEY_DARK, dark);
        p.edit().remove(PREF_ON).remove(PREF_CAR_LIGHT).remove(PREF_CAR_DARK).commit();
        return NightSchedulePolicy.carLine(light, dark);
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("modehelper", Context.MODE_PRIVATE);
    }
}
