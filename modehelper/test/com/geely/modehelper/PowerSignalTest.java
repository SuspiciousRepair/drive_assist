package com.geely.modehelper;

/** Small dependency-free test runner for {@link PowerSignal}. */
public final class PowerSignalTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        // Nothing heard: nothing shown.
        check(new PowerSignal().get(1_000) == null, "nothing heard must show nothing");

        // A value is shown while the repeats keep coming.
        PowerSignal p = new PowerSignal();
        p.report(12, 10_000);
        check(Integer.valueOf(12).equals(p.get(10_500)), "a fresh value shows");
        check(Integer.valueOf(12).equals(p.get(20_000)), "still believed at the edge");
        check(p.get(20_001) == null, "Drive Assist went silent: nothing shown");
        p.report(-30, 21_000);
        check(Integer.valueOf(-30).equals(p.get(21_500)), "regeneration is below zero");
        p.report(0, 22_000);
        check(Integer.valueOf(0).equals(p.get(22_500)), "zero is a value");

        // "Not known" clears it at once.
        p.report(PowerSignal.UNKNOWN, 23_000);
        check(p.get(23_100) == null, "not known shows nothing");

        // A clock that went back (it cannot, but the value must not be believed).
        p.report(5, 30_000);
        check(p.get(29_000) == null, "a value from the future is not believed");
        System.out.println("PowerSignalTest OK");
    }
}
