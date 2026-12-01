package com.geely.drivemem.car;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/** What the hub takes from a light message. */
public class CameraLightTest {
    @Test public void onlyModeHelperIsHeard() {
        assertEquals(Integer.valueOf(64), CameraLight.clean("com.geely.modehelper", 64));
        assertNull(CameraLight.clean("com.other.app", 64));
        assertNull(CameraLight.clean(null, 64));
    }

    @Test public void aLevelOffTheScaleIsDropped() {
        assertNull(CameraLight.clean("com.geely.modehelper", -1));
        assertNull(CameraLight.clean("com.geely.modehelper", 256));
        assertEquals(Integer.valueOf(0), CameraLight.clean("com.geely.modehelper", 0));
        assertEquals(Integer.valueOf(255), CameraLight.clean("com.geely.modehelper", 255));
    }

    @Test public void theHubGetsStepsOfFour() {
        assertEquals(64, CameraLight.step(63));
        assertEquals(64, CameraLight.step(65));
        assertEquals(68, CameraLight.step(66));
        assertEquals(0, CameraLight.step(1));
        assertEquals(255, CameraLight.step(255));
    }
}
