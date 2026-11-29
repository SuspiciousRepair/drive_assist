# Dashcam Events Mode, Event Triggers & Config Redesign

Status: Implemented, unit-tested, and verified live on the vehicle (`IHU629G`, 2026-11-28).

## Motivation

Today the 360° dashcam (`DashRecorder` in `modehelper`, see `docs/DASHCAM.md`)
is binary (**On / Off**): capturing an automatic Car Diary clip requires
continuous 16 Mbit/s recording to flash (~600 MB per 5-minute segment).
Meanwhile, `DashRecorder` already has an in-memory `PreRoll` ring buffer built
for Park monitoring that keeps recent GOPs in RAM with zero flash writes until
triggered.

Extending that RAM pre-roll to driving gives an **Events** mode that avoids
continuous flash wear, adds richer automatic and manual clip triggers, and
brings the Dashcam Config page (`TelemetryClipsSection`) in line with
`docs/STYLE-GUIDE.md`.

---

## Core Vocabulary (No Dueling Concepts)

Keep the two domains cleanly separated across every screen and string:

- **Dashcam** records **Clips** in one of three modes: **`Off`**, **`Events`**,
  or **`Continuous`**.
  - A trigger (impact, emergency brake, parked movement, or tapping **Save clip**)
    writes a labeled **Clip** to `dashcam/`.
- **Car Diary** is the car's ownership & damage logbook (**Incidents**,
  maintenance, noises).
  - Hard impacts (and optionally emergency braking) still queue a post-park
    Car Diary review banner; logging an incident attaches the matching Dashcam
    clip automatically via `DiaryClipTrimmer`.
  - Tapping **Save clip** manually saves a `Manual` clip without nagging Car
    Diary.

---

## 1. Recording Modes & Variable RAM Buffer (`modehelper` + `drivemem`)

### Three Modes

| Mode | Pref / Wire Value | Driving | Park (30 s settle) |
|---|---|---|---|
| **Off** | `"off"` (`0`) | EVS & encoder stopped | Stopped |
| **Events** | `"events"` (`2`) | EVS + encoder hot; last `N` s in RAM (`PreRoll`), **zero flash writes** until triggered | **Park monitoring ON:** `KeyframeMotion` writes `_park` clips while awake.<br>**Park monitoring OFF:** pause EVS + encoder after 30 s in Park (saves CPU/heat; auto-wakes when leaving Park — safe since automatic driving triggers require speed ≥ 10 km/h) |
| **Continuous** | `"continuous"` (`1`) | Continuous 5-minute segments (unchanged) | Continuous, or `KeyframeMotion` when Park monitoring is ON (unchanged) |

### Hardcoded Buffer Presets (`±6 s` or `±10 s`)

- Allowed presets: **`6 s`** (~12 MB RAM, ~12 s / ~24 MB clip) and **`10 s`**
  (~20 MB RAM, ~20 s / ~40 MB clip) — symmetric before and after the trigger.
- `PreRoll` gets a runtime `setSpanMs(long)` clamped to `{6_000L, 10_000L}`.
- Post-trigger write window = `bufferSec * 1000L` (+1 s margin for `ImuFilter`'s
  1 s window latency; back-to-back triggers extend the same segment, capped at
  `SEGMENT_MS`).
- Stored in `Prefs` (`dashcam_buffer_s`, default `6`) and sent to `modehelper`
  via `SET_MODE` (`dashcam_buffer_s`), synced in `HelperSync.pushRestored()`.

### IPC, State & Backward Compatibility

- **Prefs & Receiver**: `ModeHelperService` persists `dashcam_mode`
  (`"off" | "events" | "continuous"`), migrating from legacy `dashcam_on`
  (`true → "continuous"`, `false → "off"`) when absent. `DashReceiver` keeps
  accepting `on=0|1` and adds `mode` (or `on=2` for `"events"`).
- **Honest status file**: `RecorderState` writes `mode=<off|events|continuous>`,
  `state=<recording|manual|watching|standby|paused_park|stopped>`, and
  `manual_since=<ms>` (when a manual long recording is active). `Clips` reads
  live mode/state from `recorder.state` with `ASK_GRACE_MS` (`Clips.shownMode`),
  falling back cleanly when talking to an older `modehelper`.
