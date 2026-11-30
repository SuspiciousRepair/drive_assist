package com.geely.modehelper;

/** Dependency-free test runner for {@link SensorWakePolicy}. */
public final class SensorWakePolicyTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        String c = SensorWakePolicy.command();
        check(c.startsWith("[ -e /sys/class/misc/scp/scp_reset ] || { echo SCP_NO_FILE; exit 0; }"),
            "a head unit without the file is left alone");
        check(c.endsWith("echo 666 > /sys/class/misc/scp/scp_reset && echo SCP_RESET_SENT"),
            "the magic number goes to the reset file, success is printed last");
        check(c.contains("grep -c 'EST pending' /sys/class/misc/scp/scp_A_get_last_log"),
            "the chip's log is read before the restart");
        check(c.indexOf("grep -c") < c.indexOf("echo 666"), "the log is read first: the restart clears it");

        check(SensorWakePolicy.allowed(1_000, 0), "the first one may run");
        check(!SensorWakePolicy.allowed(60_000, 1_000), "a second one a minute later is refused");
        check(!SensorWakePolicy.allowed(1_000 + SensorWakePolicy.MIN_GAP_MS - 1, 1_000), "just under the gap is refused");
        check(SensorWakePolicy.allowed(1_000 + SensorWakePolicy.MIN_GAP_MS, 1_000), "at the gap it may run");

        check("ok".equals(SensorWakePolicy.result("SCP_STUCK=10\nSCP_RESET_SENT")), "sent is ok");
        check("no_file".equals(SensorWakePolicy.result("SCP_NO_FILE")), "no file is told");
        check("error".equals(SensorWakePolicy.result("SCP_STUCK=10\nsh: can't create: Permission denied")),
            "a failed write is an error");
        check("error".equals(SensorWakePolicy.result("")), "no output is an error");
        check("error".equals(SensorWakePolicy.result(null)), "no answer is an error");

        check(Boolean.TRUE.equals(SensorWakePolicy.wasStuck("SCP_STUCK=10\nSCP_RESET_SENT")), "stuck lines seen");
        check(Boolean.FALSE.equals(SensorWakePolicy.wasStuck("SCP_STUCK=0\nSCP_RESET_SENT")), "no stuck lines");
        check(SensorWakePolicy.wasStuck("SCP_STUCK=\nSCP_RESET_SENT") == null, "an unread log says nothing");
        check(SensorWakePolicy.wasStuck("SCP_NO_FILE") == null, "no file says nothing");
        check(SensorWakePolicy.wasStuck(null) == null, "no answer says nothing");

        System.out.println("SensorWakePolicyTest OK");
    }
}
