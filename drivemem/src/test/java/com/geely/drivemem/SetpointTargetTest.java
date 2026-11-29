package com.geely.drivemem;

import com.geely.drivemem.car.CarAccess;

import org.junit.Test;
import static org.junit.Assert.*;

// The car keeps only whole degrees: it cuts 24.5 down to 24 (car test
// 2026-11-29). A +0.5 swipe did nothing, and a -0.5 swipe went down 1.
public class SetpointTargetTest {
    @Test public void oneStepIsOneWholeDegree() {
        assertEquals(25f, CarAccess.setpointTarget(24f, +1f), 0f);
        assertEquals(23f, CarAccess.setpointTarget(24f, -1f), 0f);
    }

    @Test public void neverAHalfDegree() {
        assertEquals(25f, CarAccess.setpointTarget(24.5f, 0f), 0f);
        assertEquals(24f, CarAccess.setpointTarget(22f, +2.4f), 0f);
        float t = CarAccess.setpointTarget(21f, +0.6f);
        assertEquals(t, Math.round(t), 0f);
    }

    @Test public void staysInsideTheCarsRange() {
        assertEquals(32f, CarAccess.setpointTarget(32f, +1f), 0f);
        assertEquals(17f, CarAccess.setpointTarget(17f, -1f), 0f);
        assertEquals(17f, CarAccess.setpointTarget(24f, 17f - 24f), 0f);   // Diagnostics' "go to minimum"
    }
}
