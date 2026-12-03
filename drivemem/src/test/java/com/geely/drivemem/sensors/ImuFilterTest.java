package com.geely.drivemem.sensors;

import org.junit.Test;

import static org.junit.Assert.*;

/** Pure-Java unit tests for ImuFilter calibration, projection, and 1 Hz summaries. */
public class ImuFilterTest {

    private static final long STEP_NS = 62_500_000L; // 16 Hz (matches SX11SensorManager)

    @Test public void restCalibrationMatchesIhu629gAndIsolatesVerticalBumps() {
        ImuFilter f = new ImuFilter();
        long t = 1_000_000_000L;
        // Real stationary readings from the IHU629G head unit (~13.7 deg tilt).
        float gx = 0.10f, gy = -9.45f, gz = -2.31f;
        float gNorm = (float) Math.sqrt(gx * gx + gy * gy + gz * gz);
        float ux = gx / gNorm, uy = gy / gNorm, uz = gz / gNorm;

        for (int i = 0; i < 30; i++) {
            f.onAccel(gx, gy, gz, t, 0f);
            t += STEP_NS;
        }
        assertTrue("Z axis should calibrate after quiet rest samples", f.isCalibratedZ());
        assertFalse("XY axis should not calibrate at rest", f.isCalibratedXy());
        assertEquals(0f, f.az(), 0.05f);

        // Apply a pure +3.0 m/s^2 upward bump along the calibrated up vector.
        f.drainWindow();
        f.onAccel(gx + 3.0f * ux, gy + 3.0f * uy, gz + 3.0f * uz, t, 40f);
        assertEquals(2.85f, f.az(), 0.25f);
        assertEquals(0f, f.ax(), 0.15f);
        assertEquals(0f, f.ay(), 0.15f);
    }

    @Test public void forwardAxisAutoCalibratesOnArbitraryMountedRotation() {
        ImuFilter f = new ImuFilter();
        long t = 1_000_000_000L;

        // Invent a rotated head unit in the MTK HAL (g - a) frame:
        // rest grav (up)  = (0, 0, -1)
        // launch (fwd)    = (cos 35, sin 35, 0)
        // right turn (+y) = up x fwd = (sin 35, -cos 35, 0)
        float cos = (float) Math.cos(Math.toRadians(35.0));
        float sin = (float) Math.sin(Math.toRadians(35.0));
        float gx = 0f, gy = 0f, gz = -ImuFilter.G;

        // 1. Stationary calibration for Z_up.
        for (int i = 0; i < 25; i++) {
            f.onAccel(gx, gy, gz, t, 0f);
            t += STEP_NS;
        }
        assertTrue(f.isCalibratedZ());

        // 2. A turning launch (strong lateral G mixed in) must NOT skew calibration.
        float speedKmh = 15f;
        float aFwd = 1.5f;
        float aTurn = 3.0f;
        for (int i = 0; i < 32; i++) {
            speedKmh += aFwd * (STEP_NS * 1e-9f) * 3.6f;
            f.onSpeedKmh(speedKmh, t);
            f.onAccel(gx + aFwd * cos + aTurn * sin, gy + aFwd * sin - aTurn * cos, gz, t, speedKmh);
            t += STEP_NS;
        }
        assertFalse("Turning launch should be rejected by straight-line gate", f.isCalibratedXy());

        // Let the moving gravity IIR recover after the sustained turn before testing straight launch.
        for (int i = 0; i < 320; i++) {
            f.onAccel(gx, gy, gz, t, speedKmh);
            t += STEP_NS;
        }

        // 3. Straight-line acceleration at +2.5 m/s^2 for 6 seconds locks fwd cleanly.
        aFwd = 2.5f;
        for (int i = 0; i < 96; i++) {
            speedKmh += aFwd * (STEP_NS * 1e-9f) * 3.6f;
            f.onSpeedKmh(speedKmh, t);
            f.onAccel(gx + aFwd * cos, gy + aFwd * sin, gz, t, speedKmh);
            t += STEP_NS;
        }
        assertTrue("Forward/lateral axes should calibrate from straight-line accel", f.isCalibratedXy());

        // 4. Let gravity IIR settle at constant speed (~25 s), then test pure right turn.
        for (int i = 0; i < 400; i++) {
            f.onAccel(gx, gy, gz, t, 50f);
            t += STEP_NS;
        }
        float aRight = 2.0f;
        f.onAccel(gx + aRight * sin, gy - aRight * cos, gz, t, 50f);
        assertEquals("Right turn should project onto +ay", aRight, f.ay(), 0.25f);
        assertEquals("Right turn should not bleed into ax", 0f, f.ax(), 0.25f);
        assertEquals("Right turn should not bleed into az", 0f, f.az(), 0.15f);
    }

