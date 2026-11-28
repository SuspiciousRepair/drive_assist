# Geely / Drive Assist — Developer & Architecture Guide

This repository contains the source code for Drive Assist: the primary driver application (`drivemem/`), the privileged system helper (`modehelper/`), and the standalone setup installer (`installer/`).

The build toolchain (`sdk/`, `car-stubs/`) and keystore (`debug.ks`) can be resolved via `GEELY_TOOLS` or `build-env.sh`.

---

## Access & Security: ADB vs. In-App Privileges

### ADB runs as root (uid 0)
`adb shell` on this head unit connects directly as **uid 0 (root)**. The system runs an Android `user` build signed with **test-keys**, `ro.secure=0` and `ro.debuggable=1`. Commands executed over ADB do not need `su` escalation.

```bash
$ adb shell id
uid=0(root) gid=0(root) groups=0(root),1004(input),1007(log),1011(adb),... context=u:r:su:s0
```

> [!NOTE]
> `/system/xbin/su` is the AOSP form (`su [UID] [CMD]`), not `su -c CMD`. Because the ADB shell is already root, invoke commands directly.

### SELinux is Enforcing
Root over ADB does not grant Drive Assist in-app root. Under Enforcing SELinux, third-party application domains cannot transition into the `su` domain:
* **Workstation ADB commands** (inspecting `/proc`, `/sys`, modifying system settings) run as root without limitation.
* **Autonomous vehicle operations** inside the car must route through **`modehelper`** (platform-signed, `android.uid.system`, holding `INSTALL_PACKAGES`).

---

## Multi-Worktree Publishing Guard

`build.sh` protects against accidental OTA overwrites when multiple working trees or branches exist:

```bash
cd drivemem && ./build.sh     # compiles, verifies guard, then publishes
```

`build.sh` blocks publishing (not compilation) unless:
1. The integration branch is contained in `HEAD`.
2. The commit currently published on the server is contained in `HEAD`.

If the guard blocks a publish, it prints the missing commits and the exact `git merge <sha>` required.

* `NO_GUARD=1` overrides this protection when an overwrite is explicitly intended.
* `NO_DEPLOY=1` compiles without publishing (safe for rapid local iteration).

---

## Branching & Release Workflow (Public `next` -> Curated `master`)

* **`feat/*`, `fix/*`, `docs/*` (Public Feature Work)**: Branch from `next`,
  keep scope narrow, run `./tools/check-pii.sh --staged` before every push,
  and open PRs into `next`. A one-time `./tools/install-git-hooks.sh` setup
  adds the same guard to every push in this checkout.
* **`next` (Public Integration)**: Receives reviewed public feature/fix PRs and
  produces downloadable nightly candidate artifacts. Never deploys an OTA.
* **`release/vX.Y` (Public Stabilization)**: Cut from `next` when a version is
  feature-complete; only release-blocking fixes and validation work belong here.
* **`master` (Public Release)**: Tracks `origin/master`. Only clean, curated
  release commits and immutable version tags are pushed here.
* **To publish a new public release**:
  ```bash
  ./tools/check-docs.sh --report        # what the docs must cover
  ./tools/validate-release.sh release/vX.Y
  ./tools/push-release.sh vX.Y.Z "summary of changes" release/vX.Y
  ```
  Update the documents first: the list is in `docs/RELEASE-PROCESS.md`,
  "Documentation". A feature PR that adds a screen, a setting, something the
  app sends, or a hub key updates its guide in the same PR; the release only
  checks that nothing was missed.
  This creates a curated commit on `master` matching the validated release
  branch tree, adds an immutable tag, and pushes both to `origin`.

---

## Build System: Gradle & `build.sh`

`drivemem/` is a standard Gradle/AGP Android module (`src/main/java/com/geely/drivemem/`, `src/main/res/`, `src/main/AndroidManifest.xml`).

```bash
./gradlew :drivemem:assembleRelease   # compile + sign only (verify, iterate, test)
./gradlew test                        # unit tests (OdoStats, ChargeSession, CarDataHub, etc.)
```

### Full Release Pipeline (`build.sh`)
For release builds and deployment:
```bash
source ./build-env.sh                 # sets up JDK, Android SDK, and paths
cd drivemem && ./build.sh             # compile, verify guard, publish, and install
```

`build.sh` handles:
* Building both `drive_assist.apk` and the standalone `drive_assist_installer.apk`.
* Copying release artifacts and `changelog.txt` to the Home Assistant update directory (`/config/www/`).
* Retaining OTA announcement URLs on MQTT (`drivemem/<vin>/update/set`).
* Running `adb install -r` when a vehicle connection is active.

---

## Key Technical & Vehicle Safety Rules

### 1. Vehicle Safety & Park (`P`) Enforcement
* **Never show update modals while driving**: Update prompts and changelog modals must only appear when the vehicle is in Park (`CarState.isParked() == true`).
* If the vehicle shifts out of Park while an update or changelog dialog is displayed, that dialog is immediately dismissed. Other windows (for example the charge cost window) do not follow this rule.
* OTA installations are blocked while the vehicle is in motion.

