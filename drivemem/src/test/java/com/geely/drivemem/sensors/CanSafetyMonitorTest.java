package com.geely.drivemem.sensors;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class CanSafetyMonitorTest {

    @Test public void escHazRequiresSpeedBrakeAndCooldown() {
        CanSafetyMonitor m = new CanSafetyMonitor();
        long t = 100_000L;
        assertFalse(m.shouldTriggerEscHaz(0, 60f, 1, t));
        assertFalse(m.shouldTriggerEscHaz(1, 10f, 1, t));    // too slow
        assertFalse(m.shouldTriggerEscHaz(1, 60f, 0, t));    // brake not pressed
        assertFalse(m.shouldTriggerEscHaz(1, 60f, null, t)); // brake unknown
        assertTrue(m.shouldTriggerEscHaz(1, 60f, 1, t));     // triggers!
        assertFalse(m.shouldTriggerEscHaz(1, 60f, 1, t + 5_000L)); // within cooldown
        assertTrue(m.shouldTriggerEscHaz(1, 60f, 1, t + 11_000L)); // past cooldown
    }
}
