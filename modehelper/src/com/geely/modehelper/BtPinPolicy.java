package com.geely.modehelper;

/** The pure part of {@link BtPinPair}: the root shell commands that show the
 * car's Bluetooth daemon another pairing PIN, and take it away, plus the
 * "is the pairing over" decision. No Android, so tools/verify.sh tests it on
 * the desktop.
 *
 * Same method as bt-pin-fix/apply-pin-1234.sh: a copy of the car's own
 * btDefSetting.json, with another pairingCode, is bind-mounted over the
 * original. The daemon that reads it (gocsdk) runs in the global mount
 * namespace, the same one the local root adb shell uses. Nothing under
 * /system is written; a reboot removes the mount. */
final class BtPinPolicy {
    private BtPinPolicy() {}

    static final String TARGET = "/system/etc/bluetooth/btDefSetting.json";
    /** Where the copy lives. Deleting it, with the mount, gives the car its
     * factory PIN back. */
    static final String DIR = "/data/local/bt-pin";
    static final String COPY = DIR + "/btDefSetting.json";
    /** The car's factory PIN. It answers this one by itself, before any app
     * is asked, so pairing a device with another PIN needs the mount. */
    static final String FACTORY_PIN = "0000";

    static final String MOUNTED = "BTPIN_MOUNTED";
    /** The file on the car is not the one we know (no single 0000 line). */
    static final String REFUSED = "BTPIN_REFUSED";
    static final String REMOVED = "BTPIN_REMOVED";

    /** BluetoothDevice.BOND_* (same values; no Android here). */
    static final int BOND_NONE = 10, BOND_BONDING = 11, BOND_BONDED = 12;

    /** A legacy Bluetooth PIN: 4 to 16 digits. Digits only, so it is safe
     * in the sed and grep below. */
    static boolean validPin(String pin) { return pin != null && pin.matches("[0-9]{4,16}"); }

    /** True when pairing with this PIN needs the mount. */
    static boolean needsMount(String pin) { return validPin(pin) && !FACTORY_PIN.equals(pin); }

    private static String line(String pin) { return "\"pairingCode\": \"" + pin + "\""; }

    // Removes every mount on TARGET, however many there are.
    private static String unmountLoop() {
        return "while grep -q ' " + TARGET + " ' /proc/self/mountinfo; do umount -l " + TARGET + " || break; done";
    }

    /** Makes the copy with {@code pin} from the car's own file and mounts it.
     * The copy gets the original's SELinux label, or the daemon is denied.
     * Prints {@link #MOUNTED} on success, {@link #REFUSED} when the car's
     * file does not have exactly one factory line. */
    static String mountCommand(String pin) {
        if (!needsMount(pin)) throw new IllegalArgumentException("refused: pin");
        String from = line(FACTORY_PIN), to = line(pin);
        return unmountLoop()
            + "; if [ \"$(grep -c '" + from + "' " + TARGET + ")\" != 1 ]; then echo " + REFUSED + "; exit 0; fi"
            + "; mkdir -p " + DIR + " && chmod 755 " + DIR
            + " && sed 's/" + from + "/" + to + "/' " + TARGET + " > " + COPY
            + " && chmod 644 " + COPY + " && chcon u:object_r:system_file:s0 " + COPY
            + " && [ \"$(grep -c '" + to + "' " + COPY + ")\" = 1 ]"
            + " && mount -o bind " + COPY + " " + TARGET + " && echo " + MOUNTED;
    }

    /** Takes the mount away and deletes the copy. Prints {@link #REMOVED}
     * only when no mount is left. */
    static String unmountCommand() {
        return unmountLoop() + "; rm -rf " + DIR
            + "; grep -q ' " + TARGET + " ' /proc/self/mountinfo || echo " + REMOVED;
    }

    /** The pairing's result from the device's bond state: TRUE bonded, FALSE
     * failed (back to NONE after it started), null still going. */
    static Boolean result(int state, boolean sawBonding) {
        if (state == BOND_BONDED) return Boolean.TRUE;
        if (state == BOND_NONE && sawBonding) return Boolean.FALSE;
        return null;
    }
}