- **Authenticated trigger broadcast**: `com.geely.modehelper.DASH_EVENT`
  carrying `tag` (e.g. `"manual"`, `"brake"`, `"jolt_front"`, `"jolt_bump"`),
  `ts_ms`, and `from` (`PendingIntent` sender-proof, reusing
  `BrakeSignal.fromDriveAssist()` so untrusted apps cannot spam disk writes).
- **Pure JVM policy**: Extract `RecordPolicy` in `modehelper` (matching
  `ParkedMonitorPolicy` and `MotionEventPolicy`) covering mode transitions,
  pre-roll standby, event trigger extension/cap, Park pause/resume, and
  `KeyframeMotion` interaction.

### Telemetry Subtitles (`.vtt`) on Every Clip

Every clip — **Events**, **Manual**, **Continuous**, and trimmed **Car Diary**
clips — carries synchronized WebVTT telemetry (`HH:mm:ss · speed · trend · gear
· BRAKE · speed limit`):

- **`DashRecorder` (Events & Manual clips)**:
  - `sample()` keeps refreshing `tele` at 1 Hz during RAM standby so every
    buffered `PreRoll` frame already carries its exact telemetry line and
    flushes synchronized `.vtt` cues from second `0` of the clip.
  - At the trigger second, stamp an event marker onto the subtitle line (e.g.
    `· IMPACT FRONT 1.1 g`, `· EMERGENCY BRAKE`, `· MANUAL`), so the exact
    moment and telemetry of the event appear right in `ClipPlayerActivity` and
    external players (VLC, etc.).
- **`DiaryClipTrimmer` (Car Diary trimmed clips)**:
  - Today `DiaryClipTrimmer` writes only `incident_<uuid>.mp4` and drops the
    `.vtt` sidecar. Add pure `trimVtt(srcVtt, dstVtt, basePtsUs, endUs)` using
    the exact sync-frame `basePts` from `trimMp4` so trimmed Diary clips play
    with full HUD subtitles in `ClipPlayerActivity` (which already auto-loads
    `<basename>.vtt`), clean up `.vtt` in `deleteClip()`, and copy `.vtt`
    alongside `.mp4` in `CsvExport` (matching `ClipExport`).

---

## 2. Event Classes & Impact Direction (`drivemem`)

### Impact / Jolt with General Direction

`ImuFilter` already calibrates the head unit into car axes (`+ax` forward,
`+ay` right, `+az` up).

- **Peak-vector tracking**: Alongside `peakX`, `peakY`, `peakZ`, track
  `(peakVecX, peakVecY, peakVecZ)` at the single sample with maximum linear
  acceleration magnitude `ax² + ay² + az²` inside each 1 s window (3 primitive
  floats, zero allocations), capturing the initial strike vector rather than
  rebound.
- **Direction classifier** (pure, unit-tested):
  - **Underbody / Bump** (`jolt_bump`): vertical dominant
    (`|az| ≥ 1.5 × √(ax² + ay²)`) or horizontal axis not yet calibrated
    (`!calXy`).
  - **Horizontal dominant** (`calXy == true`, mapping acceleration impulse to
    impact origin):
    - `-ax` dominant → **`Front`** (`jolt_front`)
    - `+ax` dominant → **`Rear`** (`jolt_rear`)
    - `+ay` dominant → **`Left`** (`jolt_left`)
    - `-ay` dominant → **`Right`** (`jolt_right`)
  - Verify horizontal `Left`/`Right` sign against a real logged turn in
    `imu-summary.tsv` on the car.
- Store direction in both the clip filename tag and `PendingJolt` /
  `diary_event.meta_json`.

### Emergency Braking

Two-layer design grounded in `third_party/roadcast/data/dbc.json`:

1. **Immediate (verified today on EX2)**: IMU + CAN brake panic-deceleration
   detector (`ax < -0.55 g` or `meanX < -0.45 g` while `can.brake == 1` and
   `speed > 15 km/h`, well above normal EX2 hard braking `~0.36 g`).
2. **CAN ECU signals (verify live before arming)**:
   - Frame `0x125` (already subscribed): `ESC_HAZActive` (1-bit ESC emergency
     stop hazard trigger).
   - Frame `0x1A2`: `FRS_AEB_Status` (3-bit) & `FRS_AEB_WarningType` (2-bit).
   - Frame `0x380`: `ACU_CrashOutputSts` (8-bit crash output — candidate for
     auto-save + auto-hold in `keep/` once idle `0` is confirmed).
   - First add passive logging + hub keys (`CanHub`, documented in
     `docs/HUB-DATA.md`) to confirm baseline/active enum values on a real drive
     before arming ECU triggers.

