package com.geely.modehelper;

/** Plain-JVM checks for {@link GestureReaderPolicy}: the root commands that
 * start and stop Drive Assist's gesture touch reader. */
public final class GestureReaderPolicyTest {
    private static void check(boolean v, String m) { if (!v) throw new AssertionError(m); }

    public static void main(String[] args) {
        String launch = GestureReaderPolicy.launchCommand(1080);
        // Leaves adbd's cgroup BEFORE exec, so the reader outlives ADB off.
        int move = launch.indexOf("echo $$ > /acct/cgroup.procs");
        int exec = launch.indexOf("exec app_process");
        check(move > 0 && exec > move, "cgroup move must come before exec: " + launch);
        check(launch.contains("setsid sh -c '"), "inner shell is single-quoted so $$ is the inner pid");
        // Runs Drive Assist's own installed apk, wherever Android put it.
        check(launch.contains("pm path com.geely.drivemem"), "class path from pm path");
        check(launch.contains("CLASSPATH=\"$P\""), "class path is the installed apk");
        check(launch.contains("--nice-name=da_gestures com.geely.drivemem.gesture.TouchDaemon --height 1080"), "main and args");
        check(launch.contains(GestureReaderPolicy.NO_APK), "no apk is reported");
        // An old reader is stopped first, so there is only ever one.
        check(launch.indexOf(GestureReaderPolicy.stopCommand()) == 0, "stop first");

        boolean threw = false;
        try { GestureReaderPolicy.launchCommand(0); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "a bad height is refused");

        // Stop and inspect only touch our process name.
        check(GestureReaderPolicy.stopCommand().contains("pidof da_gestures"), "stop by name");
        check(GestureReaderPolicy.stopCommand().endsWith("echo " + GestureReaderPolicy.STOPPED), "stop reports");
        check(GestureReaderPolicy.inspectCommand().contains("pidof da_gestures"), "inspect by name");
        // inspectCommand's output is read with CanReaderPolicy.inspectOk.
        check(CanReaderPolicy.inspectOk("u:r:su:s0\0\n1:cpuacct:/\n"), "root, outside adbd's group");
        check(!CanReaderPolicy.inspectOk("u:r:su:s0\n1:cpuacct:/uid_0/pid_301\n"), "still in adbd's group");

        System.out.println("GestureReaderPolicyTest OK");
    }
}
