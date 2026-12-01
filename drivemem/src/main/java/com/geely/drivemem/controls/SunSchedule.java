package com.geely.drivemem.controls;

import android.content.Context;
import android.util.Log;

import com.geely.drivemem.car.CarAccess;
import com.geely.drivemem.sensors.LocationHub;
import com.geely.drivemem.sensors.SunTimes;
import com.geely.drivemem.util.Prefs;

import java.util.Locale;
import java.util.TimeZone;

/** "Follow the car" / "Follow the sun" / "Follow the light" (Config >
 * Appearance > Day and night).
 *
 * The car has its own day/night choice: Light, Dark, or a schedule with two
 * clock times (06:30 and 18:00 as shipped). This switch does not touch that
 * choice. It only decides which two times the schedule uses:
 *  - follow the car: the car's own times;
 *  - follow the sun: sunrise and sunset where the car is;
 *  - follow the light: the sun's times, and dark too while the 360 cameras
 *    see little light around the car (a garage, a tunnel, a storm, a late
 *    dawn). The cameras never make a night light. See {@link #withCamera}.
 * A car set to fixed Light or Dark ignores the times either way.
 *
 * Nothing is timed here. The car does the switching itself, from the two
 * times; {@link #sync} only keeps them right. By day it moves the next
 * sunset, by night the next sunrise ({@link SunTimes#schedule}). It runs on
 * every watchdog tick and when the dashboard opens, so it is right after a
 * car start too, in another city, or after the car slept through a switch.
 *
 * modehelper does the write (a plain app cannot write the car's schedule) and
 * keeps the times the car had, to put them back when the car is followed again. */
public final class SunSchedule {
    private SunSchedule() {}

    /** Settings.System keys of the car's schedule (read only here; see
     * modehelper's NightSchedule and docs/field-catalog.md). */
    static final String KEY_LIGHT = "control_board_manu_holo_start_time";
    static final String KEY_DARK = "control_board_manu_dark_start_time";

    /** The three choices of the screen. */
    public static final int CAR = 0, SUN = 1, LIGHT = 2;

    /** The choice in use. A saved "light" on a car that does not say it
     * has the 360 cameras (a backup from another car) counts as "sun". */
    public static int choice(Context ctx) {
        return !Prefs.getSunSchedule(ctx) ? CAR : cameraOn(ctx) ? LIGHT : SUN;
    }

    /** Whether the car can follow the light at all: it must say it has the
     * 360 cameras (util/CarCaps). The tile is shown only then. */
    public static boolean canFollowLight(Context ctx) {
        try { return com.geely.drivemem.util.CarCaps.hasCameras(com.geely.drivemem.util.CarCaps.read(ctx)); }
        catch (Throwable t) { return false; }
    }

    /** Whether the cameras' light is used: picked, and the car has them. */
    public static boolean cameraOn(Context ctx) {
        return Prefs.getSunCamera(ctx) && canFollowLight(ctx);
    }

    /** Saves the choice and applies it at once. */
    public static void set(Context ctx, int choice) {
        Prefs.setSunCamera(ctx, choice == LIGHT);
        set(ctx, choice != CAR);
    }

    private static void set(Context ctx, boolean sun) {
        // Going to the sun: the settings still hold the car's own times.
        // Remember them, to show on the "Follow the car" tile.
        if (sun && !Prefs.getSunSchedule(ctx)) {
            String[] car = readCar(ctx);
            if (car != null) Prefs.setSunCarTimes(ctx, car[0] + "," + car[1]);
        }
        Prefs.setSunSchedule(ctx, sun);
        sync(ctx);
    }

    /** The car's own {light, dark} times for the screen, or null when not
     * known. While the car is followed, they are what its settings hold.
     * While the sun is followed, the settings hold the sun's times, so it is
     * the pair remembered when the sun was turned on. */
    public static String[] carTimes(Context ctx) {
        return Prefs.getSunSchedule(ctx) ? parseTimes(Prefs.getSunCarTimes(ctx)) : readCar(ctx);
    }

    /** {light, dark} for the sun where the car is now, or null with no place
     * or no sunrise. The same pair {@link #sync} sends. */
    public static String[] sunTimes(Context ctx) {
        try {
            double[] place = place(ctx);
            return place == null ? null
                : SunTimes.schedule(System.currentTimeMillis(), place[0], place[1], TimeZone.getDefault());
        } catch (Throwable t) { return null; }
    }