### Manual Long Recording (Start / Stop + Auto-Hold)

Designed for real-world moments like getting rear-ended and stepping out of the
car to talk to the other driver — where a 10-second post-tail is too short:

- **Tap once (Start)**: Sends authenticated `DASH_EVENT` with `action="manual_start"`.
  - Immediately flushes `PreRoll` (so the 6 s / 10 s *before* the tap is
    included!) into `dash_yyyyMMdd_HHmmss_manual.mp4`. If the recorder was
    paused in Park (or even in `Off` mode), starts recording right away.
  - **Stays recording continuously** even after shifting into Park and stepping
    out of the car (overrides Park pause and Park monitoring while the car
    stays awake).
  - **Auto-holds every segment** (`SegmentFiles.mark(dir, stem)` → moved into
    `keep/` on close) so the ring buffer can never evict it. Still rotates
    cleanly every 5 minutes (`SEGMENT_MS`) so each chunk stays safe and
    playable.
  - **Safety cap**: Auto-stops after 30 minutes (or on car sleep
    `ACTION_SHUTDOWN_HU` / `SUSPEND_ENTER`) so a forgotten toggle cannot fill
    storage indefinitely.
- **Tap again (Stop)**: Sends `action="manual_stop"` — closes the active
  `_manual` segment immediately, moves it into `keep/`, and returns
  `DashRecorder` to its configured mode (`Events` RAM standby, `Continuous`,
  or `Off`).
- **Quick clip still works naturally**: Tap to start, tap again 10–15 s later
  to stop and keep the held `_manual` clip.

### Left Sidebar Status Area Recording Icon

Rather than injecting into Geely's SystemUI status bar (`flag_status_icon_notification`),
recording status lives in Drive Assist's own top status cluster on the left sidebar
beside HA / ABRP / OBD2 (1 row for ≤ 3 active icons, balanced 2×2 grid for 4):

- **Hidden** while `Off` (or on cars without 360 cameras).
- **Red** while actively writing (`recording` or `manual`).
- **Accent** while armed in `Events` standby or parked motion watch; **dim** when
  `paused_park`.
- Tapping the status icon opens **Config → Dashcam** (`TelemetryActivity.SEC_CLIPS`).

---

## 3. UI Changes

### A. Left Dock Rail & Floating Panel (`ComfortActivity` + `OverlayService`)

- **Gather the 4 dock icons like CarPlay — no extra wrapper box**:
  - In `ComfortActivity.statusSidebar()`, tighten the vertical gap between
    Home, Stats, Diary, and CarPlay from `20 dp` to `10 dp` (icons `72 dp`,
    anchored slightly higher below the top status icons, without enclosing them
    in an extra nested card/box).
- **Dedicated Camera / Record toggle button**:
  - Sits in the freed lower space above a thin divider and `Style.cogButton`,
    `76×76 dp` circular touch target with a camera glyph.
  - Visible when the car has 360 cameras and the **Manual record button**
    setting is enabled (works in `Events`, `Continuous`, and can even start an
    emergency manual recording from `Off`).
  - **Idle**: clean camera icon. **While manual recording is active**: lights
    up with a bold red/amber stop icon (`■`) + subtle elapsed timer so you know
    at a glance it is recording & auto-held; tap again to stop and save into
    `keep/`.
- **Floating Overlay (`OverlayService`)**:
  - Mirror the same **Record / Stop** tile in the quick panel so drivers can
    start or stop a held manual recording even while CarPlay / Android Auto /
    Maps is full-screen.

### B. Dashcam Config Page Redesign (`TelemetryClipsSection`)

Two `ConfigCards` columns (760 dp each, following `docs/STYLE-GUIDE.md`):

- **Left Column — Card 1: Dashcam**
  - Header with **`(i)` info icon** (`R.drawable.ic_info_outline`, 44 dp touch
    target) opening an explanation dialog for **Off / Events / Continuous** and
    the Park monitoring awake requirement.
  - **3-pill mode selector**: `Off` · `Events` · `Continuous`.
  - **Live status row** from `recorder.state` (`Standby (RAM buffer)`,
    `Recording`, `Watching parked`, `Paused in Park`, `Stopped`, or error).
  - **Clip window stepper** (`ConfigCards.stepRow`): `± 6 s` / `± 10 s`
    (unit styled via `Style.UNIT_SCALE_ROW`), shown in `Events` mode.
