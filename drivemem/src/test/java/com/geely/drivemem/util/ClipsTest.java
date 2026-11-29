package com.geely.drivemem.util;

import org.junit.Test;

import java.io.File;
import java.nio.file.Files;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ClipsTest {

    // Three of these sat on the car with their clips long evicted.
    @Test public void holdMarkerWithNothingLeftIsStale() throws Exception {
        File dir = Files.createTempDirectory("clips").toFile();
        assertTrue(Clips.stale(dir, "dash_1"));
    }

    // Exactly what modehelper's RecorderState writes (RecorderStateTest pins
    // the same text on that side).
    private static File state(String state, String stem, long beat) throws Exception {
        File dir = Files.createTempDirectory("clips").toFile();
        try (java.io.FileWriter w = new java.io.FileWriter(new File(dir, "recorder.state"))) {
            w.write("state=" + state + "\nstem=" + stem + "\nbeat=" + beat + "\nerror=\n");
        }
        return dir;
    }

    @Test public void liveStemComesFromAFreshRecordingBeat() throws Exception {
        long now = 1_790_000_000_000L;
        org.junit.Assert.assertEquals("dash_1", Clips.liveStem(state("recording", "dash_1", now - 10_000), now));
    }

    @Test public void noLiveStemWhenStoppedStaleOrMissing() throws Exception {
        long now = 1_790_000_000_000L;
        org.junit.Assert.assertNull(Clips.liveStem(state("stopped", "", now), now));
        org.junit.Assert.assertNull(Clips.liveStem(state("recording", "dash_1", now - Clips.BEAT_MS - 1), now));
        org.junit.Assert.assertNull(Clips.liveStem(Files.createTempDirectory("clips").toFile(), now));
    }

    @Test public void holdMarkerWaitingOnASegmentIsNotStale() throws Exception {
        for (String ext : new String[] {".mp4", ".mp4.tmp", ".h264"}) {
            File dir = Files.createTempDirectory("clips").toFile();
            assertTrue(new File(dir, "dash_1" + ext).createNewFile());
            assertFalse(ext, Clips.stale(dir, "dash_1"));
        }
    }

    // The bug: in Park with Park monitoring on, the recorder is on but has no
    // segment open, so the Record switch read "off" and flipped back.
    @Test public void watchingCountsAsOn() throws Exception {
        long now = 1_790_000_000_000L;
        org.junit.Assert.assertEquals(Boolean.TRUE, Clips.recorderOn(state("watching", "", now - 4_000), now));
        org.junit.Assert.assertEquals(Boolean.TRUE, Clips.recorderOn(state("recording", "dash_1", now - 4_000), now));
    }

    @Test public void stoppedIsOffAndStaleOrMissingSaysNothing() throws Exception {
        long now = 1_790_000_000_000L;
        org.junit.Assert.assertEquals(Boolean.FALSE, Clips.recorderOn(state("stopped", "", now - 3_600_000), now));
        org.junit.Assert.assertNull(Clips.recorderOn(state("watching", "", now - Clips.BEAT_MS - 1), now));
        org.junit.Assert.assertNull(Clips.recorderOn(Files.createTempDirectory("clips").toFile(), now));
    }

    // A tap holds the switch where it was put while the recorder starts up.
    @Test public void switchKeepsTheRequestDuringGrace() {
        long tap = 1_790_000_000_000L;
        assertTrue(Clips.shown(tap, true, tap + 1_500, () -> false));
        assertFalse(Clips.shown(tap, false, tap + 1_500, () -> true));
        assertFalse(Clips.shown(tap, true, tap + Clips.ASK_GRACE_MS, () -> false));
        assertTrue(Clips.shown(0, false, tap, () -> true));
    }

    // The one re-check after a tap comes after the grace, so it shows the
    // recorder's real state and not the request again.
    @Test public void recheckAfterATapShowsTheRealState() {
        long tap = 1_790_000_000_000L;
        assertTrue(Clips.RECHECK_MS > Clips.ASK_GRACE_MS);
        assertFalse(Clips.shown(tap, true, tap + Clips.RECHECK_MS, () -> false));
        assertTrue(Clips.shown(tap, false, tap + Clips.RECHECK_MS, () -> true));
    }

    @Test public void clipTypeAndDirectionParseAllSuffixes() {
        org.junit.Assert.assertEquals(Clips.ClipType.DRIVE, Clips.parseType("dash_20261128_120000"));
        org.junit.Assert.assertEquals(Clips.ClipType.PARKED, Clips.parseType("dash_20261128_120000_park"));
        org.junit.Assert.assertEquals(Clips.ClipType.VALET, Clips.parseType("dash_20261128_120000_valet"));
        org.junit.Assert.assertEquals(Clips.ClipType.MANUAL, Clips.parseType("dash_20261128_120000_manual"));
        org.junit.Assert.assertEquals(Clips.ClipType.EMERGENCY_BRAKE, Clips.parseType("dash_20261128_120000_brake"));
        org.junit.Assert.assertEquals(Clips.ClipType.CRASH, Clips.parseType("dash_20261128_120000_crash"));
        org.junit.Assert.assertEquals(Clips.ClipType.IMPACT, Clips.parseType("dash_20261128_120000_jolt_front"));
        org.junit.Assert.assertEquals(Clips.Direction.FRONT, Clips.parseDirection("dash_20261128_120000_jolt_front"));
        org.junit.Assert.assertEquals(Clips.Direction.REAR, Clips.parseDirection("dash_20261128_120000_jolt_rear"));
        org.junit.Assert.assertEquals(Clips.Direction.LEFT, Clips.parseDirection("dash_20261128_120000_jolt_left"));
        org.junit.Assert.assertEquals(Clips.Direction.RIGHT, Clips.parseDirection("dash_20261128_120000_jolt_right"));
        org.junit.Assert.assertEquals(Clips.Direction.BUMP, Clips.parseDirection("dash_20261128_120000_jolt_bump"));
        org.junit.Assert.assertEquals(Clips.Direction.NONE, Clips.parseDirection("dash_20261128_120000_jolt"));
    }

    @Test public void extendedRecorderStateReportsEventsStandbyPausedAndManual() throws Exception {
        long now = 1_790_000_000_000L;
        File d1 = Files.createTempDirectory("clips").toFile();
        try (java.io.FileWriter w = new java.io.FileWriter(new File(d1, "recorder.state"))) {
            w.write("state=standby\nstem=\nbeat=" + (now - 2_000) + "\nerror=\nmode=events\n");
        }
        org.junit.Assert.assertEquals("events", Clips.recorderMode(d1, now));
        org.junit.Assert.assertEquals(Boolean.TRUE, Clips.recorderOn(d1, now));
        assertTrue(Clips.recorderStatus(d1, now).isStandby());

        File d2 = Files.createTempDirectory("clips").toFile();
        try (java.io.FileWriter w = new java.io.FileWriter(new File(d2, "recorder.state"))) {
            w.write("state=paused_park\nstem=\nbeat=" + (now - 2_000) + "\nerror=\nmode=events\n");
        }
        org.junit.Assert.assertEquals("events", Clips.recorderMode(d2, now));
        assertTrue(Clips.recorderStatus(d2, now).isPausedPark());

        File d3 = Files.createTempDirectory("clips").toFile();
        try (java.io.FileWriter w = new java.io.FileWriter(new File(d3, "recorder.state"))) {
            w.write("state=manual\nstem=dash_20261128_120000_manual\nbeat=" + (now - 1_000)
                + "\nerror=\nmode=events\nmanual_since=" + (now - 15_000) + "\n");
        }
        Clips.Status st = Clips.recorderStatus(d3, now);
        assertTrue(st.isManual());
        assertTrue(st.isWriting());
        org.junit.Assert.assertEquals("dash_20261128_120000_manual", Clips.liveStem(d3, now));
        org.junit.Assert.assertEquals(now - 15_000, st.manualSinceMs);

        // Legacy helper without mode= line infers continuous from recording
        org.junit.Assert.assertEquals("continuous", Clips.recorderMode(state("recording", "dash_1", now - 2_000), now));
    }

    @Test public void shownModeRespectsGraceWindow() {
        long tap = 1_790_000_000_000L;
        org.junit.Assert.assertEquals("events", Clips.shownMode(tap, "events", tap + 2_000, () -> "continuous"));
        org.junit.Assert.assertEquals("continuous", Clips.shownMode(tap, "events", tap + Clips.RECHECK_MS, () -> "continuous"));
    }
}