    @Test public void ihu629gDefaultPriorMatchesRealDriveTurnSigns() {
        ImuFilter f = new ImuFilter();
        long t = 1_000_000_000L;
        float gx = -0.08f, gy = -9.60f, gz = -1.60f;
        for (int i = 0; i < 25; i++) {
            f.onAccel(gx, gy, gz, t, 0f);
            t += STEP_NS;
        }
        // Observed on real drive: left turn pushes rawX positive (+2.2), right turn negative (-2.2).
        f.onAccel(gx - 2.2f, gy, gz, t, 25f);
        assertTrue("Right turn (-rawX) must produce positive ay", f.ay() > 1.8f);
        t += STEP_NS;
        f.onAccel(gx + 2.2f, gy, gz, t, 25f);
        assertTrue("Left turn (+rawX) must produce negative ay", f.ay() < -1.8f);
    }

    @Test public void windowSummaryTracksRmsPeaksAndJerk() {
        ImuFilter f = new ImuFilter();
        long t = 1_000_000_000L;
        float gx = 0f, gy = 0f, gz = ImuFilter.G;
        for (int i = 0; i < 20; i++) {
            f.onAccel(gx, gy, gz, t, 0f);
            t += STEP_NS;
        }
        f.drainWindow();

        // Feed 16 samples (~1 s): one upward bump and one lateral sway.
        for (int i = 0; i < 16; i++) {
            float dz = (i == 5) ? 4.0f : 0f;
            float dx = (i == 10) ? 2.5f : 0f;
            f.onAccel(gx + dx, gy, gz + dz, t, 45f);
            t += STEP_NS;
        }
        ImuFilter.Summary s = f.drainWindow();
        assertNotNull(s);
        assertEquals(16, s.count);
        assertTrue(s.calZ);
        assertTrue("Peak Z should capture the 4 m/s^2 bump", s.peakZ > 3.5f);
        assertTrue("RMS Z should be non-zero", s.rmsZ > 0.8f);
        assertTrue("Jerk RMS should reflect the lateral impulse", s.jerkRms > 5f);
        assertNull("Second drain without new samples should return null", f.drainWindow());
    }

    @Test public void basisRoundTripsThroughSerialization() {
        ImuFilter f1 = new ImuFilter();
        long t = 1_000_000_000L;
        for (int i = 0; i < 25; i++) {
            f1.onAccel(0.10f, -9.45f, -2.31f, t, 0f);
            t += STEP_NS;
        }
        String saved = f1.serializeBasis();

        ImuFilter f2 = new ImuFilter();
        assertTrue(f2.restoreBasis(saved));
        assertTrue(f2.isCalibratedZ());
        assertFalse(f2.isCalibratedXy());
        assertEquals(saved, f2.serializeBasis());
    }