### 2. Display Sizing (1920 x 1080 @ 1.0 Density)
* **1 dp = 1 px = 1 sp**: The dashboard display is **1920 x 1080 dp** (density 1.0).
* A phone is ~390 dp wide; this panel is nearly five phones wide and viewed from ~75 cm away.
* Type and interactive touch targets must be sized for vehicle viewing distances (e.g., 13sp is only ~1.8 mm tall on this panel and is illegible from the driver's seat).
* **A unit is always smaller and dimmer than its number** (kWh, kW, km, %, °, h/m, the currency symbol), on every screen and chart. Use the `Style` helpers listed in `docs/STYLE-GUIDE.md` ("Numbers and units"); never hand a view a plain `"4.2 kW"` string.

### 3. Application Lifecycle & Suspend
* **The head unit suspends rather than fully shutting down**: `BOOT_COMPLETED` does not fire on brief wakeups.
* `BootReceiver` listens for `MY_PACKAGE_REPLACED`.
* `ComfortActivity.onResume` invokes `scheduleWatchdog` and `ensureAll` to maintain telemetry service continuity.

### 4. Do Not Reboot the Head Unit
* `adb reboot` causes an abrupt audio pop through the vehicle speakers.
* To test startup receivers cleanly without rebooting:
  ```bash
  adb shell am broadcast -a android.intent.action.BOOT_COMPLETED -n com.geely.drivemem/.util.BootReceiver
  ```

### 5. Bluetooth OBD2 PIN Fix
* Optional, manual, not run by `install.sh`. `bt-pin-fix/apply-pin-1234.sh`
  makes the car see pairing PIN `"1234"` instead of the factory `"0000"` in
  `/system/etc/bluetooth/btDefSetting.json`, needed only to get an OBD2 dongle
  through initial pairing.
* **It does not write `/system`.** The script copies the car's own file to
  `/data/local/bt-pin/`, changes the PIN in the copy, gives it the original's
  SELinux label (`system_file`), and bind-mounts it over the original from the
  root adb shell (global mount namespace, where the Bluetooth daemon `gocsdk`
  runs). `revert-pin-0000.sh` unmounts it (in a loop) and deletes the copy.
  Both print the file the car now sees.
* **A reboot also removes the mount.**
  Uninstalling Drive Assist does not remove it; revert or reboot does.
* **You only need the PIN changed for the moment of pairing.** Android
  remembers a paired device by a stored bond key, not by the PIN, so the
  dongle stays paired after the PIN goes back to `0000`. Revert it right
  after pairing succeeds — don't leave it on `1234` indefinitely:
  ```bash
  bash ./bt-pin-fix/revert-pin-0000.sh
  ```
* Also revert it before vehicle dealer service, maintenance, or towing, in
  case it was left on. Re-apply afterwards if the dongle is still needed:
  ```bash
  bash ./bt-pin-fix/apply-pin-1234.sh
  ```
* Both scripts restart the Bluetooth service, as the old `/system` version
  did (`BT_RESTART=0` skips it). The mount itself is car-tested; a real
  pairing through the mount is not yet.
* ModeHelper's `BT_PAIR` with a `pin` other than `0000` now does the same by
  itself (`BtPinPair`, commands in `BtPinPolicy`): in Park only, it mounts the
  PIN file through the local root shell, restarts Bluetooth, pairs, waits up
  to 60 s, unmounts, and restarts Bluetooth again. A flag in its prefs makes a
  helper that died half-way take the mount off at its next start; Cleanup
  takes it off too. Not car-tested with a real pairing.
* The old `BT_PAIR` (bond request only), with the factory `0000` in place,
  failed on 2026-09-05: the platform answers `0000` first. It worked on
  2026-11-13 only together with the PIN change.

### 6. Updates & Network Caching
* CloudFlare caches `/local` files with a 31-day `max-age`. The `Updater` appends `?t=<timestamp>` to force edge-cache misses unless a versioned URL query is present.
* `update_last_url` is stored in SharedPreferences *before* delegating install to `modehelper` to avoid reinstall loops upon process restart.
* Every published build announces its update URL to MQTT (`drivemem/<vin>/update/set`), keeping the retained Home Assistant entity synchronized.

### 7. Car Data Goes Through the Hub First
* **The hub is the first option for any car data.** The hub is `CarActor`'s cache plus `EntityBus` (change-only delivery). A new source (CAN via roadcast, OBD2, a sensor) puts its values there (`registerPoll` or `inject`), and consumers (UI, MQTT/HA, ABRP, sessions) read the hub, not the source's own getters.
* **Why: the hub centralizes the reads.** Every value has one key, defined as a constant in one place (`CanHub`, `ObdHub`, `EnergyHub`, ...). To find the blast radius of a change, search for the key: that lists every reader. A source's own getters are kept package-private so nobody reads around the hub by accident.
* **What is available when** (every hub key, its source, its rate, and the conditions it needs) is in `docs/HUB-DATA.md`. Update that page in the same change as any new or changed hub key.
* **Choices between sources are made in the hub too**, once. Example: `EnergyHub` derives `energy.power_kw`, `energy.pack_v`, `energy.pack_a` and `energy.source` from CAN when it is live, else OBD2.
* **Care for the hub.** It runs every listener synchronously on one thread, so what goes in must be cheap: about one read per key every 2 s, values quantized so jitter does not republish, and polls registered only while the source is on (a short poll interval lowers `CarActor`'s master tick for everyone).
* **A direct path is allowed only where the hub cannot serve the consumer**: a rate it cannot take (10 Hz CAN samples), or a consumer that needs every sample rather than changes (`EnergyIntegrator` integrates each CAN and OBD2 reading). It then runs *in addition to* the hub keys, never instead of them.

---

## Screen Architecture

* **`ComfortActivity`** (`LAUNCHER`):
  * Three-column layout: Comfort Ruler / Climate, quick controls (Recirculation, Gate, Turbo), and Art panel.
  * Logic in `ComfortRuler.java`, styling in `Style.comfortRuler()`.
* **`TelemetryActivity`** (Gear icon):
  * MQTT broker settings, live console, diagnostic telemetry series, and theme selection.
* **Themes & Styles**:
  * Centralized in `Style.java`.
  * Dynamic themes load at `onCreate` via `Style.load(this)`.
  * Hidden *Noturno* theme activated via 8-step gesture sequence on the right third of the screen (`KonamiView`).
