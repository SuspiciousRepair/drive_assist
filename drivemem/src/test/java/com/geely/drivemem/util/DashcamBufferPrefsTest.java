package com.geely.drivemem.util;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** The clip window presets (6, 10, 30 s) must match modehelper's RecordPolicy. */
public class DashcamBufferPrefsTest {

    @Test public void roundsDownToAPreset() {
        assertEquals(6, Prefs.normalizeDashcamBufferSec(0));
        assertEquals(6, Prefs.normalizeDashcamBufferSec(6));
        assertEquals(6, Prefs.normalizeDashcamBufferSec(9));
        assertEquals(10, Prefs.normalizeDashcamBufferSec(10));
        assertEquals(10, Prefs.normalizeDashcamBufferSec(29));
        assertEquals(30, Prefs.normalizeDashcamBufferSec(30));
        assertEquals(30, Prefs.normalizeDashcamBufferSec(120));
    }

    @Test public void presetsAreSixTenThirty() {
        assertEquals(3, Prefs.DASHCAM_BUFFER_PRESETS_S.length);
        assertEquals(6, Prefs.DASHCAM_BUFFER_PRESETS_S[0]);
        assertEquals(10, Prefs.DASHCAM_BUFFER_PRESETS_S[1]);
        assertEquals(30, Prefs.DASHCAM_BUFFER_PRESETS_S[2]);
    }
}