    @Test public void joltDetectorGatesBySpeedCalibrationAndThresholds() {
        // Normal 0.4 g bump -> does not trigger jolt
        ImuFilter.Summary mild = new ImuFilter.Summary(16, true, true, 1.0f, 4.0f, 0f, 2.0f, 0f, 1.5f, 3f, 0f, -9.8f, 0f);
        assertFalse(ImuHub.shouldTriggerJolt(mild, 40f));

        // Sharp 0.95 g vertical pothole at 40 km/h -> triggers jolt
        ImuFilter.Summary pothole = new ImuFilter.Summary(16, true, true, 2.5f, 9.3f, 0f, 1.0f, 0f, 0.5f, 8f, 0f, -9.8f, 0f);
        assertTrue(ImuHub.shouldTriggerJolt(pothole, 40f));
        // Same spike while parked / crawling (< 10 km/h) -> ignored (door slam protection)
        assertFalse(ImuHub.shouldTriggerJolt(pothole, 0f));
        assertFalse(ImuHub.shouldTriggerJolt(pothole, 5f));

        // Uncalibrated Z -> ignored
        ImuFilter.Summary uncal = new ImuFilter.Summary(16, false, false, 2.5f, 12.0f, 0f, 0f, 0f, 0f, 8f, 0f, -9.8f, 0f);
        assertFalse(ImuHub.shouldTriggerJolt(uncal, 40f));

        // Sharp 0.85 g horizontal shock (hard curb / panic brake) -> triggers jolt
        ImuFilter.Summary curb = new ImuFilter.Summary(16, true, true, 1.0f, 2.0f, -2f, -8.3f, 0f, 1.0f, 9f, 0f, -9.8f, 0f);
        assertTrue(ImuHub.shouldTriggerJolt(curb, 30f));

        // Configurable sensitivity presets: off, low (1.1 g), medium (0.85 g), high (0.65 g)
        assertFalse(ImuHub.shouldTriggerJolt(pothole, 40f, ImuHub.JOLT_OFF));
        assertFalse(ImuHub.shouldTriggerJolt(pothole, 40f, ImuHub.JOLT_LOW));   // 0.95g < 1.1g
        assertTrue(ImuHub.shouldTriggerJolt(pothole, 40f, ImuHub.JOLT_MEDIUM)); // 0.95g >= 0.85g
        ImuFilter.Summary moderate = new ImuFilter.Summary(16, true, true, 1.5f, 7.0f, 0f, 1.0f, 0f, 0.5f, 5f, 0f, -9.8f, 0f);
        assertFalse(ImuHub.shouldTriggerJolt(moderate, 40f, ImuHub.JOLT_MEDIUM)); // 0.71g < 0.85g
        assertTrue(ImuHub.shouldTriggerJolt(moderate, 40f, ImuHub.JOLT_HIGH));    // 0.71g >= 0.65g
    }

    @Test public void joltFeedbackSuggestsLowerSensitivityWhenBumpsDismissed() {
        java.util.List<JoltFeedback.Sample> samples = java.util.Arrays.asList(
            new JoltFeedback.Sample(1_000L, false, ImuHub.JOLT_MEDIUM, 40f, 0.92f, 12f, 0.25f, 0.1f, 0.1f),
            new JoltFeedback.Sample(2_000L, false, ImuHub.JOLT_MEDIUM, 35f, 1.02f, 14f, 0.30f, 0.1f, 0.1f)
        );
        JoltFeedback.Stats st = JoltFeedback.summarize(samples, ImuHub.JOLT_MEDIUM);
        assertEquals(0, st.loggedCount);
        assertEquals(2, st.dismissedCount);
        assertEquals(1.02f, st.maxDismissedG, 0.001f);
        assertEquals(ImuHub.JOLT_LOW, st.suggestedSensitivity);

        // If a real incident was logged at 0.95 g, don't suggest raising floor to 1.10 g
        java.util.List<JoltFeedback.Sample> withReal = new java.util.ArrayList<>(samples);
        withReal.add(new JoltFeedback.Sample(3_000L, true, ImuHub.JOLT_MEDIUM, 45f, 0.95f, 22f, 0.20f, 0.1f, 0.1f));
        JoltFeedback.Stats stReal = JoltFeedback.summarize(withReal, ImuHub.JOLT_MEDIUM);
        assertEquals(1, stReal.loggedCount);
        assertNull(stReal.suggestedSensitivity);
    }

