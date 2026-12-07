package com.geely.drivemem.sensors;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Unit tests for the on-device EventLearner (k-NN + prototypes + safety guardrails)
 * and JoltFeedback v1/v2 TSV serialization. */
public class EventLearnerTest {

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    private static SensorEvent.Features brakeFeat(float peakXG, float speed) {
        return new SensorEvent.Features(
            0.18f, peakXG, 0.08f, peakXG * 0.65f, 0.03f, 0.08f,
            6.0f, 2.0f, 7, 1, -4.5f, -12f, speed);
    }

    private static SensorEvent.Features speedBumpFeat(float peakZG, float speed) {
        return new SensorEvent.Features(
            peakZG, -0.10f, 0.08f, -0.04f, 0.02f, 0.28f,
            2.5f, 7.5f, 5, 0, -0.2f, 4f, speed);
    }

    private static SensorEvent.Features potholeFeat(float peakZG, float speed) {
        return new SensorEvent.Features(
            peakZG, -0.15f, 0.22f, -0.03f, 0.05f, 0.35f,
            5.0f, 22.0f, 2, 0, 0.0f, 12f, speed);
    }

    private static SensorEvent.Features curbFeat(float peakYG, float speed) {
        return new SensorEvent.Features(
            0.55f, -0.20f, peakYG, -0.05f, 0.12f, 0.22f,
            4.0f, 14.0f, 2, 0, -0.3f, 5f, speed);
    }

    @Test public void learnerStaysInactiveBelowMinSamplesAndActivatesAtThreshold() {
        List<EventLearner.Example> exs = new ArrayList<>();
        for (int i = 0; i < EventLearner.MIN_SAMPLES_TO_ACTIVATE - 1; i++) {
            exs.add(new EventLearner.Example(brakeFeat(-0.80f, 45f), SensorEvent.UserLabel.HARD_BRAKE, i * 1000L));
        }
        EventLearner warming = EventLearner.train(exs);
        assertFalse(warming.isActive());
        assertNull(warming.classify(brakeFeat(-0.82f, 46f)));

        exs.add(new EventLearner.Example(brakeFeat(-0.85f, 48f), SensorEvent.UserLabel.HARD_BRAKE, 9000L));
        EventLearner active = EventLearner.train(exs);
        assertTrue(active.isActive());
        EventLearner.Prediction p = active.classify(brakeFeat(-0.82f, 46f));
        assertNotNull(p);
        assertEquals(SensorEvent.UserLabel.HARD_BRAKE, p.userLabel);
        assertEquals(SensorEvent.PredictedLabel.HARD_BRAKE, p.predictedLabel);
        assertTrue(p.confidence >= EventLearner.MIN_CONFIDENCE);
        assertTrue(p.usedLearner);
        assertFalse(p.guardrailEnforced);
    }

    @Test public void learnerSeparatesSpeedBumpsPotholesCurbsAndHardBrakes() {
        List<EventLearner.Example> exs = new ArrayList<>();
        long t = 1_000L;
        for (int i = 0; i < 4; i++) {
            exs.add(new EventLearner.Example(brakeFeat(-0.78f - i * 0.03f, 45f + i * 2f),
                SensorEvent.UserLabel.HARD_BRAKE, t += 1000));
            exs.add(new EventLearner.Example(speedBumpFeat(0.86f + i * 0.03f, 20f + i * 2f),
                SensorEvent.UserLabel.SPEED_BUMP, t += 1000));
            exs.add(new EventLearner.Example(potholeFeat(1.05f + i * 0.04f, 55f + i * 3f),
                SensorEvent.UserLabel.POTHOLE_BUMP, t += 1000));
            exs.add(new EventLearner.Example(curbFeat(0.88f + i * 0.03f, 18f + i * 2f),
                SensorEvent.UserLabel.CURB_SCRAPE, t += 1000));
        }
        EventLearner learner = EventLearner.train(exs);
        assertTrue(learner.isActive());
        assertEquals(16, learner.sampleCount());
        assertEquals(4, learner.prototypes().size());

        EventLearner.Prediction sb = learner.classify(speedBumpFeat(0.90f, 22f));
        assertNotNull(sb);
        assertEquals(SensorEvent.UserLabel.SPEED_BUMP, sb.userLabel);
        assertEquals(SensorEvent.PredictedLabel.SPEED_BUMP, sb.predictedLabel);

        EventLearner.Prediction ph = learner.classify(potholeFeat(1.10f, 60f));
        assertNotNull(ph);
        assertEquals(SensorEvent.UserLabel.POTHOLE_BUMP, ph.userLabel);
        assertEquals(SensorEvent.PredictedLabel.SHARP_BUMP, ph.predictedLabel);

        EventLearner.Prediction cb = learner.classify(curbFeat(0.92f, 20f));
        assertNotNull(cb);
        assertEquals(SensorEvent.UserLabel.CURB_SCRAPE, cb.userLabel);
        assertEquals(SensorEvent.PredictedLabel.CURB_SCRAPE, cb.predictedLabel);

        EventLearner.Prediction hb = learner.classify(brakeFeat(-0.84f, 48f));
        assertNotNull(hb);
        assertEquals(SensorEvent.UserLabel.HARD_BRAKE, hb.userLabel);
    }

