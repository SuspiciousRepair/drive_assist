package com.geely.drivemem.gesture;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;

/** What a gesture does before the owner picks, and which tiles the Climate
 * card shows for the picked buttons. */
public class GestureActionsTest {

    // Nothing changes for an owner who never opens Config > Gestures.
    @Test public void theDefaultsAreWhatTheGesturesDidBefore() {
        assertEquals(GestureActions.TEMP_UP, GestureActions.defaultFor(FingerGestures.SWIPE3_UP, true));
        assertEquals(GestureActions.TEMP_DOWN, GestureActions.defaultFor(FingerGestures.SWIPE3_DOWN, true));
        assertEquals(GestureActions.FAN_UP, GestureActions.defaultFor(FingerGestures.SWIPE3_RIGHT, true));
        assertEquals(GestureActions.FAN_DOWN, GestureActions.defaultFor(FingerGestures.SWIPE3_LEFT, true));
        assertEquals(GestureActions.SWAP, GestureActions.defaultFor(FingerGestures.SWIPE4_LEFT, true));
        assertEquals(GestureActions.SWAP, GestureActions.defaultFor(FingerGestures.SWIPE4_RIGHT, true));
    }

    @Test public void theOldCarplaySwitchOffStaysOff() {
        assertEquals(GestureActions.NONE, GestureActions.defaultFor(FingerGestures.SWIPE4_LEFT, false));
        assertEquals(GestureActions.NONE, GestureActions.defaultFor(FingerGestures.SWIPE4_RIGHT, false));
    }

    @Test public void everyNewGestureStartsWithNothing() {
        int[] old = {FingerGestures.SWIPE3_UP, FingerGestures.SWIPE3_DOWN, FingerGestures.SWIPE3_LEFT,
            FingerGestures.SWIPE3_RIGHT, FingerGestures.SWIPE4_LEFT, FingerGestures.SWIPE4_RIGHT};
        for (int g = FingerGestures.FIRST; g <= FingerGestures.LAST; g++) {
            boolean wasThere = false;
            for (int o : old) wasThere |= o == g;
            if (!wasThere) assertEquals(FingerGestures.name(g), GestureActions.NONE, GestureActions.defaultFor(g, true));
        }
    }

    @Test public void theTilesLeaveOutNothingAndDoubles() {
        assertEquals(Arrays.asList(GestureActions.RECIRC, GestureActions.PURGE),
            GestureActions.slotsFor(new String[]{GestureActions.RECIRC, GestureActions.PURGE, GestureActions.NONE}, false));
        assertEquals(Arrays.asList(GestureActions.TURBO, GestureActions.RECIRC),
            GestureActions.slotsFor(new String[]{GestureActions.TURBO, GestureActions.RECIRC, GestureActions.TURBO}, false));
        assertEquals(Arrays.asList(),
            GestureActions.slotsFor(new String[]{GestureActions.NONE, GestureActions.NONE, null}, false));
    }

    // Valet Mode hides Turbo, Regen, AVAS, the dashcam and the phone everywhere.
    @Test public void valetKeepsOnlyTheClimateTiles() {
        assertEquals(Arrays.asList(GestureActions.RECIRC, GestureActions.REAR_DEFROST),
            GestureActions.slotsFor(new String[]{GestureActions.RECIRC, GestureActions.TURBO, GestureActions.REAR_DEFROST}, true));
        assertEquals(Arrays.asList(GestureActions.CLIMATE_OFF, GestureActions.PURGE),
            GestureActions.slotsFor(new String[]{GestureActions.CLIMATE_OFF, GestureActions.CARPLAY, GestureActions.PURGE}, true));
        assertEquals(Arrays.asList(),
            GestureActions.slotsFor(new String[]{GestureActions.REGEN, GestureActions.AVAS, GestureActions.DASHCAM_CLIP}, true));
    }
}
