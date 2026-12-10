package com.geely.modehelper;

/** Dependency-free unit tests for {@link RecordPolicy}. */
public final class RecordPolicyTest {
    private static void check(boolean v, String msg) {
        if (!v) throw new AssertionError(msg);
    }

    public static void main(String[] args) {
        // Legacy migration
        check(RecordPolicy.MODE_CONTINUOUS.equals(RecordPolicy.normalizeMode(null, true)), "legacy on -> continuous");
        check(RecordPolicy.MODE_OFF.equals(RecordPolicy.normalizeMode(null, false)), "legacy off -> off");
        check(RecordPolicy.MODE_EVENTS.equals(RecordPolicy.normalizeMode("events", false)), "explicit events");
        check(RecordPolicy.MODE_OFF.equals(RecordPolicy.normalizeMode("off", true)), "explicit off");

        // Broadcast parsing
        check(RecordPolicy.MODE_OFF.equals(RecordPolicy.modeFromBroadcast(null, 0)), "on=0 -> off");
        check(RecordPolicy.MODE_CONTINUOUS.equals(RecordPolicy.modeFromBroadcast(null, 1)), "on=1 -> continuous");
        check(RecordPolicy.MODE_EVENTS.equals(RecordPolicy.modeFromBroadcast(null, 2)), "on=2 -> events");
        check(RecordPolicy.MODE_EVENTS.equals(RecordPolicy.modeFromBroadcast("events", 0)), "mode beats on");
        check(RecordPolicy.modeFromBroadcast("bogus", -1) == null, "unknown -> null");

        // Buffer clamping to 6s / 10s
        check(RecordPolicy.normalizeBufferSec(1) == 6, "small -> 6");
        check(RecordPolicy.normalizeBufferSec(6) == 6, "6 -> 6");
        check(RecordPolicy.normalizeBufferSec(9) == 6, "9 -> 6");
        check(RecordPolicy.normalizeBufferSec(10) == 10, "10 -> 10");
        check(RecordPolicy.normalizeBufferSec(29) == 10, "29 -> 10");
        check(RecordPolicy.normalizeBufferSec(30) == 30, "30 -> 30");
        check(RecordPolicy.normalizeBufferSec(120) == 30, "120 -> 30");
        check(RecordPolicy.postWindowMs(6) == 7_000L, "post 6s + 1s margin");
        check(RecordPolicy.postWindowMs(10) == 11_000L, "post 10s + 1s margin");
        check(RecordPolicy.postWindowMs(30) == 31_000L, "post 30s + 1s margin");
        check(RecordPolicy.preRollWantMs(true, 6) == Long.MAX_VALUE, "manual takes all the pre-roll");
        check(RecordPolicy.preRollWantMs(false, 6) == 6_000L, "event takes the 6 s window");
        check(RecordPolicy.preRollWantMs(false, 10) == 10_000L, "event takes the 10 s window");
        check(RecordPolicy.preRollWantMs(false, 30) == 30_000L, "event takes the 30 s window");

        // Tag validation & suffixes
        check("jolt_front".equals(RecordPolicy.sanitizeTag("jolt_front")), "valid tag");
        check("brake".equals(RecordPolicy.sanitizeTag("brake")), "brake tag");
        check(RecordPolicy.sanitizeTag("../evil") == null, "reject traversal");
        check("_manual".equals(RecordPolicy.segmentSuffix(true, true, "jolt_front", true)), "manual wins");
        check("_jolt_front".equals(RecordPolicy.segmentSuffix(true, false, "jolt_front", false)), "event wins over valet");
        check("_valet".equals(RecordPolicy.segmentSuffix(true, false, null, true)), "valet wins over park");
        check("_park".equals(RecordPolicy.segmentSuffix(false, false, null, true)), "park suffix");
        check("".equals(RecordPolicy.segmentSuffix(false, false, null, false)), "continuous suffix");
        check(RecordPolicy.autoHold(true, null), "manual auto-held");
        check(RecordPolicy.autoHold(false, "crash"), "crash auto-held");
        check(!RecordPolicy.autoHold(false, "jolt_front"), "jolt not auto-held");

        // Recorder run policy (Park pause in Events when Park monitoring off)
        check(!RecordPolicy.shouldRunRecorder("off", false, false, false, false, false), "off stays stopped");
        check(!RecordPolicy.shouldRunRecorder("off", false, false, false, false, true), "off stays stopped in valet");
        check(RecordPolicy.shouldRunRecorder("off", true, true, false, false, false), "manual overrides off & park");
        check(RecordPolicy.shouldRunRecorder("events", false, false, false, false, false), "events runs while driving");
        check(!RecordPolicy.shouldRunRecorder("events", false, true, false, false, false), "events pauses in park when monitor off");
        check(RecordPolicy.shouldRunRecorder("events", false, true, true, false, false), "events stays up in park when monitor on");
        check(RecordPolicy.shouldRunRecorder("events", false, true, false, false, true), "events stays hot in park during valet");
        check(RecordPolicy.shouldRunRecorder("events", true, true, false, false, false), "events manual overrides park pause");
        check(RecordPolicy.shouldRunRecorder("continuous", false, true, false, false, false), "continuous runs in park");
        // "Sun and cameras": the cameras run in every mode, also Off and in Park.
        check(RecordPolicy.shouldRunRecorder("off", false, false, false, true, false), "light runs with the dashcam off");
        check(RecordPolicy.shouldRunRecorder("events", false, true, false, true, false), "light runs in park with monitor off");
        check(!RecordPolicy.shouldWrite("off", false, true, false, false, true, false), "off writes nothing, also on event/valet");
        check("light".equals(RecordPolicy.runningStateName("off", false, false, false)), "light state");

        // Encoder write gate
        check(!RecordPolicy.shouldWrite("events", false, false, false, false, false, false), "events idle -> RAM only");
        check(RecordPolicy.shouldWrite("events", false, true, false, false, false, false), "events trigger -> write");
        check(RecordPolicy.shouldWrite("events", false, false, true, true, false, true), "events park motion -> write");
        check(!RecordPolicy.shouldWrite("events", false, false, true, false, false, true), "events park quiet -> RAM only");
        check(RecordPolicy.shouldWrite("events", true, false, true, false, false, true), "manual overrides park quiet");
        check(RecordPolicy.shouldWrite("continuous", false, false, false, false, false, false), "continuous drives -> write");
        check(!RecordPolicy.shouldWrite("continuous", false, false, true, false, false, true), "continuous park quiet -> RAM only");

        // Valet mode in Events: records continuously while driving (not settled in Park),
        // and follows Park monitoring once settled in Park.
        check(RecordPolicy.shouldWrite("events", false, false, false, false, true, false), "events valet driving -> write");
        check(!RecordPolicy.shouldWrite("events", false, false, false, false, true, true), "events valet parked settled (monitor off) -> RAM standby");
        check(!RecordPolicy.shouldWrite("events", false, false, true, false, true, true), "events valet parked quiet (monitor on) -> RAM standby");
        check(RecordPolicy.shouldWrite("events", false, false, true, true, true, true), "events valet parked motion -> write");
        check(RecordPolicy.shouldWrite("events", false, false, true, false, true, false), "events valet leaving park -> write immediately");

        // Sun and cameras opens a decoder only for the light: it is not a
        // Park watch, and Continuous goes on recording on a drive with it open.
        boolean lightArmed = RecordPolicy.motionArmed(true, true);
        check(!lightArmed, "light-only decoder is not a motion watch");
        check(RecordPolicy.shouldWrite("continuous", false, false, lightArmed, false, false, false), "continuous + light reader -> write");
        check(RecordPolicy.motionArmed(true, false), "park decoder is a motion watch");
        check(!RecordPolicy.motionArmed(false, false), "no decoder -> not armed");

        // State names
        check("manual".equals(RecordPolicy.runningStateName("events", true, true, false)), "manual state");
        check("recording".equals(RecordPolicy.runningStateName("events", false, true, false)), "recording state");
        check("watching".equals(RecordPolicy.runningStateName("events", false, false, true)), "watching state");
        check("standby".equals(RecordPolicy.runningStateName("events", false, false, false)), "standby state");

        // Dashcam Off with the cameras on for the light: never "watching".
        check("light".equals(RecordPolicy.runningStateName("off", false, false, true)), "off + park watch wanted -> light");
        check("light".equals(RecordPolicy.runningStateName("off", false, false, false)), "off -> light");

        System.out.println("RecordPolicyTest OK");
    }
}