    @Test public void learnerAbstainsOnOutOfDistributionEventAndFallsBackToPhysics() {
        List<EventLearner.Example> exs = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            exs.add(new EventLearner.Example(speedBumpFeat(0.85f, 20f),
                SensorEvent.UserLabel.SPEED_BUMP, i * 1000L));
        }
        EventLearner learner = EventLearner.train(exs);
        // Novel highway rear-end jolt far from 20 km/h speed bumps.
        SensorEvent.Features novel = new SensorEvent.Features(
            0.15f, 1.05f, 0.45f, 0.35f, 0.10f, 0.12f,
            14.0f, 4.0f, 2, 0, 3.2f, 25f, 95f);
        assertNull("Out-of-distribution event must abstain", learner.classify(novel));
        EventLearner.Prediction resolved = learner.resolveWithBaseline(
            novel, SensorEvent.PredictedLabel.SUDDEN_JOLT);
        assertEquals(SensorEvent.PredictedLabel.SUDDEN_JOLT, resolved.predictedLabel);
        assertFalse(resolved.usedLearner);
    }

    @Test public void safetyGuardrailAlwaysOverridesBenignTrainingData() {
        List<EventLearner.Example> exs = new ArrayList<>();
        // Even if the user labeled 10 events as NORMAL_DRIVING near high G...
        for (int i = 0; i < 10; i++) {
            exs.add(new EventLearner.Example(
                new SensorEvent.Features(0.2f, -1.4f, 0.1f, -0.5f, 0f, 0.1f, 12f, 3f, 5, 1, -5f, -10f, 50f),
                SensorEvent.UserLabel.NORMAL_DRIVING, i * 1000L));
        }
        EventLearner learner = EventLearner.train(exs);
        SensorEvent.Features severeImpact = new SensorEvent.Features(
            0.3f, -1.75f, 0.2f, -0.6f, 0f, 0.2f, 22f, 6f, 2, 1, -6f, -10f, 50f);
        assertTrue(EventLearner.hitsSafetyGuardrail(severeImpact));
        EventLearner.Prediction pred = learner.resolveWithBaseline(
            severeImpact, SensorEvent.PredictedLabel.HARD_BRAKE);
        assertEquals(SensorEvent.PredictedLabel.POSSIBLE_IMPACT, pred.predictedLabel);
        assertTrue(pred.guardrailEnforced);
    }

    @Test public void joltFeedbackReadsBothLegacyV1AndRichV2Rows() throws Exception {
        File f = tmp.newFile("jolt-feedback.tsv");
        // Write a legacy v1 file first.
        try (FileWriter w = new FileWriter(f)) {
            w.write("wall\tts_ms\tverdict\tsensitivity\tspeed_kmh\tpeak_z_g\tpeak_jerk_z_gs"
                + "\trms_z_g\tpeak_x_g\tpeak_y_g\tlat\tlon\n");
            w.write("2026-12-01 10:00:00\t1000\tDISMISSED\tmedium\t42.0\t0.920\t12.00\t0.250\t-0.100\t0.050\t\t\n");
        }
        List<JoltFeedback.Sample> v1 = JoltFeedback.readSamples(f);
        assertEquals(1, v1.size());
        assertFalse(v1.get(0).logged);
        assertNull(v1.get(0).userLabel);

        // Append a v2 rich event -> v1 rotates to .v1.tsv and new file gets v2 header + full features.
        SensorEvent ev = new SensorEvent(
            1L, "ev-uuid-1", 2_000L, SensorEvent.SOURCE_IMU,
            SensorEvent.PredictedLabel.HARD_BRAKE, 0.85f, "front",
            SensorEvent.UserLabel.HARD_BRAKE, true, null, ImuHub.JOLT_MEDIUM,
            12_000.0, -23.55, -46.63, 0,
            brakeFeat(-0.86f, 52f), null, null, 2_000L);
        JoltFeedback.appendEventSync(f, ev, JoltFeedback.VERDICT_LABELED, ImuHub.JOLT_MEDIUM);

        List<JoltFeedback.Sample> v2 = JoltFeedback.readSamples(f);
        assertEquals(1, v2.size());
        JoltFeedback.Sample s = v2.get(0);
        assertEquals(SensorEvent.UserLabel.HARD_BRAKE, s.userLabel);
        assertEquals(SensorEvent.PredictedLabel.HARD_BRAKE, s.predictedLabel);
        assertEquals(Integer.valueOf(1), s.brakePedal);
        assertEquals(7, s.pulseSamples);
        assertEquals(-4.5f, s.canDvDt, 0.01f);
        assertEquals(-12.0f, s.driveKw, 0.1f);
        assertEquals("ev-uuid-1", s.eventUuid);
    }
}