    @Test public void impactDirectionClassifiesAxesAndBump() {
        float g = ImuFilter.G;
        // Vertical dominant -> bump
        assertEquals("bump", ImuFilter.classifyImpactDirection(
            new ImuFilter.Summary(10, true, true, 0.3f, 1.1f * g, 0f, -0.2f * g, 0f, 0.1f * g, 0f, 0f, 0f, 0f, 0f, -0.2f * g, 0.1f * g, 1.1f * g)));
        // Uncalibrated horizontal -> bump
        assertEquals("bump", ImuFilter.classifyImpactDirection(
            new ImuFilter.Summary(10, true, false, 0.1f, 0.1f * g, 0f, -0.9f * g, 0f, 0f, 0f, 0f, 0f, 0f, 0f, -0.9f * g, 0f, 0.1f * g)));
        // -ax dominant -> front impact
        assertEquals("front", ImuFilter.classifyImpactDirection(
            new ImuFilter.Summary(10, true, true, 0.1f, 0.2f * g, -0.3f * g, -0.95f * g, 0f, 0.1f * g, 0f, 0f, 0f, 0f, 0f, -0.95f * g, 0.1f * g, 0.2f * g)));
        // +ax dominant -> rear impact
        assertEquals("rear", ImuFilter.classifyImpactDirection(
            new ImuFilter.Summary(10, true, true, 0.1f, 0.2f * g, 0.3f * g, 0.9f * g, 0f, 0.1f * g, 0f, 0f, 0f, 0f, 0f, 0.9f * g, 0.1f * g, 0.2f * g)));
        // +ay dominant -> struck from left (pushed right)
        assertEquals("left", ImuFilter.classifyImpactDirection(
            new ImuFilter.Summary(10, true, true, 0.1f, 0.2f * g, 0f, 0.1f * g, 0.3f * g, 0.9f * g, 0f, 0f, 0f, 0f, 0f, 0.1f * g, 0.9f * g, 0.2f * g)));
        // -ay dominant -> struck from right (pushed left)
        assertEquals("right", ImuFilter.classifyImpactDirection(
            new ImuFilter.Summary(10, true, true, 0.1f, 0.2f * g, 0f, 0.1f * g, -0.3f * g, -0.9f * g, 0f, 0f, 0f, 0f, 0f, 0.1f * g, -0.9f * g, 0.2f * g)));
    }

    @Test public void emergencyBrakeRequiresSpeedBrakeAndDecel() {
        float g = ImuFilter.G;
        ImuFilter.Summary panic = new ImuFilter.Summary(16, true, true,
            0.1f, 0.2f * g, -0.48f * g, -0.62f * g, 0f, 0.05f * g, 0f, 0f, 0f, 0f, 0f);
        ImuFilter.Summary normal = new ImuFilter.Summary(16, true, true,
            0.1f, 0.1f * g, -0.25f * g, -0.36f * g, 0f, 0.05f * g, 0f, 0f, 0f, 0f, 0f);
        ImuFilter.Summary uncal = new ImuFilter.Summary(16, true, false,
            0.1f, 0.2f * g, -0.48f * g, -0.62f * g, 0f, 0.05f * g, 0f, 0f, 0f, 0f, 0f);

        assertTrue(ImuHub.shouldTriggerEmergencyBrake(panic, 50f, 1));
        assertFalse(ImuHub.shouldTriggerEmergencyBrake(panic, 50f, 0));    // brake pedal not pressed
        assertFalse(ImuHub.shouldTriggerEmergencyBrake(panic, 10f, 1));    // below min speed
        assertFalse(ImuHub.shouldTriggerEmergencyBrake(normal, 50f, 1));   // normal brake
        assertFalse(ImuHub.shouldTriggerEmergencyBrake(uncal, 50f, 1));    // horizontal uncalibrated
    }

    @Test public void hardBrakeWithThePedalIsNotAnImpact() {
        float g = ImuFilter.G;
        // 0.85 g backward, held (mean 0.6 g), pedal pressed, little else.
        ImuFilter.Summary brake = new ImuFilter.Summary(16, true, true,
            0.1f, 0.2f * g, -0.6f * g, -0.85f * g, 0f, 0.1f * g, 0f, 0f, 0f, 0f, 0f);
        assertTrue(ImuHub.shouldTriggerJolt(brake, 50f, ImuHub.JOLT_MEDIUM));          // the old answer
        assertFalse(ImuHub.shouldTriggerJolt(brake, 50f, ImuHub.JOLT_MEDIUM, 1));
        assertFalse(ImuHub.shouldTriggerJolt(brake, 50f, ImuHub.JOLT_HIGH, 1));
        // The same second is still an emergency brake for the dashcam.
        assertTrue(ImuHub.shouldTriggerEmergencyBrake(brake, 50f, 1));

        // Same push, pedal not pressed or not known: stays an impact.
        assertTrue(ImuHub.shouldTriggerJolt(brake, 50f, ImuHub.JOLT_MEDIUM, 0));
        assertTrue(ImuHub.shouldTriggerJolt(brake, 50f, ImuHub.JOLT_MEDIUM, null));
    }