- **Left Column — Card 2: Event Triggers** *(consolidated from Maintenance)*
  - **Impact / jolt sensitivity** stepper (`Off / Low / Medium / High` + g
    threshold) + existing Logged/Dismissed calibration feedback & suggestion
    button.
  - **Emergency braking** toggle + hint.
  - **Manual clip button** toggle (Left rail & Floating Panel) + hint.
- **Left Column — Card 3: Parking & Storage**
  - **Park monitoring** toggle + explicit awake caveat:
    *"Only while the car is awake. In Park, saves a clip on movement around the
    car. Once the car sleeps, cameras power off."*
  - **Storage limit stepper** (`ConfigCards.stepRow`, replacing the legacy
    `EditText` + `Save` button): presets `1, 2, 5, 10, 15, 20, 30, 50 GB`
    (number + dim `GB` unit via `Style.valueWithUnit`), saved immediately,
    tap value box for Park-gated custom GB (`1..500`).
  - **Storage usage bar** + `used · held · free` summary + **Copy held clips to
    USB (N)** button.
- **Config → Maintenance (`TelemetryDiarySection`)**:
  - Replace the duplicated Jolt card with a compact status/link row
    (*"Event detection: Medium (0.85 g) · Configure in Dashcam →"*) that jumps
    directly to Config → Dashcam.
  - On cars without 360 cameras (`CarCaps.blocksDashcam == true`), keep the
    Impact / jolt card on Maintenance so Car Diary jolt detection remains
    accessible.

### C. Labeled Clip Rows & Filters (`TelemetryClipsSection` + `Clips` + `PhonePages`)

Self-describing filename suffixes parsed by `Clips.Clip` (`Clip.Type` +
`Clip.Direction`) and rendered as color-coded pill badges in both the Car UI
and Phone Companion `/clips`:

| Filename Suffix | Badge Label | Color Role |
|---|---|---|
| `_brake` | `Emergency Brake` | Red / alert |
| `_jolt_front` / `_rear` / `_left` / `_right` | `Impact · Front` (etc.) | Amber / warning |
| `_jolt_bump` | `Bump · Underbody` | Amber / warning |
| `_jolt` | `Impact` | Amber / warning |
| `_manual` | `Manual` | Accent blue |
| `_park` | `Parked · Motion` | Cool blue / info |
| `_valet` | `Valet` | Muted purple |
| *(none)* | `Drive` | Subtle neutral |
| *(live `.mp4.tmp`)* | `● Recording` | Live red/accent |
| *(in `keep/`)* | `★` + accent outline | Existing held highlight |

Add filter chips above the clip list: **`All` · `Events` · `Parked` · `Held`**.

---

## 4. Implementation Phases & Verification

- **Phase 1 — ModeHelper Events Mode, Buffer & Subtitles**:
  `RecordPolicy` + unit tests, `PreRoll.setSpanMs`, `RecorderState` `mode=` /
  `standby` / `paused_park` / `manual`, `DashReceiver` + `ModeHelperService`
  `DASH_EVENT` authenticated receiver + Park pause when Park monitoring is off,
  event marker stamped into `.vtt` cues, `DiaryClipTrimmer.trimVtt` +
  `CsvExport` `.vtt` copy, `SegmentFiles` & `Clips` parsing + unit tests.
- **Phase 2 — Triggers, Direction, Manual Long Recording & Status Icon**:
  `ImuFilter` peak-vector + direction classifier + unit tests, IMU+CAN
  Emergency Braking detector (plus passive CAN logger for `ESC_HAZActive`,
  `FRS_AEB_Status`, `ACU_CrashOutputSts`), `ComfortActivity` gathered rail
  (no wrapper box) + Start/Stop camera button with elapsed timer,
  `OverlayService` Record/Stop tile, and the left sidebar status-area recording
  icon (`ComfortActivity` top status cluster).
- **Phase 3 — Dashcam Config Page, Clip Labels, Maintenance Link & Docs**:
  Redesigned `TelemetryClipsSection` with `(i)` dialog, steppers, usage bar,
  Park awake caveat, filter chips & color-coded clip badges; `PhonePages`
  badges; Maintenance link row; `HelperSync` backup/restore; 4 locales
  (`values`, `values-pt`, `values-es`, `values-th`); update `docs/DASHCAM.md`,
  `docs/DRIVER-GUIDE.md`, `docs/DRIVER-GUIDE.pt-BR.md`, and `docs/HUB-DATA.md`.
