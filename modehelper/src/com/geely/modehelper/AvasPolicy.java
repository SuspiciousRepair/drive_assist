package com.geely.modehelper;

/**
 * Decides whether the saved AVAS choice must be written to the car.
 *
 * Mode 0 = muted, 1.. = an active sound type. The saved choice is the truth and
 * is only changed by the Drive Assist toggle: the car re-arms AVAS on wake and
 * power-on, so copying the car's value back over the saved one (the old
 * "mirror") turned a saved "off" into "on" for good.
 */
final class AvasPolicy {
    private AvasPolicy() {}

    /** The mode to write to the car, or null when it already matches the choice. */
    static Integer toWrite(int car, int saved) {
        if (saved == 0) return car == 0 ? null : 0;
        // Saved "on": any active type is fine, so a sound type picked in the
        // car's own Settings is not overridden. Only a muted car is brought back.
        return car == 0 ? saved : null;
    }

    /** Whether the car's mode is the driver's sound type, to keep for the
     * next "on". With "off" saved, a sound on the car is the car's own
     * re-arm (its default type), not a pick: keeping it lost the driver's
     * type. Mode 0 is no type. */
    static boolean learnsType(int car, int saved) {
        return car != 0 && saved != 0;
    }

    /** The mode a toggle writes: off when the car has any sound on, else
     * the last active sound type (1 when none was seen yet). */
    static int toggled(int car, int lastOnType) {
        if (car != 0) return 0;
        return lastOnType > 0 ? lastOnType : 1;
    }
}