    /** The owner's hard stop of 2026-12-02 10:06:33 (42 km/h, wet road),
     * numbers from imu-summary.tsv in m/s2. The braking started in the
     * middle of the first second, so that second alone looked like a hit. */
    @Test public void brakingThatStartsMidSecondIsNotAnImpact() {
        ImuFilter.Summary first = new ImuFilter.Summary(16, true, true,
            1.666f, -4.304f, -4.374f, -9.726f, -0.409f, -6.118f, 58.772f, 0f, 0f, 0f, 0f);
        ImuFilter.Summary second = new ImuFilter.Summary(16, true, true,
            1.172f, 2.711f, -6.020f, -8.301f, -0.193f, -2.777f, 43.572f, 0f, 0f, 0f, 0f);
        String m = ImuHub.JOLT_MEDIUM;
        // Alone, the first second is a jolt (this is what the car recorded).
        assertTrue(ImuHub.shouldTriggerJolt(first, 31.3f, m, 1));
        // Now it is held, and the second second (braking goes on) drops it.
        assertEquals(ImuHub.HOLD_NOW, ImuHub.joltDecision(false, first, 31.3f, m, 1));
        assertEquals(0, ImuHub.joltDecision(true, second, 10.2f, m, 1));
        // The dashcam still gets its emergency brake in the first second.
        assertTrue(ImuHub.shouldTriggerEmergencyBrake(first, 31.3f, 1));
    }

    @Test public void aHeldSecondWithNoBrakingAfterIsAnImpact() {
        float g = ImuFilter.G;
        ImuFilter.Summary hit = new ImuFilter.Summary(16, true, true,
            0.1f, 0.2f * g, -0.25f * g, -0.9f * g, 0f, 0.1f * g, 0f, 0f, 0f, 0f, 0f);
        ImuFilter.Summary still = new ImuFilter.Summary(16, true, true,
            0.02f, 0.05f * g, -0.02f * g, -0.05f * g, 0f, 0.03f * g, 0f, 0f, 0f, 0f, 0f);
        ImuFilter.Summary pothole = new ImuFilter.Summary(16, true, true,
            0.3f, 0.95f * g, 0f, 0.1f * g, 0f, 0.1f * g, 0f, 0f, 0f, 0f, 0f);
        String m = ImuHub.JOLT_MEDIUM;
        assertEquals(ImuHub.HOLD_NOW, ImuHub.joltDecision(false, hit, 50f, m, 1));
        // The car stands still after it, pedal pressed: it was a hit, recorded late.
        assertEquals(ImuHub.FIRE_HELD, ImuHub.joltDecision(true, still, 0f, m, 1));
        // Pedal let go in the next second: also a hit.
        assertEquals(ImuHub.FIRE_HELD, ImuHub.joltDecision(true, still, 20f, m, 0));
        // A jolt by itself in the next second: one record, not two.
        assertEquals(ImuHub.FIRE_NOW, ImuHub.joltDecision(true, pothole, 40f, m, 1));
        // No pedal: never held, recorded at once.
        assertEquals(ImuHub.FIRE_NOW, ImuHub.joltDecision(false, hit, 50f, m, 0));
        // A side push with the braking: recorded at once.
        ImuFilter.Summary side = new ImuFilter.Summary(16, true, true,
            0.1f, 0.2f * g, -0.25f * g, -0.9f * g, 0.2f * g, 0.8f * g, 0f, 0f, 0f, 0f, 0f);
        assertEquals(ImuHub.FIRE_NOW, ImuHub.joltDecision(false, side, 50f, m, 1));
    }

