package com.geely.drivemem.controls;

import android.content.Context;
import android.util.Log;

import com.geely.drivemem.car.CarAccess;
import com.geely.drivemem.sensors.LocationHub;
import com.geely.drivemem.sensors.SunTimes;
import com.geely.drivemem.util.Prefs;

import java.util.Locale;
import java.util.TimeZone;

/** "Car's times" / "Sun" / "Sun and cameras" (Config > Appearance > Day
 * and night).
 *
 * The car has its own day/night choice: Light, Dark, or a schedule with two
 * clock times (06:30 and 18:00 as shipped). The choice here decides which
 * two times the schedule uses:
 *  - car's times: the car's own times;
 *  - sun: sunrise and sunset where the car is;
 *  - sun and cameras: the sun's times, and while the 360 cameras see
 *    little light around the car by day (a garage, a tunnel, a storm, a
 *    late dawn) the car's choice is set to Dark, and back to its schedule
 *    when they see light again. The cameras never make a night light. See
 *    {@link #darkPlace}.
 * A car set to fixed Light or Dark by the driver ignores the times and is
 * left alone.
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
        // Remember them, to show on the "Car's times" tile.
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
            if (!Prefs.getSunSchedule(ctx)) {
                HelperSync.nightFollowCar(ctx);
                com.geely.drivemem.car.CameraLight.reset(ctx);
                darkPlace(ctx, false);
                return;
            }
            // No place yet, or no sunrise or sunset here now (polar): the
            // times stay as they are.
            String[] t = sunTimes(ctx);
            boolean camera = cameraOn(ctx);
            if (camera) com.geely.drivemem.car.CameraLight.expire(ctx);
            else com.geely.drivemem.car.CameraLight.reset(ctx);
            if (t != null) HelperSync.nightSchedule(ctx, t[0], t[1], camera);
            else HelperSync.nightCamera(ctx, camera);   // the helper still learns the choice
            java.util.Calendar c = java.util.Calendar.getInstance();
            boolean night = t != null && inDarkHours(t[0], t[1],
                c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE));
            // At night the schedule is dark by itself: the car's choice stays
            // "schedule", and is not written to Dark every evening.
            darkPlace(ctx, camera && !night && com.geely.drivemem.car.CameraLight.dark());
        } catch (Throwable t) { Log.w(CarAccess.TAG, "sun schedule: " + t); }
    }

    /** Pure: whether the schedule {light, dark} ("HH:mm") is in its dark
     * hours at this minute of the day. */
    static boolean inDarkHours(String light, String dark, int minuteOfDay) {
        int l = minutes(light), d = minutes(dark);
        if (l < 0 || d < 0 || l == d) return false;
        return l < d ? (minuteOfDay < l || minuteOfDay >= d) : (minuteOfDay >= d && minuteOfDay < l);
    }

    private static int minutes(String t) {
        if (t == null || t.length() != 5 || !clock(t)) return -1;
        return Integer.parseInt(t.substring(0, 2)) * 60 + Integer.parseInt(t.substring(3));
    }

    /** Before Cleanup removes the app: a Dark that "Sun and cameras" set
     * goes back to the car's schedule. Nobody would undo it afterwards. */
    public static void restoreLook(Context ctx) {
        try { darkPlace(ctx, false); } catch (Throwable t) { Log.w(CarAccess.TAG, "restore look: " + t); }
    }

    /** The car's own choice of look (car property, read and write): fixed
     * Light, fixed Dark, or its schedule. See docs/field-catalog.md. */
    static final int THEME_MODE = 557875221;
    static final int THEME_DARK = 0x20150102, THEME_SCHEDULE = 0x20150105;

    /** A dark place by day: the car is set to its Dark look, and back to
     * its schedule when the cameras see light again. The schedule's two
     * times are not touched. A pref remembers that the Dark is ours, so a
     * Dark that the driver picked in the car is never taken away. */
    private static void darkPlace(Context ctx, boolean dark) {
        final Context app = ctx.getApplicationContext();
        boolean ours = Prefs.getSunCameraDark(app);
        if (!dark && !ours) return;                      // the usual case: nothing to read
        final com.geely.drivemem.car.CarActor actor = com.geely.drivemem.car.CarActor.get(app);
        actor.runOnCarThread(() -> {
            final CarAccess car = actor.rawAccess();
            if (car == null) return;
            boolean oursNowBefore = Prefs.getSunCameraDark(app);
            if (!dark && !oursNowBefore) return;
            Integer now = car.readIntRaw(THEME_MODE, 0);
            if (now == null) return;                     // no answer: again at the next sync
            Integer write = themeWrite(dark, oursNowBefore, now);
            if (write != null && !car.setIntRaw(THEME_MODE, 0, write)) return;
            boolean oursNow = oursAfter(dark, oursNowBefore, now);
            if (oursNow != oursNowBefore) Prefs.setSunCameraDark(app, oursNow);
        });
    }

    /** Pure: the value to write to {@link #THEME_MODE}, or null for no
     * write. Dark only over the schedule; the schedule back only over a
     * Dark that is ours. */
    static Integer themeWrite(boolean dark, boolean ours, int now) {
        if (dark) return now == THEME_SCHEDULE ? Integer.valueOf(THEME_DARK) : null;
        return ours && now == THEME_DARK ? Integer.valueOf(THEME_SCHEDULE) : null;
    }

    /** Pure: whether the car's Dark is ours after {@link #themeWrite}. A
     * Dark found with no mark is the driver's; a mark with the car no
     * longer on Dark means the driver picked something else. */
    static boolean oursAfter(boolean dark, boolean ours, int now) {
        if (!dark) return false;
        return now == THEME_SCHEDULE || (ours && now == THEME_DARK);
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
