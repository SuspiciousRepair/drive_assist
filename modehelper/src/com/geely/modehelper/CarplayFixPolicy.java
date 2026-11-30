package com.geely.modehelper;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.zip.Adler32;

/** The pure part of {@link CarplayFix}: the one change to the car's phone
 * projection service, and the root shell commands. No Android, so
 * tools/verify.sh tests it on the desktop.
 *
 * The problem: when the position lamps come on (a bridge, a tunnel, a
 * garage) the service tells CarPlay "night", and CarPlay goes dark, then
 * light again when the lamps go off. The change removes that one call, so
 * CarPlay follows the head unit's own day/night only.
 *
 * It is made on the car, from the car's own file, and only when that file
 * is the very build the change was found in ({@link #APK_SHA256}). The
 * result is checked too ({@link #DEX_PATCHED_SHA256}): any other outcome is
 * thrown away. The copy is bind-mounted over the original; nothing under
 * /system is written, and a reboot removes the mount. */
final class CarplayFixPolicy {
    private CarplayFixPolicy() {}

    static final String PKG = "com.njda.adapter";
    static final String TARGET = "/system/app/ConnAdaptor/ConnAdaptor.apk";
    /** Where the copy lives. Deleting it, with the mount, gives the car its
     * factory service back. */
    static final String DIR = "/data/local/carplay-fix";
    static final String COPY = DIR + "/ConnAdaptor.apk";
    /** How /proc/self/mountinfo names our copy: relative to the /data mount. */
    static final String MOUNT_ROOT = "/local/carplay-fix/ConnAdaptor.apk";

    /** The factory file of version 1.4.8.260128023317. */
    static final String APK_SHA256 = "d9aa2c1e1b3100f32ecd82d2b34c7cd3c6ab445837fecdf0edbfb0999c28b541";
    static final String DEX = "classes2.dex";
    /** The lamp callback's call of notifyDayNight: invoke-virtual, 6 bytes. */
    static final int CALL_AT = 0x2c0a06;
    private static final byte[] CALL = {0x6e, 0x20, (byte) 0xf2, (byte) 0x8b, 0x21, 0x00};
    /** {@link #DEX} after the change, with its header sums made right again. */
    static final String DEX_PATCHED_SHA256 = "f7ccd8a8a8788bb5ab4d00fef0fb5481094883705bb341b01a3e5e36cb611ca4";

    static final String MOUNTED = "CPFIX_MOUNTED";
    static final String REMOVED = "CPFIX_REMOVED";
    static final String IS_ON = "CPFIX_IS_ON";
    static final String IS_OFF = "CPFIX_IS_OFF";

    /** Returns {@code dex} with the call replaced by three nops, and the
     * SHA-1 and Adler-32 of the dex header made right again. Throws when the
     * bytes are not the known ones, before or after. */
    static byte[] patchDex(byte[] dex) {
        if (dex == null || dex.length < CALL_AT + CALL.length) throw new IllegalArgumentException("not the known dex: size");
        for (int i = 0; i < CALL.length; i++)
            if (dex[CALL_AT + i] != CALL[i]) throw new IllegalArgumentException("not the known dex: call");
        byte[] out = dex.clone();
        for (int i = 0; i < CALL.length; i++) out[CALL_AT + i] = 0;
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            sha1.update(out, 32, out.length - 32);
            System.arraycopy(sha1.digest(), 0, out, 12, 20);
            Adler32 a = new Adler32();
            a.update(out, 12, out.length - 12);
            long sum = a.getValue();
            for (int i = 0; i < 4; i++) out[8 + i] = (byte) (sum >>> (8 * i));
            String got = hex(MessageDigest.getInstance("SHA-256").digest(out));
            if (!DEX_PATCHED_SHA256.equals(got)) throw new IllegalArgumentException("not the known dex: result " + got.substring(0, 12));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        return out;
    }

    private static String hex(byte[] d) {
        StringBuilder s = new StringBuilder(d.length * 2);
        for (byte b : d) s.append(String.format("%02x", b & 0xff));
        return s.toString();
    }

    // Removes every mount on TARGET, however many there are.
    private static String unmountLoop() {
        return "while grep -q ' " + TARGET + " ' /proc/self/mountinfo; do umount -l " + TARGET + " || break; done";
    }

    // The service comes back by itself (the car's apps are bound to it) and
    // then opens whatever file is at TARGET. Never `am force-stop` on a
    // com.njda package: that stops the car's sensors until a reboot.
    private static String restartService() {
        return "for p in $(pidof " + PKG + "); do kill -9 $p; done";
    }

    /** Moves our fresh copy into {@link #DIR}, mounts it over the original
     * and restarts the service. The copy gets the original's owner and
     * SELinux label. Prints {@link #MOUNTED} on success. */
    static String mountCommand(String staged) {
        if (!OemTextPolicy.validStaged(staged)) throw new IllegalArgumentException("refused: " + staged);
        return unmountLoop()
            + "; mkdir -p " + DIR + " && chmod 755 " + DIR
            + " && mv -f " + staged + " " + COPY
            + " && chown root:root " + COPY + " && chmod 644 " + COPY
            + " && chcon u:object_r:system_file:s0 " + COPY
            + " && mount -o bind " + COPY + " " + TARGET
            + " && { " + restartService() + "; echo " + MOUNTED + "; }";
    }

    /** Takes the mount away and deletes the copy. With {@code restart}, the
     * service is restarted when a mount was there, so it runs the factory
     * file at once; without, it keeps running what it has until it next
     * starts. Prints {@link #REMOVED} only when no mount is left. */
    static String unmountCommand(boolean restart) {
        String had = "grep -q ' " + TARGET + " ' /proc/self/mountinfo";
        return "m=0; " + had + " && m=1; " + unmountLoop() + "; rm -rf " + DIR
            + (restart ? "; if [ $m = 1 ]; then " + restartService() + "; fi" : "")
            + "; " + had + " || echo " + REMOVED;
    }

    /** Prints {@link #IS_ON} when our copy is mounted over the original now,
     * else {@link #IS_OFF}. */
    static String mountedCommand() {
        return "grep -q ' " + MOUNT_ROOT + " " + TARGET + " ' /proc/self/mountinfo && echo " + IS_ON
            + " || echo " + IS_OFF;
    }

    static boolean mounted(String out) { return out != null && out.contains(IS_ON); }
}
