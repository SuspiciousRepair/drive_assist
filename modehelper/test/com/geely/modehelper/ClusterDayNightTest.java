package com.geely.modehelper;

/** Dependency-free test runner for {@link ClusterDayNight}. */
public final class ClusterDayNightTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        // uiMode -> cluster value, same rule as the car's top-bar app
        check(ClusterDayNight.modeFor(0x23) == ClusterDayNight.NIGHT, "night bits: night");
        check(ClusterDayNight.modeFor(0x13) == ClusterDayNight.DAY, "day bits: day");
        check(ClusterDayNight.modeFor(0x03) == null, "no night bits: nothing");
        check(ClusterDayNight.NIGHT == 2 && ClusterDayNight.DAY == 1, "cluster coding 1 day, 2 night");

        // nothing is due before a start
        ClusterDayNight c = new ClusterDayNight();
        check(!c.due(1_000_000L), "no start: nothing due");

        // a start: one send at 15 s, one at 90 s, then nothing
        long t0 = 1_000L;
        c.start(t0);
        check(!c.due(t0 + 14_999L), "before 15 s: not due");
        check(c.due(t0 + 15_000L), "at 15 s: due");
        c.sent();
        check(!c.due(t0 + 20_000L), "after the first send: not due again at once");
        check(!c.due(t0 + 89_999L), "before 90 s: not due");
        check(c.due(t0 + 90_000L), "at 90 s: due");
        c.sent();
        check(!c.due(t0 + 600_000L), "after both sends: nothing more");
        c.sent();
        check(!c.due(t0 + 700_000L), "an extra sent() does nothing");

        // a late tick sends once, then waits for the next time
        ClusterDayNight late = new ClusterDayNight();
        late.start(0);
        check(late.due(100_000L), "tick after both times: first send due");
        late.sent();
        check(late.due(100_000L), "then the second, also past");
        late.sent();
        check(!late.due(100_000L), "then nothing");

        // a new start sends again
        c.start(t0 + 1_000_000L);
        check(c.due(t0 + 1_015_000L), "new start: due again at 15 s");

        // car off: no more sends
        c.cancel();
        check(!c.due(t0 + 1_090_000L), "car off: nothing due");

        // the log line says if the car sent its own theme message since start
        ClusterDayNight l = new ClusterDayNight();
        l.start(10_000L);
        String none = l.line(ClusterDayNight.NIGHT, true, 25_000L);
        check(none.contains("15 s after start"), "line has the time since start: " + none);
        check(none.contains("head unit night"), "line has the head unit's mode: " + none);
        check(none.contains("no theme message"), "no message yet: " + none);
        check(none.endsWith("sent night"), "line has what was sent: " + none);
        l.themeMessage(13_000L);
        String got = l.line(ClusterDayNight.DAY, false, 100_000L);
        check(got.contains("theme message 3 s after start"), "message time: " + got);
        check(got.endsWith("send failed: day"), "failed send: " + got);
        check(l.line(null, false, 25_000L).endsWith("nothing sent"), "unknown mode: nothing sent");

        // a message from before this start does not count
        l.start(200_000L);
        check(l.line(ClusterDayNight.NIGHT, true, 215_000L).contains("no theme message"),
              "old message is not counted for a new start");
        System.out.println("ClusterDayNightTest: OK");
    }
}
