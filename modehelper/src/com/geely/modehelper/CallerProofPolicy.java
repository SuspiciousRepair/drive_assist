package com.geely.modehelper;

/** Pure-Java caller verification rules for broadcasts sent to {@code modehelper}.
 *
 * Separated from Android's {@link android.app.PendingIntent} so it can be unit
 * tested on the host JVM alongside the rest of modehelper's policy classes. */
final class CallerProofPolicy {
    static final String EXTRA_FROM = BrakeSignal.EXTRA_FROM;
    static final String DRIVE_ASSIST = BrakeSignal.DRIVE_ASSIST;
    static final String SELF = "com.geely.modehelper";

    private CallerProofPolicy() {}

    /** True only when the {@code PendingIntent}'s OS-recorded creator is Drive Assist. */
    static boolean isDriveAssist(String creatorPackage) {
        return DRIVE_ASSIST.equals(creatorPackage);
    }

    /** True when created by Drive Assist or by {@code modehelper} itself (self-alarms). */
    static boolean isDriveAssistOrSelf(String creatorPackage) {
        return DRIVE_ASSIST.equals(creatorPackage) || SELF.equals(creatorPackage);
    }
}
