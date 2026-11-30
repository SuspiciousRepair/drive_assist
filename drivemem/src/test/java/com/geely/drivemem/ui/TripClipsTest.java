package com.geely.drivemem.ui;

import com.geely.drivemem.util.Clips;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class TripClipsTest {
    @Test public void aClipWithACauseGetsAPin() {
        assertTrue(TripClips.pinned(Clips.ClipType.MANUAL, false));
        assertTrue(TripClips.pinned(Clips.ClipType.EMERGENCY_BRAKE, false));
        assertTrue(TripClips.pinned(Clips.ClipType.IMPACT, false));
        assertTrue(TripClips.pinned(Clips.ClipType.CRASH, false));
        assertTrue(TripClips.pinned(Clips.ClipType.PARKED, false));
        assertTrue(TripClips.pinned(Clips.ClipType.VALET, false));
    }

    // Twelve an hour in a continuous recording: no pin each.
    @Test public void anOrdinarySegmentGetsNone() {
        assertFalse(TripClips.pinned(Clips.ClipType.DRIVE, false));
        assertFalse(TripClips.pinned(null, false));
    }

    @Test public void aHeldClipAlwaysGetsOne() {
        assertTrue(TripClips.pinned(Clips.ClipType.DRIVE, true));
    }
}
