package com.geely.drivemem.ui;

import com.geely.drivemem.util.Clips;

/** Which dashcam clips of a trip get a pin on its map. Pure.
 *
 * A clip that something caused (an event, a hand-started recording, motion
 * in Park, Valet) or that the driver held is one of a few, and each has a
 * place worth showing. An ordinary segment of a continuous recording is one
 * of many, twelve an hour: those get no pin, the trip page plays them from
 * the place picked on the height chart. */
final class TripClips {
    private TripClips() {}

    static boolean pinned(Clips.ClipType type, boolean held) {
        return held || (type != null && type != Clips.ClipType.DRIVE);
    }
}
