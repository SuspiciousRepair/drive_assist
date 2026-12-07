package com.geely.modehelper;

/** Unit tests for {@link CallerProofPolicy}. */
public final class CallerProofPolicyTest {
    public static void main(String[] args) {
        assertTrue(CallerProofPolicy.isDriveAssist("com.geely.drivemem"), "drivemem accepted");
        assertTrue(!CallerProofPolicy.isDriveAssist(null), "null rejected");
        assertTrue(!CallerProofPolicy.isDriveAssist(""), "empty rejected");
        assertTrue(!CallerProofPolicy.isDriveAssist("com.geely.modehelper"), "self rejected for drivemem-only");
        assertTrue(!CallerProofPolicy.isDriveAssist("com.example.rogue"), "third-party rejected");

        assertTrue(CallerProofPolicy.isDriveAssistOrSelf("com.geely.drivemem"), "drivemem accepted for orSelf");
        assertTrue(CallerProofPolicy.isDriveAssistOrSelf("com.geely.modehelper"), "self accepted for orSelf");
        assertTrue(!CallerProofPolicy.isDriveAssistOrSelf(null), "null rejected for orSelf");
        assertTrue(!CallerProofPolicy.isDriveAssistOrSelf("com.example.rogue"), "third-party rejected for orSelf");
        System.out.println("CallerProofPolicyTest: OK");
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }
}