    @Test public void aHitWhileBrakingIsStillAnImpact() {
        float g = ImuFilter.G;
        // More than the tyres can give.
        ImuFilter.Summary overGrip = new ImuFilter.Summary(16, true, true,
            0.1f, 0.2f * g, -0.8f * g, -1.4f * g, 0f, 0.1f * g, 0f, 0f, 0f, 0f, 0f);
        assertTrue(ImuHub.shouldTriggerJolt(overGrip, 50f, ImuHub.JOLT_MEDIUM, 1));

        // One short spike on top of light braking: the mean stays low.
        ImuFilter.Summary spike = new ImuFilter.Summary(16, true, true,
            0.1f, 0.2f * g, -0.25f * g, -0.9f * g, 0f, 0.1f * g, 0f, 0f, 0f, 0f, 0f);
        assertTrue(ImuHub.shouldTriggerJolt(spike, 50f, ImuHub.JOLT_MEDIUM, 1));

        // A side push at the same time.
        ImuFilter.Summary side = new ImuFilter.Summary(16, true, true,
            0.1f, 0.2f * g, -0.6f * g, -0.85f * g, 0.2f * g, 0.8f * g, 0f, 0f, 0f, 0f, 0f);
        assertTrue(ImuHub.shouldTriggerJolt(side, 50f, ImuHub.JOLT_MEDIUM, 1));

        // An up/down hit at the same time.
        ImuFilter.Summary up = new ImuFilter.Summary(16, true, true,
            0.3f, 0.95f * g, -0.6f * g, -0.85f * g, 0f, 0.1f * g, 0f, 0f, 0f, 0f, 0f);
        assertTrue(ImuHub.shouldTriggerJolt(up, 50f, ImuHub.JOLT_MEDIUM, 1));

        // A push from behind (forward) with the pedal pressed.
        ImuFilter.Summary rear = new ImuFilter.Summary(16, true, true,
            0.1f, 0.2f * g, 0.5f * g, 0.9f * g, 0f, 0.1f * g, 0f, 0f, 0f, 0f, 0f);
        assertTrue(ImuHub.shouldTriggerJolt(rear, 50f, ImuHub.JOLT_MEDIUM, 1));

        // Forward axis not calibrated: the direction is not known, stays a jolt.
        ImuFilter.Summary uncal = new ImuFilter.Summary(16, true, false,
            0.1f, 0.2f * g, -0.6f * g, -0.85f * g, 0f, 0.1f * g, 0f, 0f, 0f, 0f, 0f);
        assertTrue(ImuHub.shouldTriggerJolt(uncal, 50f, ImuHub.JOLT_MEDIUM, 1));
    }

    @Test public void cueSaysCruiseOnlyWhenOn() {
        for (int on = 3; on <= 7; on++) assertEquals(" CRUISE ON", ImuHub.cruiseCue(on));
        assertEquals("", ImuHub.cruiseCue(0));   // off
        assertEquals("", ImuHub.cruiseCue(1));   // armed
        assertEquals("", ImuHub.cruiseCue(2));   // armed, car stopped
        assertEquals("", ImuHub.cruiseCue(8));
        assertEquals("", ImuHub.cruiseCue(null));
    }

    @Test public void brakingStillRisingInTheSecondSecondIsNotAnImpact() {
        float g = ImuFilter.G;
        String m = ImuHub.JOLT_MEDIUM;
        ImuFilter.Summary first = new ImuFilter.Summary(16, true, true,
            0.1f, 0.2f * g, -0.25f * g, -0.8f * g, 0f, 0.1f * g, 0f, 0f, 0f, 0f, 0f);
        // Mean 0.40 g under half of its 0.9 g peak: a jolt by itself.
        ImuFilter.Summary rising = new ImuFilter.Summary(16, true, true,
            0.1f, 0.2f * g, -0.40f * g, -0.9f * g, 0f, 0.1f * g, 0f, 0f, 0f, 0f, 0f);
        ImuFilter.Summary easing = new ImuFilter.Summary(16, true, true,
            0.1f, 0.2f * g, -0.20f * g, -0.3f * g, 0f, 0.1f * g, 0f, 0f, 0f, 0f, 0f);
        assertEquals(ImuHub.HOLD_NOW, ImuHub.joltDecision(false, first, 60f, m, 1));
        // The braking goes on: the held second is dropped and nothing is held.
        assertEquals(0, ImuHub.joltDecision(true, rising, 50f, m, 1));
        assertEquals(0, ImuHub.joltDecision(false, easing, 40f, m, 1));
    }

    @Test public void sensitivityOffRecordsNothingAHeldOneNeither() {
        float g = ImuFilter.G;
        ImuFilter.Summary still = new ImuFilter.Summary(16, true, true,
            0.02f, 0.05f * g, -0.02f * g, -0.05f * g, 0f, 0.03f * g, 0f, 0f, 0f, 0f, 0f);
        assertEquals(0, ImuHub.joltDecision(true, still, 0f, ImuHub.JOLT_OFF, 1));
    }
}
