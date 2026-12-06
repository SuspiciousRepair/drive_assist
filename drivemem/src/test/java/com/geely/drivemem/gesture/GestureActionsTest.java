package com.geely.drivemem.gesture;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** What a gesture does before the owner picks, and which tiles the Climate
 * card shows for the picked buttons. */
public class GestureActionsTest {

    // Nothing changes for an owner who never opens Config > Gestures.
    @Test public void theDefaultsAreWhatTheSwipesDidBefore() {
        assertEquals(GestureActions.TEMP, GestureActions.defaultAxis(3, false, false, true));
        assertEquals(GestureActions.FAN, GestureActions.defaultAxis(3, true, false, true));
        assertEquals(GestureActions.SWAP, GestureActions.defaultAxis(4, true, false, true));
    }

    // The old "Comfort ruler" choice: the ruler up / down, no fan.
    @Test public void theOldRulerChoiceStays() {
        assertEquals(GestureActions.RULER, GestureActions.defaultAxis(3, false, true, true));
        assertEquals(GestureActions.NONE, GestureActions.defaultAxis(3, true, true, true));
    }

    @Test public void theOldCarplaySwitchOffStaysOff() {
        assertEquals(GestureActions.NONE, GestureActions.defaultAxis(4, true, false, false));
    }

    @Test public void everyNewAxisStartsWithNothing() {
        assertEquals(GestureActions.NONE, GestureActions.defaultAxis(4, false, false, true));
        assertEquals(GestureActions.NONE, GestureActions.defaultAxis(5, false, false, true));
        assertEquals(GestureActions.NONE, GestureActions.defaultAxis(5, true, false, true));
    }

    // Up and right are "more", down and left are "less", for every finger count.
    @Test public void aSwipeKnowsItsAxisAndItsWay() {
        for (int f = 3; f <= 5; f++) {
            int up = FingerGestures.swipe(f, 0), down = FingerGestures.swipe(f, 1);
            int left = FingerGestures.swipe(f, 2), right = FingerGestures.swipe(f, 3);
            for (int g : new int[]{up, down, left, right}) {
                assertTrue(GestureActions.isSwipe(g));
                assertEquals(f, GestureActions.fingersOf(g));
            }
            assertFalse(GestureActions.horizontal(up));
            assertFalse(GestureActions.horizontal(down));
            assertTrue(GestureActions.horizontal(left));
            assertTrue(GestureActions.horizontal(right));
            assertEquals(+1, GestureActions.stepOf(up));
            assertEquals(-1, GestureActions.stepOf(down));
            assertEquals(-1, GestureActions.stepOf(left));
            assertEquals(+1, GestureActions.stepOf(right));
        }
        assertFalse(GestureActions.isSwipe(FingerGestures.TAP3));
        assertFalse(GestureActions.isSwipe(FingerGestures.PINCH_IN));
    }

    @Test public void aHomeAssistantActionHasANumber() {
        assertEquals(1, GestureActions.haSlot("ha1"));
        assertEquals(4, GestureActions.haSlot("ha4"));
        assertEquals(0, GestureActions.haSlot("ha5"));
        assertEquals(0, GestureActions.haSlot("ha0"));
        assertEquals(0, GestureActions.haSlot(GestureActions.HOME));
        assertEquals(0, GestureActions.haSlot(null));
    }

    // A press says the number; a swipe also says its way.
    @Test public void theMessageSaysTheNumberAndTheWay() {
        assertEquals("2", com.geely.drivemem.state.HaAction.payload(2, 0));
        assertEquals("2_up", com.geely.drivemem.state.HaAction.payload(2, +1));
        assertEquals("2_down", com.geely.drivemem.state.HaAction.payload(2, -1));
    }

    // A valet does not get the house.
    @Test public void valetHidesTheHomeAssistantTiles() {
        assertEquals(Arrays.asList(GestureActions.RECIRC),
            GestureActions.slotsFor(new String[]{"ha1", GestureActions.RECIRC, "ha2"}, true));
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

    /** icon() falls to the "climate off" X for an id it does not know: a new
     * button action with no icon of its own would show that X. */
    // The Darkest mode gesture: the Dashboard's own dim only there, and only
    // while the window over every app is not the one in use. Never both.
    @Test public void theDarkestGestureUsesOneDimOnly() {
        assertTrue(GestureActions.darkestOnDashboard(true, false));
        assertFalse(GestureActions.darkestOnDashboard(true, true));
        assertFalse(GestureActions.darkestOnDashboard(false, false));
        assertFalse(GestureActions.darkestOnDashboard(false, true));
    }

    @Test public void everyButtonActionHasItsOwnIcon() {
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        for (String a : GestureActions.BUTTONS) {
            if (GestureActions.NONE.equals(a) || GestureActions.haSlot(a) > 0) continue;
            assertTrue("two button actions share the icon of " + a, seen.add(GestureActions.icon(a)));
        }
    }
}
