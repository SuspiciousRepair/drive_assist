package com.geely.drivemem.sensors;

import com.geely.drivemem.car.CarAccess;
import com.geely.drivemem.car.CarActor;

/** The battery's state of health, from the car itself, into the hub
 * (CLAUDE.md rule 7).
 *
 * VHAL 557885544 (0x2140a868, BMSH_BAT_SOH), integer, 0.1 % steps. Read on
 * the car on 2026-12-01: 999, while the dongle's BMS DID 4B37 gave 99.9 %
 * (and 99.8 to 99.9 % all that day). So the car gives the same number, with
 * no dongle.
 *
 * {@link #SOH} is the one key consumers read: the car's value when there is
 * one, else the dongle's ({@link ObdHub#SOH}). The choice is made here,
 * once. */
public final class SohHub {
    private SohHub() {}

    /** BMSH_BAT_SOH. */
    static final int PROP_SOH = 557885544;
    /** SoH moves over months. */
    static final int POLL_MS = 60_000;

    /** Hub key: SoH from the car, %, one decimal (Float). */
    public static final String CAR = "car.soh";
    /** Hub key: SoH from the best source, %, one decimal (Float). */
    public static final String SOH = "battery.soh";

    public static final String SOURCE_CAR = "car";
    public static final String SOURCE_OBD = "obd2";

    /** Idempotent (both calls replace by key). */
    public static void register(CarActor a) {
        if (a == null) return;
        a.registerPoll(CAR, POLL_MS, SohHub::read);
        a.deriveFrom(SOH, new String[]{CAR, ObdHub.SOH}, (car, obd) -> pick(car, obd));
    }

    private static CarActor.Reading read(CarAccess c) {
        String raw = c.readAny(PROP_SOH, 0, 'i');
        if (raw == null) raw = c.readAny(PROP_SOH, 0, 'f');
        if (raw == null) return CarActor.Reading.error("no reading");
        Float pct = decode(raw);
        return pct != null ? CarActor.Reading.ok(pct) : CarActor.Reading.NOT_AVAILABLE;
    }

    /** Pure: "999" or "999.0" in, 99.9 out. Null when it is no number, or
     * out of 0.1 to 100 % (0 is what the car gives when it has no value). */
    public static Float decode(String raw) {
        if (raw == null) return null;
        try {
            double d = Double.parseDouble(raw.trim());
            if (Double.isNaN(d) || d < 1 || d > 1000) return null;
            return (float) (Math.round(d) / 10.0);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Pure: the car's value if it has one, else the dongle's. */
    static CarActor.Reading pick(CarActor.Reading car, CarActor.Reading obd) {
        if (isNumber(car)) return car;
        if (isNumber(obd)) return obd;
        return CarActor.Reading.NOT_AVAILABLE;
    }

    /** Pure: where {@link #SOH} comes from for these two readings, or null. */
    static String source(CarActor.Reading car, CarActor.Reading obd) {
        if (isNumber(car)) return SOURCE_CAR;
        if (isNumber(obd)) return SOURCE_OBD;
        return null;
    }

    /** Where {@link #SOH} comes from right now; the dongle when not known. */
    static String sourceNow() {
        CarActor a = CarActor.get();
        if (a == null) return SOURCE_OBD;
        String s = source(a.get(CAR), a.get(ObdHub.SOH));
        return s != null ? s : SOURCE_OBD;
    }

    private static boolean isNumber(CarActor.Reading r) {
        return r != null && r.status == CarActor.Reading.Status.OK && r.value instanceof Number;
    }
}
