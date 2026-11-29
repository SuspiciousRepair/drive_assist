package com.geely.drivemem.gesture;

import com.geely.drivemem.ui.ComfortCardVisibility;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Valet Mode turns every finger gesture off, and the floating panel hides
 * its Turbo / Regen / AVAS and dashcam buttons. */
public class GestureActionsValetTest {

    @Test public void gesturesRunOnlyWhenOnAndNotInValet() {
        assertTrue(GestureActions.activeFor(true, false));
        assertFalse(GestureActions.activeFor(true, true));
        assertFalse(GestureActions.activeFor(false, false));
        assertFalse(GestureActions.activeFor(false, true));
    }

    @Test public void floatingPanelQuickButtonsHideInValet() {
        assertFalse(ComfortCardVisibility.showOverlayQuickButtons(true));
        assertTrue(ComfortCardVisibility.showOverlayQuickButtons(false));
    }
}
