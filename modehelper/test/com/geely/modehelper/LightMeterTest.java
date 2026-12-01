package com.geely.modehelper;

public final class LightMeterTest {
    static int failures;

    static void check(String name, boolean ok) {
        if (ok) System.out.println("ok   " + name);
        else { System.out.println("FAIL " + name); failures++; }
    }

    public static void main(String[] a) {
        check("TV black is 0", LightMeter.fullRange(16) == 0);
        check("TV white is 255", LightMeter.fullRange(235) == 255);
        check("below black stays 0", LightMeter.fullRange(9) == 0);
        check("above white stays 255", LightMeter.fullRange(242) == 255);
        // The 15:46 garage clip: raw mean 72.06, its picture measured 64.
        check("the garage clip reads 65", LightMeter.level(fill(72)) == 65);
        check("no picture reads 0", LightMeter.level(new byte[0]) == 0 && LightMeter.level(null) == 0);
        check("bytes above 127 are not negative", LightMeter.level(fill(200)) == 214);
        check("first reading is due", LightMeter.due(0, 123));
        check("4.9 s is not due", !LightMeter.due(1_000, 5_900));
        check("5 s is due", LightMeter.due(1_000, 6_000));
        if (failures > 0) { System.out.println(failures + " FAILED"); System.exit(1); }
        System.out.println("LightMeterTest: all passed");
    }

    private static byte[] fill(int v) {
        byte[] g = new byte[480 * 200];
        java.util.Arrays.fill(g, (byte) v);
        return g;
    }
}
