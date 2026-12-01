package com.geely.drivemem.car;

/** Publishes the cruise control state into the hub (CLAUDE.md rule 7).
 *
 * The car gives the state only, not the set speed (docs/field-catalog.md,
 * "Cruise Control & ADAS"; docs/field-history.md has how it was found):
 * - VHAL 557887630 (int) and 557884450 (float) carry the same value (read
 *   side by side on the car, 2026-12-01).
 * - Seen on a drive in traffic with adaptive cruise, 2026-12-01:
 *   0 = off; 1 and 2 = armed, not on (2 while stopped and for 2 s after
 *   the brake pedal ended cruise at 28 km/h, then 1; what tells them apart
 *   is not known); 3 = on, green icon, the car sets the speed; 6 = on, stopped behind traffic, the car moves off by itself
 *   (first 10 s); 7 = on, stopped longer, the car waits for the driver
 *   and sounds when the traffic moves; 5 = on, seen for 2 to 4 s as
 *   the car moves off and once at 19 km/h (meaning not known).
 * - 4 was never seen. The brake pedal signal stays 0 while the car slows
 *   itself with cruise control on.
 * So 1 and 2 are armed, and 3 to 7 mean cruise control is on.
 *
 * The poll runs only while the motion sensor stream runs (out of Park, CAN
 * live): {@link com.geely.drivemem.sensors.ImuHub} registers it and takes it
 * off, so a parked car reads nothing. */
public final class CruiseHub {
    private CruiseHub() {}

    /** Cruise control state, integer form. */
    static final int PROP_STATE_INT = 557887630;
    /** Cruise control state, float form (same values). */
    static final int PROP_STATE_FLOAT = 557884450;

    static final int POLL_MS = 2_000;

    public static final int OFF = 0;
    /** The lowest and highest number that mean cruise control is on. */
    public static final int ON_MIN = 3;
    public static final int ON_MAX = 7;

    /** Pure: true when cruise control is on (not only armed). */
    public static boolean isOn(Integer state) {
        return state != null && state >= ON_MIN && state <= ON_MAX;
    }

    /** Hub key: the car's own cruise state number (Integer), passed on as
     * the car gave it: 0 off, 1 and 2 armed, 3 to 7 on (see the class note). */
    public static final String STATE = "car.cruise";

    public static void register(CarActor a) {
        if (a == null) return;
        a.registerPoll(STATE, POLL_MS, CruiseHub::read);
    }

    /** Removes the poll and marks the key not available, so nothing keeps
     * reading the state of the last drive. */
    public static void unregister(CarActor a) {
        if (a == null) return;
        a.unregisterPoll(STATE);
        a.injectReading(STATE, CarActor.Reading.NOT_AVAILABLE);
    }

    private static CarActor.Reading read(CarAccess c) {
        String raw = c.readAny(PROP_STATE_INT, 0, 'i');
        if (raw == null) raw = c.readAny(PROP_STATE_FLOAT, 0, 'f');
        if (raw == null) return CarActor.Reading.error("no reading");
        Integer v = decode(raw);
        return v != null ? CarActor.Reading.ok(v) : CarActor.Reading.error("bad value: " + raw);
    }

    /** Pure decoder: "7" or "7.0" -> 7; null for text that is no state number. */
    public static Integer decode(String raw) {
        if (raw == null) return null;
        try {
            double d = Double.parseDouble(raw.trim());
            if (Double.isNaN(d) || d < 0 || d > 255) return null;
            return (int) Math.round(d);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** The latest state from the hub, or null when there is none. */
    public static Integer latest() {
        CarActor a = CarActor.get();
        if (a == null) return null;
        CarActor.Reading r = a.get(STATE);
        if (r == null || r.status != CarActor.Reading.Status.OK || !(r.value instanceof Number)) return null;
        return ((Number) r.value).intValue();
    }
}
