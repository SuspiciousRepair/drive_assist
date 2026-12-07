# Install Drive Assist

This guide is for a Geely EX2 / Geometry E whose centre screen has already been
unlocked to install third-party apps. If your car still has its original locked
software, follow a trusted IHU629G unlocking guide first.

## Choose the easiest method for you

| What you have | Use this method |
| --- | --- |
| A USB drive and a file manager on the car | [One-file USB installer](#method-1-the-1-file-usb-drive-method-no-computer-needed--recommended) |
| A computer already connected to the car through ADB | [Automatic Wi-Fi script](#method-2-the-one-shot-wi-fi-script-installsh--fastest-via-terminal) |
| ADB AppControl on Windows | [Windows graphical method](#method-4-using-adb-appcontrol-windows-gui-alternative) |
| You develop or troubleshoot Android software | [Manual ADB commands](#method-3-direct-manual-adb-commands-step-by-step-reference) |

Most owners should use the first method. It uses one APK, installs both parts of
Drive Assist, opens the dashboard, and removes the temporary installer afterward.
The other sections are reference material; you do not need to read them first.

Before beginning, park the car, keep the head unit powered, and download APKs only
from the project's official release page.

---

## Technical background: why the installer adds two apps

Drive Assist employs a dual-package architecture to comply with Android 9 automotive security constraints:

| Package | APK File | Role & Privileges | Key Capabilities |
| :--- | :--- | :--- | :--- |
| **All-in-One Installer** | `drive_assist_installer.apk` | **Disposable Setup Wizard**<br>`android.uid.system` (UID 1000) | Bundles `modehelper.apk` and `drive_assist.apk` inside its assets. Performs silent background installation via Android `PackageInstaller`, starts services, launches the dashboard, and **automatically deletes itself**. |
| **Drive Assist** | `drive_assist.apk` (`com.geely.drivemem`) | **Main Driver UI**<br>Standard User UID (unprivileged) | 1920x1080 Comfort View touchscreen UI, Comfort Ruler HVAC, 14-day trip statistics, Home Assistant MQTT client & `/panel` WebView, ABRP telemetry streamer, and dashcam controls. |
| **ModeHelper** | `modehelper.apk` (`com.geely.modehelper`) | **Headless Companion**<br>`android.uid.system` (UID 1000) | Platform-signed system daemon. Automatically restores drive mode (`ECO`/`COMFORT`/`SPORT`) and creep mode upon vehicle start, manages network ADB security gates, handles silent OTA updates, and interfaces with hardware EVS cameras. |

```text
┌──────────────────────────────────────────────────────────┐
│                   Drive Assist (`drivemem`)              │
│       Standard UID • Full UI / WebView • MQTT Client     │
└──────────────┬────────────────────────────▲──────────────┘
               │ Broadcasts (Intents)       │ Status / Telemetry
               ▼                            │
┌───────────────────────────────────────────┴──────────────┐
│                    ModeHelper (`modehelper`)             │
│        `android.uid.system` (UID 1000) • Headless        │
├──────────────────────────────────────────────────────────┤
│  • Drive Mode & Regen Memory (`CarMode`)                 │
│  • Silent OTA Package Installer (`Installer`)            │
│  • Hardware Dashcam Engine (`DashRecorder`, `EvsClient`) │
│  • Network ADB & Privileged Wi-Fi Guard (`AdbControl`)   │
│  • Wi-Fi Keep-Alive & Throttling Bypass                  │
│  • Programmatic Bluetooth Pairing (`BtPairReceiver`)     │
└──────────────────────────────────────────────────────────┘
```

> [!NOTE]
> **Why are there two separate packages?**
> Android strictly forbids instantiating an Android `WebView` inside any process that shares `android.uid.system`. Attempting to load a WebView inside a system process triggers a fatal crash (`android.util.AndroidRuntimeException: Using WebView from more than one process at once with the same data directory is not supported`).
> 
> Because Drive Assist embeds an interactive Home Assistant WebView card (`PanelCardView`), UI rendering must run in a standard user UID (`com.geely.drivemem`). Conversely, privileged capabilities like silent package installation, secure settings manipulation, and reading VHAL properties require `android.uid.system` (`com.geely.modehelper`).
> 
> The **All-in-One Installer** (`drive_assist_installer.apk`) provides the best of both worlds: drivers only handle **one single file**. It provisions both packages with exact permissions and then uninstalls itself, leaving zero clutter in your application drawer.

---

## 🚀 Installation Methods

Choose the deployment workflow best suited to your equipment:

### Method 1: The 1-File USB Drive Method (No Computer Needed — Recommended)

This is the simplest standalone method for drivers who already have **Cx File Explorer** (or any Android file manager) installed on the head unit from the initial unlock process.

#### Prerequisites
* A standard USB flash drive formatted as **FAT32** or **exFAT**.
* The single installation file: **`drive_assist_installer.apk`** (downloaded from official releases or built locally via `./installer/build-installer.sh`).

#### Step-by-Step Instructions
1. **Copy File**: Copy `drive_assist_installer.apk` to the root of your USB flash drive.
2. **Connect to Car**: Plug the USB drive into the center console USB port of your Geely EX2.
3. **Open File Manager**: On the car's touchscreen, launch **Cx File Explorer** (or your preferred file manager).
4. **Locate & Install**:
   * Navigate to the USB storage directory.
   * Tap **`drive_assist_installer.apk`**.
   * When prompted by Android package installer, tap **Install**, then tap **Open**.
5. **Automated Setup Pipeline**:
   The **Drive Assist Setup** wizard opens in full-screen on the 1920x1080 display:
   * Extracts bundled `modehelper.apk` and `drive_assist.apk` from internal APK assets.
   * Silently commits both packages through Android `PackageInstaller` sessions.
   * ModeHelper receives `android.uid.system` (UID 1000) and platform permissions.
   * Starts `ModeHelperService` in the background.
   * Launches `ComfortActivity` (Drive Assist main UI) on the screen.
   * The installer invokes Android `DELETE_PACKAGES` to automatically uninstall itself, leaving zero leftover setup apps on your head unit.
6. **Verify**: Drive Assist Comfort View appears immediately on your dashboard.

---

### Method 2: The One-Shot Wi-Fi Script (`install.sh` — Fastest via Terminal)

If your laptop (macOS, Linux, or Windows with Git Bash) is on the same local Wi-Fi or phone hotspot as the vehicle:

#### Execution
1. Open a terminal in the repository root:
   ```bash
   cd ~/dev/geely/drive_assist
   ```
2. Run the automated installer with your car's IP address:
   ```bash
   ./install.sh <CAR_IP>
   ```
   *(Replace `<CAR_IP>` with the address shown in the car's Wi-Fi settings.)*

#### What the Script Executes Automatically
1. **ADB Connectivity**: Establishes connection to `<CAR_IP>:5555` and verifies target device model (`IHU629G`).
2. **Asset Resolution**: Checks for `drive_assist_installer.apk`. If found, installs and executes the wizard. If individual APKs are present (`drive_assist.apk` and `modehelper/modehelper.apk`), it installs both directly with `-r -g` flags.
3. **Service Initialization**: Starts the ModeHelper foreground daemon (`ModeHelperService`) and brings `ComfortActivity` to the foreground display.
4. **Completion**: Prints confirmation banner when Drive Assist is active on screen.

`install.sh` does **not** touch Bluetooth pairing or `/system`. An OBD2 adapter
is optional; Drive Assist works without one. The PIN workaround is a separate,
manual action only for a compatible dongle that cannot pair normally:

```bash
bt-pin-fix/apply-pin-1234.sh    # before pairing the dongle
bt-pin-fix/revert-pin-0000.sh   # right after pairing succeeds
```

> [!WARNING]
> **This is a system-wide change, not an installation step.** It mounts a
> copy of `/system/etc/bluetooth/btDefSetting.json` (kept in
> `/data/local/bt-pin/`) over the original. Nothing in `/system` changes, and
> a reboot removes the mount. Uninstalling Drive Assist does not remove it:
> run the revert script. While active, it changes the
> automatic PIN used for simple Bluetooth pairing for every device, not only the
> OBD2 adapter. Do it only while parked, disconnect/reconnect Bluetooth only
> when it will not interrupt a call or media session, and restore `0000`
> immediately after the intended dongle bonds.
>
> **You only need the PIN changed for the few minutes it takes to pair the
> dongle.** Once a Bluetooth device is paired, the car remembers it by a stored
> bond key, not by re-checking the PIN — so the PIN can go back to factory
> `0000` right after pairing succeeds, and the dongle stays paired. Don't leave
> the PIN on `1234` any longer than that.
>
> The scripts do not replace the file with a captured copy, and they write
> nothing under `/system`. `apply-pin-1234.sh` copies the car's own
> `btDefSetting.json` to `/data/local/bt-pin`, changes only the
> `pairingCode` line in the copy, and mounts the copy over the original. It
> stops and changes nothing if the car's file does not have exactly one
> `"pairingCode": "0000"` line. `revert-pin-0000.sh` only takes the mount off
> and deletes the copy; a reboot also takes the mount off.

---

### Method 3: Direct Manual ADB Commands (Step-by-Step Reference)

For complete control over each command line operation:

#### 1. Connect and Verify Target Hardware
```bash
# Connect over Wi-Fi
adb connect <CAR_IP>:5555

# Verify device model and display geometry
adb shell getprop ro.product.model       # Expected: IHU629G
adb shell wm size                        # Expected: Physical size: 1920x1080
adb shell wm density                     # Expected: Physical density: 160
```

#### 2. Option A — Install via Single Installer APK
```bash
# Install disposable setup wizard
adb install -r -g drive_assist_installer.apk

# Launch installer UI on dashboard
adb shell am start -n com.geely.installer/.InstallerActivity

# Or trigger headless background setup via broadcast
adb shell am broadcast -a com.geely.installer.INSTALL -n com.geely.installer/.InstallerReceiver
```

#### 3. Option B — Direct Dual-APK Installation
If installing individual pre-compiled APKs:
```bash
# Install system companion (UID 1000)
adb install -r -g modehelper/modehelper.apk

# Install main user application
adb install -r -g drivemem/build/outputs/apk/release/drive_assist.apk

# Start companion foreground service
adb shell am start-foreground-service com.geely.modehelper/.ModeHelperService

# Launch main application on dashboard
adb shell am start -n com.geely.drivemem/.ui.ComfortActivity
```

#### 4. Optional: Pair an OBD2 Adapter

Do not modify Bluetooth settings as part of normal installation. If a compatible
adapter fails because this IHU automatically sends `0000`, read the warning and
follow the one-time procedure in [Bluetooth OBD2 troubleshooting](#1-bluetooth-obd2-dongle-pairing-fails-unbond_reason_auth_failed).

#### 5. Extend Network ADB Auto-Off Window
By default, ModeHelper enforces a 15-minute auto-off timer for network ADB security. To extend the active debugging window during setup:
```bash
# Keep ADB open for 60 minutes
adb shell am broadcast -a com.geely.modehelper.SET_ADB --ez enable true --ei minutes 60
```

---

### Method 4: Using ADB AppControl (Windows GUI Alternative)

Drivers utilizing the Vietnamese community tool **ADB AppControl** on Windows:

1. Connect ADB AppControl to your vehicle address (`<CAR_IP>:5555`).
2. Select the **Install** tab.
3. Drag and drop `drive_assist_installer.apk` into the file queue.
4. Click **Install**.
5. Once installation finishes, tap **Drive Assist Setup** on your car's screen (or run `am start -n com.geely.installer/.InstallerActivity` in the ADB AppControl Console tab).
6. The setup wizard provisions both apps and self-removes automatically.

---

## 🔍 Verification & Post-Installation Health Check

Confirm that both packages are operating with appropriate privilege separation and background services are active:

### 1. Verify ModeHelper Privileges (UID 1000)
Run the following command over ADB:
```bash
adb shell dumpsys package com.geely.modehelper | grep -E "userId=|sharedUser|grantedPermissions"
```
**Expected Output:**
```text
userId=1000
sharedUser=SharedUserSetting{.../android.uid.system}
  android.permission.INSTALL_PACKAGES: granted=true
  android.permission.WRITE_SECURE_SETTINGS: granted=true
  android.permission.BLUETOOTH_PRIVILEGED: granted=true
```

### 2. Verify Drive Assist Package (Standard UID)
```bash
adb shell dumpsys package com.geely.drivemem | grep -E "userId=|sharedUser"
```
**Expected Output:**
```text
userId=10xxx   # Standard unprivileged application UID (NOT 1000)
```
*(Confirms that WebView initialization in `PanelCardView` will not trigger Android system UID crashes).*

### 3. Verify Active Background Services
```bash
adb shell dumpsys activity services com.geely.drivemem
adb shell dumpsys activity services com.geely.modehelper
```
Verify that `ModeHelperService`, `TelemetryService`, `OutTempService`, and `WifiIconService` are in the `ServiceRecord` list with active PIDs.

### 4. Test Live VHAL Communication
Execute a diagnostic VHAL probe broadcast:
```bash
adb shell am broadcast -a com.geely.modehelper.READPROP --es ids "289408001,557884279"
```
Inspect `logcat -s ModeHelper:I`:
```text
ModeHelper: rp: 289408001@0 = 4    # Selected gear: PARK (4)
ModeHelper: rp: 557884279@0 = 120  # Outdoor temperature: 20.0 °C
```

---

## 🛠️ Comprehensive Troubleshooting

### 1. Bluetooth OBD2 Dongle Pairing Fails (`UNBOND_REASON_AUTH_FAILED`)

#### Problem
The tested vLinker MC+ fails from the vehicle Bluetooth settings screen without
displaying a PIN entry prompt. Other ELM327-based adapters are untested and may
use a different pairing method or PIN.

#### Root Cause
In `/system/etc/bluetooth/btDefSetting.json`, the factory firmware hardcodes `"pairingCode": "0000"` for automated background pairing. Standard OBD2 dongles expect PIN `"1234"`. The vehicle automatically transmits `0000` without prompting the user, and the dongle immediately rejects the pairing request.

#### Optional workaround — Temporary PIN mount

Only use this while the car is parked and only after reading the warning above.
It is not needed for Drive Assist, ABRP, or an adapter that pairs normally.
```bash
./bt-pin-fix/apply-pin-1234.sh <CAR_IP>
```

The script does not write `/system`. It copies the car's own file, changes
`"0000"` to `"1234"` in the copy, gives the copy the same SELinux label as the
original, and bind-mounts it over the original. It stops with no change if the
file on the car does not have exactly one `"pairingCode": "0000"` line. It
prints the file the car sees at the end.

With the PIN mounted, start the pairing from the car's Bluetooth screen.

#### Optional workaround — One command through ModeHelper

If you know the adapter's address, ModeHelper can mount the PIN, pair, and
take the mount off in one command:
```bash
adb shell am broadcast -a com.geely.modehelper.BT_PAIR \
  --es addr "AA:BB:CC:DD:EE:FF" --es pin "1234" \
  -n com.geely.modehelper/.BtPairReceiver
```
With a PIN other than `"0000"`, ModeHelper does the whole job by itself, in
Park only: it mounts the PIN file with that PIN (the same way as the script),
restarts Bluetooth, pairs, waits up to 60 seconds, then takes the mount off and
restarts Bluetooth again. You do not need the scripts for this. The result is
in `adb logcat -s ModeHelper` (lines that start with `btpair:`). A device that
is already paired is left alone. Not car-tested with a real pairing.

Older ModeHelper versions only requested the bond. That alone, with the
factory `"0000"` PIN, did not pair the tested adapter: the car answers
`"0000"` first.

#### Manual system-file edits

They are deliberately not documented. A failed command can leave `/system`
writable, and a partial edit can damage the Bluetooth configuration.

#### Reverting to Factory Settings

Run this **right after pairing succeeds** — the dongle stays paired via its
own stored bond key, not the PIN, so there's no reason to leave the PIN
changed. It unmounts the copy and deletes it. A reboot also removes the
mount. Also run it before dealership visits, maintenance, or towing:
```bash
./bt-pin-fix/revert-pin-0000.sh <CAR_IP>
```

---

### 2. Network Gateway, Privileged Wi-Fi & ADB Auto-Off

#### Problem
Network ADB disconnects automatically after 15 minutes, or Dashcam background offloading does not execute when connected to Wi-Fi.

#### Root Cause
* **15-Minute Auto-Off Guard**: `AdbControl.java` in ModeHelper schedules an exact `AlarmManager.ELAPSED_REALTIME_WAKEUP` alarm to disable network ADB after 15 minutes to prevent unauthorized open ports on public networks.
* **Home Gateway Check**: `AdbGate.java` checks the DHCP gateway address (`DEFAULT_HOME_GW = ""`, opt-in via preference key `adb_home_gw`). Until you configure your home router's gateway IP (e.g. `192.168.1.1` or `10.0.0.1`), Drive Assist treats remote MQTT ADB requests as untrusted. <!-- pii: allow, generic example subnets -->

#### Solutions
1. **Configure Privileged Wi-Fi SSID**:
   Assign your home Wi-Fi SSID as the trusted network. When connected to this SSID, ModeHelper keeps ADB open indefinitely. It also keeps the head unit awake, but only while the car's Parking Mode is on, for the duration you picked in the car:
   ```bash
   adb shell am broadcast -a com.geely.modehelper.SET_TRUSTED_WIFI --es ssid "YourHomeWifiName"
   ```
   *(To clear trusted Wi-Fi, pass `--es ssid ""`)*.
2. **Extend ADB Auto-Off Window**:
   ```bash
   # Extend active session up to 120 minutes
   adb shell am broadcast -a com.geely.modehelper.SET_ADB --ez enable true --ei minutes 120
   ```
3. **Update Home Gateway in Preferences**:
   Configure `adb_home_gw` in `drivemem` preferences or use `./tools/configure-car.sh` to match your home router gateway.

---

### 3. Black Screen on ADB Screencap / Standby Shield Lock

#### Problem
Executing `adb exec-out screencap -p > screen.png` captures a 10.5 KB completely black image, or touchscreen input appears blocked while parked.

#### Root Cause
The IHU629G factory SystemUI contains `com.android.systemui.SheildLayerUtil`. When `Settings.System.getInt("set_back_light") == 0`, SystemUI displays an opaque top-level overlay (`showTouchShieldLayer`, window type 2059) to dim the screen and guard against accidental touches during standby or cleaning.

#### Solution
* **Dismiss Shield**:
  ```bash
  adb shell settings put system set_back_light 1
  ```
* **Restore Standby When Done**:
  ```bash
  adb shell settings put system set_back_light 0
  ```

---

### 4. ModeHelper Companion Service Terminated or Suspended

#### Problem
Drive modes are not automatically restored after waking the vehicle from deep sleep, or drive mode toggles in the UI report companion unavailable.

#### Solution
1. **Check Service Status**:
   ```bash
   adb shell dumpsys activity services com.geely.modehelper
   ```
2. **Restart Foreground Daemon**:
   ```bash
   adb shell am start-foreground-service com.geely.modehelper/.ModeHelperService
   ```
3. **Verify Boot Receiver Registration**:
   `ModeHelper` automatically starts on `android.intent.action.BOOT_COMPLETED`. Verify with:
   ```bash
   adb shell dumpsys package com.geely.modehelper | grep -A 5 "BootReceiver"
   ```

---

## 🎮 Daily Operation & Customization

Once installed, Drive Assist integrates naturally into your daily driving routine:

### 1. Comfort Ruler (HVAC Climate Automation)
![Drive Assist Comfort View](screenshots/comfort-view.png)
*Figure 1: Drive Assist Comfort View featuring the Comfort Ruler, real-time charging status, and HVAC toggles on the 1920x1080 display.*

* **Single Slider / Dual Tap**: Control cabin thermal comfort with large, driver-friendly touch targets.
* **One tap, one small change (`C10..0..W5`)**: The ruler has 10 cooling marks and 5 heating marks. Each tap goes to the next mark and changes one setting, so the fan never jumps. The first tap from off is always the gentlest mark.
* **No surprises**: A mark always does the same thing, in all weather. The ruler changes the climate only when you tap.
* **Quick Toggles**: Tap the windshield purge button to lower windows and flush hot air, or toggle cabin recirculation with a single touch.

### 2. Drive Mode & Creep Persistence
![Drive Assist Telemetry & Settings View](screenshots/telemetry-settings.png)
*Figure 2: Drive Assist Telemetry & Settings View displaying drive mode selectors (`ECO`, `COMFORT`, `SPORT`), regenerative braking levels, and integrations.*

* In factory firmware, the car forgets driver preferences and reverts to default mode on every power cycle.
* With Drive Assist, open the **Carro** tab in settings, select your preferred profile (`ECO`, `COMFORT`, or `SPORT`), and set **Creep Mode** (crawl on brake release).
* ModeHelper monitors the vehicle transmission state (`GEAR_PARK`). The moment the vehicle enters Park upon startup or wake, ModeHelper verifies the active VHAL mode and silently restores your saved profile.

### 3. Trip Statistics & Altimetry Dashboard
![Drive Assist Daily Statistics View](screenshots/daily-stats.png)
*Figure 3: Drive Assist's Daily Statistics view, showing the day's session log — drives, a charging session, and a Valet-mode interval — alongside the hourly distance-by-speed-bucket chart.*

* Tap the statistics icon in the left-rail dock (`(50, 548)`) to switch from the Comfort card grid to the Daily Statistics view.
* **14-Day Distance Chart**: Interactive bar chart powered by MPAndroidChart. Tap any bar or use `[◀ Ontem]` and `[Amanhã ▶]` to navigate history.
* **Cumulative Altimetry**: Displays noise-filtered cumulative climbing gain (**D+**), descent loss (**D-**), and net balance (**Saldo Líquido**). Correlate climbing with regeneration energy to evaluate route efficiency.
* **Session Log**: Review interleaved driving trips and charging events with energy consumed/added (`kWh`), average power (`kW`), and AC vs DC fast-charge detection.

### 4. Continuous Hardware Dashcam
* Interfaces directly with native automotive camera feeds (`bdstar.render.engine`).
* Encodes 1920x800 video at 25 FPS with hardware `MediaCodec` into 5-minute MP4 segments stored on internal storage (`/sdcard/Movies/dashcam/`).
* Generates synchronized WebVTT subtitle sidecars recording the time, the speed and whether it is rising or falling, the gear, and the speed limit once per second.
* **USB Export**: Plug in a USB flash drive and tap **Exportar Clipes** to back up recent driving footage without removing SD cards.

---

## ⚙️ Interactive CLI Customization (`configure-car.sh`)

Typing long passwords, MQTT URLs, and private tokens on a vehicle touchscreen is awkward. Drive Assist includes an interactive command-line configuration tool:

```bash
# Run interactive setup wizard over Wi-Fi
./tools/configure-car.sh <CAR_IP>
```

### Supported Remote Configuration Levers
* **MQTT Brokers**: Configures up to 3 fallback brokers with hostnames, ports, usernames, and passwords.
* **Mutual TLS (mTLS)**: Uploads client certificates and private keys securely to internal storage.
* **Home Assistant Telemetry**: Configures publish intervals (10s driving, 60s parked), auto-discovery prefix, and command acceptance switch.
* **ABRP Integration**: Prompts for generic user telemetry token and sets GPS position upload frequency.
* **Inspect Live Settings**: Inspect current head unit configuration anytime without making changes:
  ```bash
  ./tools/configure-car.sh --show <CAR_IP>
  ```

---

## 💾 Backup & Restore

A workshop visit, a factory reset, or deleting the app wipes Drive Assist:
settings, MQTT certificates, and every trip. The app keeps its own backup,
so you can get all of it back without a computer.

**Where:** Settings (gear) → **System** → **Backup**.

- **Password** sets your backup password, 6 characters or more. Backups are
  off until you set one. **Write it down.** After you delete the app, only
  this password opens your backups. If you lose it, nobody can open them.
- **Back up now** writes one locked backup file to the **USB stick** and to
  the **car storage**. With no password yet, it asks for one first.
- The app also backs up **by itself once a day**, while the car is in P. It
  keeps the 7 newest backups in each place.
- **Restore** lists the backups it finds. Pick one.
- A backup keeps **every setting** in the app. It does not keep an imported
  custom lock sound: after a restore, import it again.

**After you install the app again**, it finds the newest backup by itself
and asks *"Restore your backup?"*. Press **Restore** and type the backup
password.

Which backup survives what:

| Backup on | Delete the app | Workshop reset |
| --- | --- | --- |
| Car storage | ✅ stays | ❌ erased |
| USB stick | ✅ stays | ✅ stays (keep the stick in the car) |

**What a backup is:** one file, `Drive Assist/Backups/<date>.dabackup`.
Other apps on the car can read the USB stick and the car storage, so the file
is locked with your backup password (AES-256). Inside the lock:

| File | What it holds |
| --- | --- |
| `settings.json` | Your settings: MQTT, ABRP, music card, top bar icons, theme, drive modes, dashcam, OBD2 |
| `car.db` | Trips, charges and telemetry (SQLite) |
| `mqtt_client.p12`, `mqtt_ca.crt` | MQTT certificates, if you use them |

The app keeps a key made from your password, so the daily backup needs no
typing. Deleting the app deletes that key too. If you change the password,
new backups use the new one. Older backups still need the old one.

**What a restore does:**

1. Your settings change to the ones in the backup.
2. The trips in the backup are **added** to the trips on the car, so trips
   you drove after the wipe stay too. A trip is never added twice: if the
   car already has the trips of that backup, the trips are skipped.
3. The app restarts.

A backup from an older app version is updated to the current database
format first. A backup from a newer app version is refused: update the app
first. Restore runs only in P. Dashcam clips are not in the backup. Export
them to USB.

### Before a workshop visit or a factory reset

Do these steps in order. Then you lose no trips and no settings.

**Before the wipe:**

1. Put the USB stick in the car. A backup on the car storage only is erased
   by a workshop reset.
2. Put the car in P.
3. Go to Settings → **System** → **Backup** and press **Back up now**.
4. Read the message. It must say **USB stick**. If it says only
   *car storage*, the stick was not found: check it and back up again.
5. Make sure you know the backup password.
6. Export the dashcam clips you want to keep to USB. They are not in the
   backup.
7. Keep the USB stick. Do not let the workshop format it.

**After the wipe:**

1. Install Drive Assist again. Use the same version or a newer one.
2. Before you drive, look at the car clock. The date and time must be
   correct. If the clock is wrong, wait until it is correct. A wrong date
   can make the restore think the trips are already on the car, and then it
   skips them.
3. Put the USB stick in and put the car in P.
4. Open Drive Assist. It asks *"Restore your backup?"*. Press **Restore**
   and type the backup password.
5. Read the message after the restart. It must say how many trips were
   added. If it says *"The trips were already on the car"* after a wipe,
   stop and ask for help. Do not delete the backup file.

**Set these up again by hand** (they are not in the backup):

- the custom lock sound: import it again (Settings → **Doors** → **Lock sound**);
- the OBD2 dongle: pair it again (see *Bluetooth OBD2 Dongle Pairing Fails*
  above);
- phone access: scan the code on the car again with your phone.

**From a computer (optional):** `tools/car-backup.sh` runs the same backup
over ADB and also keeps the two APKs. It asks for the backup password only
when the app needs it. `tools/backup-open.sh` unlocks a backup file on the
computer (needs a JDK):

```bash
./tools/car-backup.sh <CAR_IP>                                  # to ~/drive-assist-backups/<date>/
./tools/car-backup.sh --restore ~/drive-assist-backups/<date> <CAR_IP>
./tools/backup-open.sh <date>.dabackup ./opened                 # asks the password
```

> [!WARNING]
> An unlocked backup (`./opened`) holds your MQTT password and your ABRP
> key in plain text. Delete it when you are done.

---

## 🧹 Remove Drive Assist (before a workshop visit)

**Where:** Settings (gear) → **System** → **Cleanup and removal…**

Cleanup removes **only our own things** and leaves the car looking the way a
workshop expects. It never touches another app you installed.

**Step 2 has two buttons** (each needs two taps):

| Button | What it does | When |
| --- | --- | --- |
| **Remove Drive Assist and its helper (keep ADB on)** | Stops the CAN reader and deletes its file, gives the car's own lock sound back, then uninstalls Drive Assist and ModeHelper. ADB stays on. | You keep working over ADB afterwards. |
| **Remove and close ADB (before a workshop visit)** | Same, and also turns ADB **off**. | Before a dealer, tow, or any outside access. |

The privileged steps (stopping the root CAN reader, the lock sound, the ADB
switch, the silent uninstall) are done by ModeHelper, so you need no computer.

**What it does NOT undo:** the deep root from recovery (`ro.secure=0`,
test-keys). That lives in the system image, not in our apps, so a deep
inspection can still see it. A normal dealer check sees ADB off and no
unknown apps, which is the point.

> [!IMPORTANT]
> **Back up first** (see Backup & Restore above). Removal wipes Drive
> Assist's settings and trips. The backup on your USB stick is how you get
> them back after you reinstall.

### Getting back in after you closed ADB

Closing ADB turns off the access Drive Assist and your computer use to reach
the car, and nothing is left on the car to re-open it — that is the point. To
install and use Drive Assist again, **unlock the car by the same means you
used the first time**, then reinstall and restore your backup.

---

## 📱 Phone access

Open a page on your phone to:

- download your trips and charges (CSV files for any spreadsheet),
- download your trip routes as GPX files (one trip or a whole day) for
  Google Earth, Google My Maps or any map app,
- download the newest backup, or restore a backup file from the phone,
- download dashcam clips,
- type long settings with the phone keyboard: MQTT address, user and
  password, the ABRP token, the update address.

**Where:** Settings (gear) → **System** → **Phone access**.

1. Put the car in **P**. The phone must be on the **same Wi-Fi** as the car.
2. Press **Show QR code** and scan it with the phone camera.
3. The page opens. The phone stays paired: next time, open the same address.

**When the page runs:**

| Mode | The page runs |
| --- | --- |
| **Off** (default) | Only while the QR code is on the car screen |
| **Auto** | Also while the car is on your home Wi-Fi (the one set under *Wi-Fi & ADB*), but not while **Sync with DriveCompanion** is on |
| **On** | Whenever the car is on a network |

In every mode it works only in **P**, and only for a phone that scanned the
QR code. **Forget paired phones** makes a new code: every phone must scan
again.

> [!WARNING]
> The page uses plain `http`. On your home Wi-Fi or the car hotspot this is
> fine. Do not use it on a public Wi-Fi: other people on that network could
> read what you type.

The car is slow, so the page only sends files. Clips download; they do not
play in the page. A restore from the phone restarts the app on the car, and
the car screen shows the result.

A restore from the phone does **not** change the ADB switches, the phone
access settings or the commands switch, and it does not store the backup
password. Use **Restore** on the car itself to bring those back.

---

## 🤝 Community Credits & Upstream References

Drive Assist builds upon reverse-engineering research conducted by the open-source automotive community:

1. **Jean na Estrada**: Brazilian community video tutorials ([YouTube Guide](https://youtu.be/T-77g9hn5LU)) documenting the OTA unlock procedure and factory recovery files for 1111 and 1114 firmware versions.
2. **4PDA Community**: Forum thread *«Автомобильное ГУ Geely EX2 IHU629G - Обсуждение»* for hardware analysis, recovery log inspection, and Flyme Auto architecture.
3. **XDA Developers Community**: Discovery of the dynamic engineering mode password calculation algorithm (`#*` + month+10 + day + hour).
4. **XeThongMinh.net**: Vietnamese automotive community tutorials on IHU629G unlocking and ADB AppControl deployment.
