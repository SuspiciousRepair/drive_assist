package com.geely.modehelper;

/** The pure parts of GestureReader: the root shell commands. No Android
 * types, so modehelper's plain-JVM tests can check them.
 *
 * The reader is Drive Assist's own code (com.geely.drivemem.gesture.TouchDaemon),
 * run by app_process with Drive Assist's installed apk as its class path, so
 * there is no binary of ours to copy into /data/local/tmp. */
final class GestureReaderPolicy {
    static final String DRIVEMEM = "com.geely.drivemem";
    static final String MAIN = "com.geely.drivemem.gesture.TouchDaemon";
    /** Its process name (app_process --nice-name), for pidof. */
    static final String NAME = "da_gestures";
    /** Its abstract socket (TouchDaemon.SOCKET). */
    static final String SOCKET = "drive_assist_gestures";

    static final String LAUNCHED = "DA_LAUNCHED";
    static final String NO_APK = "DA_ERR_NOAPK";
    static final String STOPPED = "DA_GESTURES_STOPPED";

    private GestureReaderPolicy() {}

    /** Kills our reader, found by its process name. Prints {@link #STOPPED}. */
    static String stopCommand() {
        return "for p in $(pidof " + NAME + " 2>/dev/null); do kill $p; done; echo " + STOPPED;
    }

    /** Starts the reader so that it outlives adbd, like the CAN reader
     * (CanReaderPolicy.launchCommand): the inner shell moves itself to the
     * root cpuacct group before it execs, so switching ADB off does not kill
     * it. It stays uid 0 in u:r:su:s0: only that may read /dev/input. The
     * class path is wherever Android installed Drive Assist now. */
    static String launchCommand(int height) {
        if (height <= 0 || height > 10000) throw new IllegalArgumentException("bad height");
        return stopCommand() + " >/dev/null; "
             + "P=$(pm path " + DRIVEMEM + " 2>/dev/null | head -n 1 | cut -d: -f2); "
             + "if [ -z \"$P\" ] || [ ! -f \"$P\" ]; then echo " + NO_APK + "; else "
             + "CLASSPATH=\"$P\" setsid sh -c 'echo $$ > /acct/cgroup.procs; exec app_process /system/bin"
             + " --nice-name=" + NAME + " " + MAIN + " --height " + height + "' "
             + "</dev/null >/dev/null 2>&1 & echo " + LAUNCHED + "; fi";
    }

    /** Prints our reader's SELinux context and cpuacct line, like
     * CanReaderPolicy.inspectCommand. */
    static String inspectCommand() {
        return "for p in $(pidof " + NAME + " 2>/dev/null); do "
             + "cat /proc/$p/attr/current; echo; grep cpuacct /proc/$p/cgroup; done; true";
    }
}
