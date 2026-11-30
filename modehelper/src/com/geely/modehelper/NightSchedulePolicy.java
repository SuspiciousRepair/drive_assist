package com.geely.modehelper;

/** The decisions of {@link NightSchedule}, with no Android in them. */
final class NightSchedulePolicy {
    private NightSchedulePolicy() {}

    /** A clock time the car's parser takes: "HH:mm", 00:00 to 23:59. Pure. */
    static boolean valid(String hhmm) {
        if (hhmm == null || hhmm.length() != 5 || hhmm.charAt(2) != ':') return false;
        for (int i = 0; i < 5; i++) {
            if (i != 2 && (hhmm.charAt(i) < '0' || hhmm.charAt(i) > '9')) return false;
        }
        int h = (hhmm.charAt(0) - '0') * 10 + (hhmm.charAt(1) - '0');
        int m = (hhmm.charAt(3) - '0') * 10 + (hhmm.charAt(4) - '0');
        return h <= 23 && m <= 59;
    }

    /** What to write for a sun schedule: {light, dark}, each null when the
     * car already has that time. Null when the request is not usable: a bad
     * time, or light equal to dark (the car then does nothing at all). Pure. */
    static String[] sunWrites(String curLight, String curDark, String light, String dark) {
        if (!valid(light) || !valid(dark) || light.equals(dark)) return null;
        return new String[]{light.equals(curLight) ? null : light, dark.equals(curDark) ? null : dark};
    }

    /** The car-events line for a sun schedule that was written. */
    static String sunLine(String light, String dark) {
        return "day/night: by the sun, light " + light + ", dark " + dark;
    }

    /** The car-events line for the car's own times put back. */
    static String carLine(String light, String dark) {
        return "day/night: the car's own times back, light " + name(light) + ", dark " + name(dark);
    }

    private static String name(String hhmm) { return hhmm == null ? "not set" : hhmm; }
}
