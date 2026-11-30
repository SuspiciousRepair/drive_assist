# Root ADB gives full access to your car's screen

**English** · [Português (Brasil)](ADB-ROOT-SAFETY.pt-BR.md)

> [!WARNING]
> Root ADB is an administrator shell on the vehicle head unit. Anyone who can
> reach it can run commands, install or replace apps, read stored data, use
> hardware exposed to Android, and change system files without a confirmation on
> the car screen.

This access is useful for installing and studying Drive Assist, but it is not a
normal consumer feature. Treat it like an unlocked computer that travels with
you and later connects to your home network.

## What an attacker could learn or change

Depending on the software and permissions on the head unit, access may expose:

- current and past locations, regular routes, and where the car is usually parked;
- battery, charging, speed, door, climate, and other vehicle readings;
- Wi-Fi names, network details, paired-device information, and app credentials;
- exterior camera streams and files stored by apps;
- the ability to install persistent software or keep the unit awake and drain
  the 12 V battery.

Root access to the infotainment unit does not automatically mean direct control
of steering or brakes. It still carries serious privacy, network, reliability,
and vehicle-interface risk.

## Know what the Drive Assist installer adds

A normal USB installation has four identifiable parts, plus three optional parts you add yourself:

| Name | Android package | Why it is there |
| :--- | :--- | :--- |
| Drive Assist | `com.geely.drivemem` | The dashboard, settings, statistics, and optional integrations you use. |
| ModeHelper | `com.geely.modehelper` | A small privileged companion used for supported system and vehicle operations. It has much greater access than an ordinary app. |
| Drive Assist Installer | `com.geely.installer` | Installs the two packages above, then removes itself when setup succeeds. It should not remain installed. |
| CAN reader (`roadcastd`) | Not an Android package | A small program that ModeHelper starts as root through the car's local ADB. It reads the car's CAN bus and never sends anything to it. It is always on while Drive Assist and ModeHelper are installed: there is no switch. **Settings → System** shows its status under **Car data (CAN)**. |
| Gesture reader (`da_gestures`) | Not an Android package | ModeHelper starts it only while **Multi-finger gestures** and **Also on other apps' screens** (**Settings → Gestures**) are both on. ModeHelper starts Drive Assist's own code as root through the car's local ADB (`app_process`, with Drive Assist's installed apk). It only reads the touchscreen, to see multi-finger gestures on other apps' screens, and tells Drive Assist which gesture it saw. It writes no file. It stops by itself when Drive Assist is updated, and ModeHelper starts it again. When you turn one of the two switches off, Drive Assist ignores the reader, and ModeHelper stops it the next time ADB is open. **Cleanup** or a reboot also stops it. You can check with `adb shell pidof da_gestures`. |
| Car app translations | Not an Android package | Only after you tap Install in **Settings → Integrations → Car app translations**. ModeHelper puts patched copies of the car's Energy, Wi-Fi and Settings apps in `/data/local/oem-i18n` and mounts them over the originals as root, through the car's local ADB. Only the apps' text differs. `/system` is not changed. Remove, or **Cleanup**, unmounts them and deletes the folder. You can check with `adb shell grep oem-i18n /proc/self/mountinfo`. |
| Bluetooth PIN mount | Not an Android package | Only while you pair a Bluetooth device that needs a PIN other than `0000`: `bt-pin-fix/apply-pin-1234.sh`, or ModeHelper's `BT_PAIR` command. A copy of `/system/etc/bluetooth/btDefSetting.json` with the other PIN, in `/data/local/bt-pin`, is mounted over the original as root. `/system` is not changed. `BT_PAIR` takes it off after the pairing; `bt-pin-fix/revert-pin-0000.sh`, **Cleanup** or a reboot also take it off. You can check with `adb shell grep bt-pin /proc/self/mountinfo`. |
| CarPlay night fix | Not an Android package | Only after you tap Turn on in **Settings → Integrations → CarPlay night fix**. ModeHelper makes a copy of the car's phone projection service (`/system/app/ConnAdaptor/ConnAdaptor.apk`) in `/data/local/carplay-fix`, with one call removed, and mounts it over the original as root, through the car's local ADB. It does this only when the car's file is the known version, and it checks the result. `/system` is not changed. Turn off, or **Cleanup**, unmounts it and deletes the folder; a crash of the service does the same. You can check with `adb shell grep carplay-fix /proc/self/mountinfo`. |
| Motion sensor wake | Not an Android package | Only when the head unit's motion sensor sends nothing while the car is out of Park (it can stay silent after the head unit sleeps). ModeHelper writes one number to `/sys/class/misc/scp/scp_reset` as root, through the car's local ADB: the kernel restarts the sensor chip and the sensor works again. At most once in five minutes. Nothing is stored, mounted or left running. `car-events.log` has a line for each one. |

The optional SysProbe engineering tool (`com.geely.sysprobe`) is not required for
normal use and is not part of the normal owner installation. If you did not
deliberately install a diagnostic tool, it should not be present.

In Drive Assist, open **Settings → System** to see the installed version and the
SHA-256 fingerprint of the running APK. Owners using ADB can also list these
packages:

```bash
adb shell pm list packages | grep 'com.geely'
```

Review the release notes before every update. An update should say whether it
adds another package, requests a new permission, changes a system file, or starts
a new network connection. Do not accept “install this APK” as a complete
explanation of what will be installed.

## Safer habits

1. Install APKs only from the official project release or build them from source.
   A familiar name and icon do not prove that an APK is safe.
2. Compare the APK's SHA-256 checksum with the published release value before
   installing it.
3. Keep network ADB off when you are not actively using it. ModeHelper opens it
   for 5 minutes after the head unit boots, keeps it open while the car is on
   the Wi-Fi you named as home, and closes it on a timer otherwise. Darkest
   mode, the CAN reader and the gesture reader also open it for a few seconds
   to do their root step, and close it again right after. **Keep ADB
   always on** (Settings → System) removes that timer: leave it off unless
   another app needs ADB. Check that ADB is off when you expect it to be.
4. Put the car on an isolated guest or IoT Wi-Fi network. Do not give the head
   unit open access to computers, storage devices, or other sensitive equipment.
5. Do not share screenshots that contain tokens, passwords, server addresses,
   Wi-Fi names, VINs, or precise location data.
6. Do not install modified APKs received through chats, file shares, or forums.

The [full vehicle software security guide](SECURITY-SAFETY.md) explains platform
keys, privileged permissions, APK repackaging, checksums, network isolation, and
the specific security findings for the IHU629G.
