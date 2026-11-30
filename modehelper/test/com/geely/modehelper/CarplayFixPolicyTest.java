package com.geely.modehelper;

import java.io.File;
import java.nio.file.Files;

/** Dependency-free test runner for {@link CarplayFixPolicy}.
 *
 * The car's file is not in this repo. With its path in the environment
 * variable CARPLAY_FIX_APK the real change is made and checked too. */
public final class CarplayFixPolicyTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static String refusal(byte[] dex) {
        try { CarplayFixPolicy.patchDex(dex); return null; }
        catch (IllegalArgumentException e) { return e.getMessage(); }
    }

    public static void main(String[] args) throws Exception {
        // The change is refused on anything but the known bytes.
        check(refusal(null).contains("size"), "no dex is refused");
        check(refusal(new byte[1000]).contains("size"), "a short dex is refused");
        byte[] other = new byte[CarplayFixPolicy.CALL_AT + 64];
        check(refusal(other).contains("call"), "a dex with other code at the place is refused");
        byte[] near = other.clone();
        byte[] call = {0x6e, 0x20, (byte) 0xf2, (byte) 0x8b, 0x21, 0x00};
        System.arraycopy(call, 0, near, CarplayFixPolicy.CALL_AT, call.length);
        check(refusal(near).contains("result"), "the right call in another dex is refused by the result check");
        check(near[CarplayFixPolicy.CALL_AT] == 0x6e, "the input is never changed");

        String m = CarplayFixPolicy.mountCommand("/data/user/0/com.geely.modehelper/files/carplay-fix-stage/ConnAdaptor.apk");
        check(m.startsWith("while grep -q ' /system/app/ConnAdaptor/ConnAdaptor.apk '"), "mount takes earlier mounts off first");
        check(m.contains("chcon u:object_r:system_file:s0 /data/local/carplay-fix/ConnAdaptor.apk"), "the copy gets the system label");
        check(m.contains("mount -o bind /data/local/carplay-fix/ConnAdaptor.apk /system/app/ConnAdaptor/ConnAdaptor.apk"),
            "the copy is mounted over the original");
        check(m.contains("kill -9") && m.contains("pidof com.njda.adapter"), "the service is restarted by its pid");
        check(m.endsWith("echo " + CarplayFixPolicy.MOUNTED + "; }"), "mount reports success last");
        check(m.indexOf("mount -o bind") < m.indexOf("kill -9"), "the restart comes after the mount");
        try {
            CarplayFixPolicy.mountCommand("/tmp/x.apk; reboot");
            check(false, "a staged file outside /data is refused");
        } catch (IllegalArgumentException expected) { }

        String u = CarplayFixPolicy.unmountCommand(true);
        check(u.contains("umount -l /system/app/ConnAdaptor/ConnAdaptor.apk"), "unmount");
        check(u.contains("rm -rf /data/local/carplay-fix"), "unmount deletes the copy");
        check(u.contains("if [ $m = 1 ]; then for p in $(pidof com.njda.adapter)"), "restart only when a mount was there");
        check(u.endsWith("|| echo " + CarplayFixPolicy.REMOVED), "removed only when no mount is left");
        check(!CarplayFixPolicy.unmountCommand(false).contains("kill"), "no restart when not asked");
        for (String c : new String[] {m, u})
            check(!c.contains("force-stop"), "never force-stop the car's service");

        check(CarplayFixPolicy.mountedCommand().contains(
            "' /local/carplay-fix/ConnAdaptor.apk /system/app/ConnAdaptor/ConnAdaptor.apk '"), "mounted looks for our copy only");
        check(CarplayFixPolicy.mounted(CarplayFixPolicy.IS_ON), "on");
        check(!CarplayFixPolicy.mounted(CarplayFixPolicy.IS_OFF) && !CarplayFixPolicy.mounted(null), "off");

        String real = System.getenv("CARPLAY_FIX_APK");
        if (real != null && !real.isEmpty()) {
            File apk = new File(real);
            check(CarplayFixPolicy.APK_SHA256.equals(OemTextPolicy.sha256(apk)), "the known factory file");
            byte[] dex = ApkRewrite.read(apk, CarplayFixPolicy.DEX);
            byte[] patched = CarplayFixPolicy.patchDex(dex);
            int diff = 0;
            for (int i = 0; i < dex.length; i++) if (dex[i] != patched[i]) diff++;
            check(diff <= 6 + 24, "only the call and the header sums differ: " + diff);
            File out = File.createTempFile("cpfix", ".apk");
            try {
                ApkRewrite.replace(apk, out, CarplayFixPolicy.DEX, patched);
                check(java.util.Arrays.equals(patched, ApkRewrite.read(out, CarplayFixPolicy.DEX)), "the copy holds the changed dex");
                check(refusal(ApkRewrite.read(out, CarplayFixPolicy.DEX)).contains("call"), "a copy is never changed twice");
                try (java.util.zip.ZipFile a = new java.util.zip.ZipFile(apk); java.util.zip.ZipFile b = new java.util.zip.ZipFile(out)) {
                    check(a.size() == b.size(), "same entries");
                    for (java.util.Enumeration<? extends java.util.zip.ZipEntry> en = a.entries(); en.hasMoreElements(); ) {
                        java.util.zip.ZipEntry e = en.nextElement();
                        if (e.getName().equals(CarplayFixPolicy.DEX)) continue;
                        check(e.getCrc() == b.getEntry(e.getName()).getCrc(), "unchanged: " + e.getName());
                    }
                }
                System.out.println("CarplayFixPolicyTest: real file OK, " + out.length() + " bytes");
            } finally {
                Files.deleteIfExists(out.toPath());
            }
        }
        System.out.println("CarplayFixPolicyTest OK");
    }
}
