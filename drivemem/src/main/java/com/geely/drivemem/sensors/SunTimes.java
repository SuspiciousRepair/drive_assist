package com.geely.drivemem.sensors;

import java.util.Calendar;
import java.util.TimeZone;

/** Sunrise and sunset for a place, and the two clock times the car's own
 * day/night schedule needs from them (controls/SunSchedule).
 *
 * The math is the usual sunrise equation: the sun's mean anomaly, the
 * equation of the centre, the ecliptic longitude, the declination, and the
 * hour angle for a sun 0.833 degrees under the horizon (its radius plus the
 * bend of the light in the air). It is good to about a minute or two, which
 * is finer than a day/night switch needs. No network, no tables.
 *
 * Pure Java: no Android, so it is tested on a desktop JVM. */
public final class SunTimes {
    private SunTimes() {}

    private static final double DAY_MS = 86_400_000.0;
    /** Julian date of the Unix epoch. */
    private static final double JD_UNIX = 2440587.5;
    /** Julian date of 2000-01-01 12:00, the epoch of the sun's numbers. */
    private static final double JD_2000 = 2451545.0;
    /** The sun's centre under the horizon at sunrise and sunset, degrees. */
    private static final double HORIZON_DEG = -0.833;

    /** The number of the solar day whose noon is nearest to this instant. */
    static long solarDay(long utcMs, double lonDeg) {
        double jd = utcMs / DAY_MS + JD_UNIX;
        return Math.round(jd - JD_2000 - 0.0009 + lonDeg / 360.0);
    }

    /** {sunrise, sunset} in UTC ms for one solar day ({@link #solarDay}), or
     * null when the sun does not rise or does not set that day (polar). */
    static long[] riseSet(long solarDay, double latDeg, double lonDeg) {
        double noon = solarDay + 0.0009 - lonDeg / 360.0;          // days since JD_2000
        double m = Math.toRadians(mod360(357.5291 + 0.98560028 * noon));
        double centre = 1.9148 * Math.sin(m) + 0.0200 * Math.sin(2 * m) + 0.0003 * Math.sin(3 * m);
        double lambda = Math.toRadians(mod360(Math.toDegrees(m) + centre + 180.0 + 102.9372));
        double transit = JD_2000 + noon + 0.0053 * Math.sin(m) - 0.0069 * Math.sin(2 * lambda);
        double sinDec = Math.sin(lambda) * Math.sin(Math.toRadians(23.4397));
        double cosDec = Math.cos(Math.asin(sinDec));
        double lat = Math.toRadians(latDeg);
        double cosHour = (Math.sin(Math.toRadians(HORIZON_DEG)) - Math.sin(lat) * sinDec)
            / (Math.cos(lat) * cosDec);
        if (!(cosHour >= -1.0 && cosHour <= 1.0)) return null;     // also NaN
        double hour = Math.toDegrees(Math.acos(cosHour)) / 360.0;  // in days
        return new long[]{toMs(transit - hour), toMs(transit + hour)};
    }

    private static long toMs(double jd) { return Math.round((jd - JD_UNIX) * DAY_MS); }

    private static double mod360(double d) {
        double r = d % 360.0;
        return r < 0 ? r + 360.0 : r;
    }

    /** The car's schedule for this instant: {light start, dark start} as
     * "HH:mm" in the given time zone, or null when there is no sunrise or
     * sunset around now (polar day or night) or the place is not a place.
     *
     * The car compares the clock with both times, each taken on today's
     * date, every minute. So the edge that already passed keeps the time it
     * had (the sunrise this morning, by day; the last sunset, by night), and
     * only the edge still to come moves: by day the next sunset, by night
     * the next sunrise. A time that would undo the car's present mode is
     * never written, so the screen does not flip back and forth at an edge.
     * Minutes are cut, not rounded, for the same reason. */
    public static String[] schedule(long nowMs, double latDeg, double lonDeg, TimeZone tz) {
        if (!(Math.abs(latDeg) <= 90.0) || !(Math.abs(lonDeg) <= 180.0) || tz == null) return null;
        long day = solarDay(nowMs, lonDeg);
        long lastRise = Long.MIN_VALUE, lastSet = Long.MIN_VALUE;
        long nextRise = Long.MAX_VALUE, nextSet = Long.MAX_VALUE;
        for (long d = day - 1; d <= day + 1; d++) {
            long[] rs = riseSet(d, latDeg, lonDeg);
            if (rs == null) return null;
            if (rs[0] <= nowMs) lastRise = Math.max(lastRise, rs[0]); else nextRise = Math.min(nextRise, rs[0]);
            if (rs[1] <= nowMs) lastSet = Math.max(lastSet, rs[1]); else nextSet = Math.min(nextSet, rs[1]);
        }
        if (lastRise == Long.MIN_VALUE || lastSet == Long.MIN_VALUE
                || nextRise == Long.MAX_VALUE || nextSet == Long.MAX_VALUE) return null;
        boolean sunUp = lastRise > lastSet;
        String light = hhmm(sunUp ? lastRise : nextRise, tz);
        String dark = hhmm(sunUp ? nextSet : lastSet, tz);
        return light.equals(dark) ? null : new String[]{light, dark};
    }

    /** "HH:mm" of an instant in a time zone, seconds cut. */
    static String hhmm(long utcMs, TimeZone tz) {
        Calendar c = Calendar.getInstance(tz);
        c.setTimeInMillis(utcMs);
        int h = c.get(Calendar.HOUR_OF_DAY), m = c.get(Calendar.MINUTE);
        return (h < 10 ? "0" : "") + h + ":" + (m < 10 ? "0" : "") + m;
    }
}
