package com.geely.drivemem.controls;

import android.content.Context;
import android.util.Log;

import com.geely.drivemem.car.CarAccess;
import com.geely.drivemem.sensors.LocationHub;
import com.geely.drivemem.sensors.SunTimes;
import com.geely.drivemem.util.Prefs;

import java.util.Locale;
import java.util.TimeZone;

/** "Day and night by the sun" (Config > Appearance > Dark mode).
 *
 * The car has its own day/night choice: Light, Dark, or a schedule with two
 * clock times (06:30 and 18:00 as shipped). This switch does not touch that
 * choice. It only decides which two times the schedule uses:
 *  - off ("follow the car"): the car's own times;
 *  - on ("follow the sun"): sunrise and sunset where the car is.
 * A car set to fixed Light or Dark ignores the times either way.
 *
 * Nothing is timed here. The car does the switching itself, from the two
 * times; {@link #sync} only keeps them right. By day it moves the next
 * sunset, by night the next sunrise ({@link SunTimes#schedule}). It runs on
 * every watchdog tick and when the dashboard opens, so it is right after a
 * car start too, in another city, or after the car slept through a switch.
 *
 * modehelper does the write (a plain app cannot write the car's schedule) and
 * keeps the times the car had, to put them back when the switch goes off. */
public final class SunSchedule {
    private SunSchedule() {}

    /** Saves the switch and applies it at once. */
    public static void set(Context ctx, boolean on) {
        Prefs.setSunSchedule(ctx, on);
        sync(ctx);
    }

    /** Sends modehelper what the car's schedule must hold now. Idempotent
     * and cheap: modehelper writes a time only when it changed. */
    public static void sync(Context ctx) {
        try {
            if (!Prefs.getSunSchedule(ctx)) { HelperSync.nightFollowCar(ctx); return; }
            double[] place = place(ctx);
            if (place == null) return;              // no place yet: the times stay as they are
            String[] t = SunTimes.schedule(System.currentTimeMillis(), place[0], place[1], TimeZone.getDefault());
            if (t == null) return;                  // no sunrise or sunset here now (polar)
            HelperSync.nightSchedule(ctx, t[0], t[1]);
        } catch (Throwable t) { Log.w(CarAccess.TAG, "sun schedule: " + t); }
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