    private static String[] readCar(Context ctx) {
        try {
            android.content.ContentResolver cr = ctx.getContentResolver();
            return parseTimes(android.provider.Settings.System.getString(cr, KEY_LIGHT)
                + "," + android.provider.Settings.System.getString(cr, KEY_DARK));
        } catch (Throwable t) { return null; }
    }

    /** {light, dark} from "HH:mm,HH:mm", or null when it is not two clock
     * times. Pure. */
    static String[] parseTimes(String text) {
        if (text == null || text.length() != 11 || text.charAt(5) != ',') return null;
        String a = text.substring(0, 5), b = text.substring(6);
        return clock(a) && clock(b) ? new String[]{a, b} : null;
    }

    private static boolean clock(String t) {
        if (t.charAt(2) != ':') return false;
        for (int i = 0; i < 5; i++) if (i != 2 && !Character.isDigit(t.charAt(i))) return false;
        return Integer.parseInt(t.substring(0, 2)) <= 23 && Integer.parseInt(t.substring(3)) <= 59;
    }

    /** Sends modehelper what the car's schedule must hold now. Idempotent
     * and cheap: modehelper writes a time only when it changed. */
    public static void sync(Context ctx) {
        try {
            if (!Prefs.getSunSchedule(ctx)) { HelperSync.nightFollowCar(ctx); return; }
            // No place yet, or no sunrise or sunset here now (polar): the
            // times stay as they are.
            String[] t = sunTimes(ctx);
            boolean camera = cameraOn(ctx);
            com.geely.drivemem.car.CameraLight.expire(ctx);
            if (t != null) {
                t = withCamera(t, camera && com.geely.drivemem.car.CameraLight.dark());
                HelperSync.nightSchedule(ctx, t[0], t[1], camera);
            }
        } catch (Throwable t) { Log.w(CarAccess.TAG, "sun schedule: " + t); }
    }

    /** The times to send: the sun's, or, while the cameras say it is dark,
     * a pair that makes the car dark now. The car is light only between its
     * light time and its dark time, so a dark time one minute after the
     * light time leaves no light part of the day. It is the same pair at any
     * hour, so nothing has to be timed, and at night it changes nothing.
     * When the cameras see light again, the sun's pair goes back. Pure. */
    static String[] withCamera(String[] sun, boolean cameraDark) {
        if (!cameraDark) return sun;
        int h = Integer.parseInt(sun[0].substring(0, 2)), m = Integer.parseInt(sun[0].substring(3));
        int next = (h * 60 + m + 1) % (24 * 60);
        return new String[]{sun[0], String.format(Locale.US, "%02d:%02d", next / 60, next % 60)};
    }

    /** {lat, lon}: the hub's fix, else the last place the sun was worked out
     * for (a start in a garage has no fix). Null when there is neither. */
    private static double[] place(Context ctx) {
        LocationHub.Fix f = LocationHub.get(ctx);
        if (f != null) {
            String text = placeText(f.lat, f.lon);
            if (!text.equals(Prefs.getSunPlace(ctx))) Prefs.setSunPlace(ctx, text);
            return new double[]{f.lat, f.lon};
        }
        return parsePlace(Prefs.getSunPlace(ctx));
    }

    /** "lat,lon" at 0.1 degree (about 11 km): the sun moves under a minute
     * over that, and the app keeps no finer place than it needs. Pure. */
    static String placeText(double lat, double lon) {
        return String.format(Locale.US, "%.1f,%.1f", lat, lon);
    }

    /** {lat, lon} from {@link #placeText}, or null. Pure. */
    static double[] parsePlace(String text) {
        if (text == null) return null;
        int c = text.indexOf(',');
        if (c <= 0) return null;
        try {
            double lat = Double.parseDouble(text.substring(0, c));
            double lon = Double.parseDouble(text.substring(c + 1));
            return Math.abs(lat) <= 90.0 && Math.abs(lon) <= 180.0 ? new double[]{lat, lon} : null;
        } catch (NumberFormatException e) { return null; }
    }
}
