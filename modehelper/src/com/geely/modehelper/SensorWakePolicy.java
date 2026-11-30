package com.geely.modehelper;

/** The pure part of {@link SensorWakeReceiver}: the one root shell command
 * that restarts the head unit's sensor chip, and how often it may run. No
 * Android, so tools/verify.sh tests it on the desktop.
 *
 * Why: after the head unit sleeps, the motion sensor (accelerometer and
 * gyroscope) can stay silent until a reboot. The sensor chip (SCP) still
 * says "ready", but its own log repeats "accGyro EST pending". The kernel
 * has a reset for it: the number 666 written to scp_reset. The chip is back
 * in about 0.1 s and the kernel turns the active sensors on again by itself
 * (seen on the car, 2026-11-30, in Park). Nothing is written to storage. */
final class SensorWakePolicy {
    private SensorWakePolicy() {}

    static final String RESET_FILE = "/sys/class/misc/scp/scp_reset";
    /** The chip's last log lines; a stuck chip repeats {@link #STUCK_TEXT}. */
    static final String LOG_FILE = "/sys/class/misc/scp/scp_A_get_last_log";
    static final String STUCK_TEXT = "EST pending";
    /** The kernel ignores any other number. */
    static final String MAGIC = "666";

    static final String SENT = "SCP_RESET_SENT";
    /** This head unit has no such reset file. */
    static final String NO_FILE = "SCP_NO_FILE";
    static final String STUCK_PREFIX = "SCP_STUCK=";

    /** At most one restart in this time, whoever asks. */
    static final long MIN_GAP_MS = 5 * 60_000L;

    /** Prints NO_FILE, or "SCP_STUCK=n" (n = stuck lines in the chip's log,
     * for the event line only) and then SENT. */
    static String command() {
        return "[ -e " + RESET_FILE + " ] || { echo " + NO_FILE + "; exit 0; }; "
            + "echo " + STUCK_PREFIX + "$(grep -c '" + STUCK_TEXT + "' " + LOG_FILE + " 2>/dev/null); "
            + "echo " + MAGIC + " > " + RESET_FILE + " && echo " + SENT;
    }

    /** True when a restart may run now. {@code lastMs} is the last one, 0 =
     * none yet; both on the same monotonic clock. */
    static boolean allowed(long nowMs, long lastMs) {
        return lastMs <= 0 || nowMs - lastMs >= MIN_GAP_MS;
    }

    /** The answer for the caller: "ok", "no_file" or "error". */
    static String result(String out) {
        if (out == null) return "error";
        if (out.contains(SENT)) return "ok";
        if (out.contains(NO_FILE)) return "no_file";
        return "error";
    }

    /** True when the chip's log showed the stuck state before the restart;
     * null when the command did not say. */
    static Boolean wasStuck(String out) {
        if (out == null) return null;
        int at = out.indexOf(STUCK_PREFIX);
        if (at < 0) return null;
        int from = at + STUCK_PREFIX.length(), to = from;
        while (to < out.length() && Character.isDigit(out.charAt(to))) to++;
        if (to == from) return null;
        try { return Long.parseLong(out.substring(from, to)) > 0; }
        catch (NumberFormatException e) { return null; }
    }
}
