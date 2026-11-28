package com.geely.modehelper;

/** Dependency-free test runner for {@link BtPinPolicy}. */
public final class BtPinPolicyTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static boolean refused(Runnable r) {
        try { r.run(); return false; } catch (IllegalArgumentException e) { return true; }
    }

    public static void main(String[] args) {
        check(BtPinPolicy.validPin("1234"), "4 digits pass");
        check(BtPinPolicy.validPin("1234567890123456"), "16 digits pass");
        check(!BtPinPolicy.validPin("123"), "3 digits are refused");
        check(!BtPinPolicy.validPin("12345678901234567"), "17 digits are refused");
        check(!BtPinPolicy.validPin("12a4"), "a letter is refused");
        check(!BtPinPolicy.validPin("1234/; reboot"), "shell text is refused");
        check(!BtPinPolicy.validPin(null), "no PIN is refused");

        check(BtPinPolicy.needsMount("1234"), "1234 needs the mount");
        check(!BtPinPolicy.needsMount("0000"), "the factory PIN needs no mount");
        check(!BtPinPolicy.needsMount(null), "no PIN needs no mount");
        check(!BtPinPolicy.needsMount("x"), "a bad PIN needs no mount");

        String m = BtPinPolicy.mountCommand("1234");
        check(m.startsWith("while grep -q ' /system/etc/bluetooth/btDefSetting.json '"),
            "mount takes earlier mounts off first");
        check(m.contains("grep -c '\"pairingCode\": \"0000\"' /system/etc/bluetooth/btDefSetting.json"),
            "mount checks the car's file has the factory line");
        check(m.contains("echo " + BtPinPolicy.REFUSED + "; exit 0"), "an unknown file is refused");
        check(m.contains("sed 's/\"pairingCode\": \"0000\"/\"pairingCode\": \"1234\"/' "
            + "/system/etc/bluetooth/btDefSetting.json > /data/local/bt-pin/btDefSetting.json"),
            "the copy is made from the car's own file");
        check(m.contains("chcon u:object_r:system_file:s0 /data/local/bt-pin/btDefSetting.json"),
            "the copy gets the original's label");
        check(m.contains("mount -o bind /data/local/bt-pin/btDefSetting.json /system/etc/bluetooth/btDefSetting.json"),
            "the copy is mounted over the original");
        check(m.endsWith("&& echo " + BtPinPolicy.MOUNTED), "success is printed last");
        check(m.indexOf("grep -c '\"pairingCode\": \"1234\"'") < m.indexOf("mount -o bind"),
            "the copy is checked before it is mounted");
        check(!m.contains("remount") && !m.contains(" > /system"), "nothing writes /system");

        check(refused(() -> BtPinPolicy.mountCommand("0000")), "mount refuses the factory PIN");
        check(refused(() -> BtPinPolicy.mountCommand("1'; rm -rf /; '")), "mount refuses shell text");
        check(refused(() -> BtPinPolicy.mountCommand(null)), "mount refuses no PIN");

        String u = BtPinPolicy.unmountCommand();
        check(u.startsWith("while grep -q ' /system/etc/bluetooth/btDefSetting.json '"), "unmount loops");
        check(u.contains("umount -l /system/etc/bluetooth/btDefSetting.json"), "unmount takes the mount off");
        check(u.contains("rm -rf /data/local/bt-pin;"), "unmount deletes the copy");
        check(u.endsWith("|| echo " + BtPinPolicy.REMOVED), "removed only when no mount is left");

        check(BtPinPolicy.result(BtPinPolicy.BOND_BONDED, false) == Boolean.TRUE, "bonded is done");
        check(BtPinPolicy.result(BtPinPolicy.BOND_NONE, true) == Boolean.FALSE, "back to none after bonding failed");
        check(BtPinPolicy.result(BtPinPolicy.BOND_NONE, false) == null, "none before bonding still waits");
        check(BtPinPolicy.result(BtPinPolicy.BOND_BONDING, true) == null, "bonding still waits");

        System.out.println("BtPinPolicyTest: OK");
    }
}
