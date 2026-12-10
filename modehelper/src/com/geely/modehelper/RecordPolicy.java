package com.geely.modehelper;

/** Pure dashcam recording mode, buffer preset, and trigger policy.
 *
 * Plain Java (zero Android dependencies) so every state transition is tested
 * on a desktop JVM. See plan/archive/implemented/DASHCAM-EVENTS-MODE-PLAN.md. */
final class RecordPolicy {
    static final String MODE_OFF = "off";
    static final String MODE_EVENTS = "events";
    static final String MODE_CONTINUOUS = "continuous";

    /** Hardcoded acceptable pre/post buffer presets in seconds. 30 s holds
     * about 60 MB of video in RAM (~2 MB a second, see PreRoll). */
    static final int BUFFER_SHORT_S = 6;
    static final int BUFFER_LONG_S = 10;
    static final int BUFFER_LONGEST_S = 30;
    static final int DEFAULT_BUFFER_S = BUFFER_SHORT_S;

    /** Extra post-trigger tail margin (ms) to absorb 1 s IMU window + IPC latency. */
    static final long POST_MARGIN_MS = 1_000L;

    /** Safety ceiling for a manual long recording (30 minutes). */
    static final long MANUAL_MAX_MS = 30 * 60_000L;

    /** Authenticated broadcast from Drive Assist to trigger an event or toggle manual recording. */
    static final String ACTION_EVENT = "com.geely.modehelper.DASH_EVENT";
    static final String EXTRA_ACTION = "action";      // "event" | "manual_start" | "manual_stop"
    static final String EXTRA_TAG = "tag";            // "brake" | "jolt_front" | ...
    static final String EXTRA_CUE = "cue";            // short uppercase subtitle annotation
    static final String EXTRA_TS_MS = "ts_ms";

    static final String EV_EVENT = "event";
    static final String EV_MANUAL_START = "manual_start";
    static final String EV_MANUAL_STOP = "manual_stop";

    private RecordPolicy() {}

    /** Resolves stored dashcam_mode, migrating from legacy boolean dashcam_on when absent. */
    static String normalizeMode(String mode, boolean legacyOn) {
        if (MODE_OFF.equals(mode)) return MODE_OFF;
        if (MODE_EVENTS.equals(mode)) return MODE_EVENTS;
        if (MODE_CONTINUOUS.equals(mode)) return MODE_CONTINUOUS;
        return legacyOn ? MODE_CONTINUOUS : MODE_OFF;
    }

    /** Parses a DASHCAM broadcast's mode/on extras; null when neither carries a valid choice. */
    static String modeFromBroadcast(String modeExtra, int onExtra) {
        if (MODE_OFF.equals(modeExtra)) return MODE_OFF;
        if (MODE_EVENTS.equals(modeExtra)) return MODE_EVENTS;
        if (MODE_CONTINUOUS.equals(modeExtra)) return MODE_CONTINUOUS;
        if (onExtra == 0) return MODE_OFF;
        if (onExtra == 1) return MODE_CONTINUOUS;
        if (onExtra == 2) return MODE_EVENTS;
        return null;
    }

    /** Clamps any requested buffer duration down to a hardcoded preset (6, 10 or 30 s). */
    static int normalizeBufferSec(int sec) {
        if (sec >= BUFFER_LONGEST_S) return BUFFER_LONGEST_S;
        return sec >= BUFFER_LONG_S ? BUFFER_LONG_S : BUFFER_SHORT_S;
    }

    /** How much of the RAM pre-roll opens a clip: all of it (PRE_ROLL_MS) for
     * a manual recording, the driver's clip window for anything else. */
    static long preRollWantMs(boolean manual, int bufferSec) {
        return manual ? Long.MAX_VALUE : normalizeBufferSec(bufferSec) * 1000L;
    }

    /** Post-trigger recording window in ms for an automatic event. */
    static long postWindowMs(int bufferSec) {
        return normalizeBufferSec(bufferSec) * 1000L + POST_MARGIN_MS;
    }

