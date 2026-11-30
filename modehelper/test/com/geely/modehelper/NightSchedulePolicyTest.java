package com.geely.modehelper;

/** Dependency-free test runner for {@link NightSchedulePolicy}. */
public final class NightSchedulePolicyTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        // the car's parser takes "HH:mm" only
        check(NightSchedulePolicy.valid("06:30"), "06:30 is a time");
        check(NightSchedulePolicy.valid("00:00") && NightSchedulePolicy.valid("23:59"), "the ends of the day");
        check(!NightSchedulePolicy.valid(null), "null is not a time");
        check(!NightSchedulePolicy.valid(""), "empty is not a time");
        check(!NightSchedulePolicy.valid("6:30"), "one-digit hour is not taken");
        check(!NightSchedulePolicy.valid("24:00"), "24:00 is not a time");
        check(!NightSchedulePolicy.valid("12:60"), "minute 60 is not a time");
        check(!NightSchedulePolicy.valid("12-30"), "the colon is necessary");
        check(!NightSchedulePolicy.valid("12:3a"), "letters are not digits");
        check(!NightSchedulePolicy.valid("06:30; reboot"), "nothing after the time");

        // only a time that differs is written
        String[] both = NightSchedulePolicy.sunWrites("06:30", "18:00", "05:12", "18:40");
        check("05:12".equals(both[0]) && "18:40".equals(both[1]), "car times replaced by both sun times");
        String[] one = NightSchedulePolicy.sunWrites("05:12", "18:39", "05:12", "18:40");
        check(one[0] == null && "18:40".equals(one[1]), "only the sunset moved");
        String[] none = NightSchedulePolicy.sunWrites("05:12", "18:40", "05:12", "18:40");
        check(none != null && none[0] == null && none[1] == null, "same times: nothing to write");
        String[] unset = NightSchedulePolicy.sunWrites(null, null, "05:12", "18:40");
        check("05:12".equals(unset[0]) && "18:40".equals(unset[1]), "a car with no times gets both");

        // a request the car could not use is dropped whole
        check(NightSchedulePolicy.sunWrites("06:30", "18:00", "5:12", "18:40") == null, "bad light time");
        check(NightSchedulePolicy.sunWrites("06:30", "18:00", "05:12", null) == null, "no dark time");
        check(NightSchedulePolicy.sunWrites("06:30", "18:00", "12:00", "12:00") == null,
            "light equal to dark: the car would stop switching");

        check(NightSchedulePolicy.sunLine("05:12", "18:40").contains("light 05:12, dark 18:40"), "sun line");
        check(NightSchedulePolicy.carLine("06:30", null).contains("light 06:30, dark not set"), "car line");
        System.out.println("NightSchedulePolicyTest: OK");
    }
}