    /** Validates an event filename tag against the fixed allow-list. Returns null if unknown. */
    static String sanitizeTag(String raw) {
        if (raw == null) return null;
        switch (raw) {
            case "manual":
            case "brake":
            case "jolt":
            case "jolt_front":
            case "jolt_rear":
            case "jolt_left":
            case "jolt_right":
            case "jolt_bump":
            case "crash":
                return raw;
            default:
                return null;
        }
    }

    /** Sanitizes a short subtitle event annotation (single line, bounded length). */
    static String sanitizeCue(String raw) {
        if (raw == null) return null;
        String s = raw.replace('\n', ' ').replace('\r', ' ').trim();
        if (s.isEmpty()) return null;
        return s.length() > 40 ? s.substring(0, 40).trim() : s;
    }

    /** True when the segment should be auto-held in keep/ on close. */
    static boolean autoHold(boolean manual, String eventTag) {
        return manual || "crash".equals(eventTag);
    }

    static final String PARK_SUFFIX = "_park";

    /** Segment filename suffix for the current recording reason. */
    static String segmentSuffix(boolean valet, boolean manual, String eventTag, boolean parkMotion) {
        if (manual) return "_manual";
        String tag = sanitizeTag(eventTag);
        if (tag != null) return "_" + tag;
        if (valet) return "_valet";
        if (parkMotion) return PARK_SUFFIX;
        return "";
    }

    /** True when DashRecorder should be running (EVS attached + encoder active).
     * In Events mode with Park monitoring OFF, pauses after 30 s in Park to save CPU/heat,
     * unless a manual long recording or Valet mode is active (in Valet, the encoder stays hot
     * in Park so every move starts immediately with its RAM pre-roll).
     * `lightWanted` ("Sun and cameras" is picked): the cameras run in every
     * mode, also Off and in Park, so the light level can be read. What is
     * written does not change ({@link #shouldWrite}): with the dashcam Off
     * nothing is written. */
    static boolean shouldRunRecorder(String mode, boolean manualActive,
                                     boolean parkSettled, boolean parkedMonitoring,
                                     boolean lightWanted, boolean valetActive) {
        if (manualActive || lightWanted) return true;
        if (MODE_OFF.equals(mode)) return false;
        if (MODE_EVENTS.equals(mode) && parkSettled && !parkedMonitoring && !valetActive) return false;
        return true;
    }

    /** The Park motion watch is armed: its decoder is open, and it is not
     * the decoder that only reads the cameras' light (Sun and cameras). */
    static boolean motionArmed(boolean decoderOpen, boolean lightOnly) {
        return decoderOpen && !lightOnly;
    }

    /** True when the encoder loop should be writing frames to a file rather than buffering in RAM.
     * In Events mode while Valet mode is active, driving (anything not settled in Park) writes
     * continuously so every valet move is captured in full instead of only on hard impacts;
     * once settled in Park it follows Park monitoring (motion-triggered if armed, RAM standby if off). */
    static boolean shouldWrite(String mode, boolean manualActive, boolean eventActive,
                               boolean motionArmed, boolean motionEvent,
                               boolean valetActive, boolean parkSettled) {
        if (manualActive) return true;
        if (MODE_EVENTS.equals(mode)) {
            if (valetActive && !parkSettled) return true;
            return eventActive || (motionArmed && motionEvent);
        }
        if (MODE_CONTINUOUS.equals(mode)) return !motionArmed || motionEvent;
        return false;
    }

    /** State string written to recorder.state while DashRecorder is running. */
    static String runningStateName(String mode, boolean manualActive, boolean segOpen,
                                   boolean motionWanted) {
        if (manualActive) return "manual";
        if (segOpen) return "recording";
        // Off, and still running: the cameras are on only to read the light.
        // Before the Park watch: with the dashcam Off nothing is watched.
        if (MODE_OFF.equals(mode)) return "light";
        if (motionWanted) return "watching";
        if (MODE_EVENTS.equals(mode)) return "standby";
        return "stopped";
    }
}
