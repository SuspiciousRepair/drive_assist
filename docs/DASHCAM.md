# Hardware Dashcam Architecture

Technical specification for the multi-camera hardware dashcam subsystem (modes **Off**, **Events** and **Continuous**), including video pipeline architecture, WebVTT telemetry sidecar generation, crash resilience mechanisms, storage lifecycle, and Home Assistant integration.

---

## 1. System Architecture & Components

The dashcam is implemented as a headless, privileged background service running inside `modehelper` (`android.uid.system`). It attaches directly to the vehicle's Extended View System (EVS) rendering engine without intermediate user-interface dependencies.

```text
┌──────────────────────────────────────────────────────────────┐
│ modehelper (android.uid.system)                              │
│                                                              │
│  ┌─────────────┐     IGraphicBufferProducer     ┌─────────┐  │
│  │  EvsClient  │ ─────────────────────────────> │ EVS HAL │  │
│  └──────┬──────┘                                └─────────┘  │
│         │ Surface                                            │
│         ▼                                                    │
│  ┌──────────────┐                                            │
│  │ DashRecorder │                                            │
│  └──────┬───────┘                                            │
│         │ FragmentedMp4 (1 fragment per key frame, synced)   │
│         ▼                                                    │
│    dash_*.mp4                                                │
│                                                              │
│  ┌─────────────┐   CarPropertyManager   ┌──────────────────┐ │
│  │  VttWriter  │ <───────────────────── │ Telemetry Poll   │ │
│  └──────┬──────┘                        └──────────────────┘ │
│         │ Cues (1 Hz)                                        │
│         ▼                                                    │
│    dash_*.vtt                                                │
└──────────────────────────────────────────────────────────────┘
```

### Core Components

* **`EvsClient.java`**: Interfaces with `bdstar.render.engine` over Binder, requesting the `dvr` function and supplying a surface.
* **`DashRecorder.java`**: Configures `MediaCodec`, receives raw video frames, writes each segment as a fragmented MP4 (`FragmentedMp4`), and handles file rotation.
* **`Vtt.java`**: Samples vehicle telemetry once per second and formats synchronized WebVTT subtitle tracks.
* **`DashReceiver.java`**: BroadcastReceiver handling external start/stop triggers and system lifecycle events.

### Control Interface

The recorder is controlled via explicit broadcast intents:

```bash
# Start continuous recording
am broadcast -a com.geely.modehelper.DASHCAM --es mode continuous --ei on 1

# Events-only mode (RAM pre-roll, writes only on triggers)
am broadcast -a com.geely.modehelper.DASHCAM --es mode events --ei on 2

# Stop recording
am broadcast -a com.geely.modehelper.DASHCAM --es mode off --ei on 0
```

### Cars It Runs On

The dashcam needs the car's four 360 cameras. ModeHelper does not guess: it
reads the car's equipment row (the bytes the factory wrote to say which
options this car has) and records only when the row reports the cameras.

* **Where the row comes from**: the car property `VENDOR_OFF_LINE_STATUS`
  (`561025077`), or the system property `sys.ecarx.local_config` when the
  first one answers with zeros.
* **The rule**: the 360-camera field (byte 27, bits 0-1) must be `2`. That is
  the value on the car where the dashcam is known to work. Any other value
  keeps the dashcam off.
* **Not read yet**: the dashcam stays off, and ModeHelper asks again every
  ten seconds until the car answers.
* **Result file**: `car.caps`, beside the `dashcam/` folder, holds
  `cameras=yes|no|unknown`, the whole row (`config`), and the fields `type`,
  `variant`, `avm`, `rvc`, `dvr`. Drive Assist reads it.
* **Other fields in the same file**: `aeb` (emergency braking, byte 37,
  bit 7), `ambient` (cabin ambient light, byte 30, bit 0) and `rhd`
  (steering wheel on the right, byte 13, bit 5), each `1` or `0`. `aeb=0`
  removes the AEB switch from **Settings → Drive** and stops ModeHelper
  from writing an AEB setting. `ambient=0` removes the ambient light from
  Home Assistant and makes the buttons use the theme's own colour. On first
  start (while **Config → Appearance → Driver side** is unset), `rhd=1` sets
  it to **Right** and `rhd=0` sets it to **Left**; the user can change it
  anytime (not yet checked on a real right-hand-drive car). In the car's
  factory table of 52
  trims, `aeb` and `ambient` are `1` exactly on the trims that have the 360
  cameras. `cameras=no` also removes the **Clips** card from the phone page.

When the dashcam is off for this reason, the Dashcam page shows a **Car
equipment** card in place of the recording settings. The same card is always
on **Settings → System**, and on the phone page as text you can copy. If the
answer is wrong for your car, send those lines in a GitHub issue: only one
car has confirmed what the values mean.

### Operational Lifecycle

1. **Auto-Start**: Triggers once on system boot after the first successful vehicle property read. Only on a car that reports the 360 cameras (see above).
2. **Recording Modes (`Off` · `Events` · `Continuous`)**:
   - **Off**: cameras and recorder are stopped (`state=stopped`). Nothing is buffered or saved.
   - **Continuous**: Records continuously in 5-minute segments across all vehicle states, except when **Park monitoring** is on. An automatic event does not make a separate clip: it only adds a cue to the open clip's subtitles (see section 3).
   - **Events**: Keeps the last **30 s** in RAM (`PreRoll`) with **zero continuous flash writes** (`state=standby`). A clip is written only on a trigger: the clip window (**6, 10 or 30 s**, `dashcam_buffer_s`, configurable in Config → Dashcam) of the pre-roll, then the same window after the trigger (plus 1 s). A manual recording takes the whole 30 s of pre-roll, with synchronized `.vtt` subtitles. The triggers:
     - **Motion / impact**, at 10 km/h or more, with tentative classifications (sharp bump, speed bump, sudden jolt, possible impact, hard deceleration) and side in the car's frame (`ImuHub`). Braking maneuvers (including short sharp brake stabs, braking over bumps or while turning, hard-stop nose-dive suspension rebound, and strong regen/AEB deceleration) are separated from impacts using 16 Hz pulse width, longitudinal jerk, CAN speed `dv/dt`, and drive power, while hard physical guardrails always preserve unmistakable high-G impacts.
     - **Emergency braking**, at 15 km/h or more with the brake pedal pressed (or strong regen / CAN AEB deceleration): a hard deceleration on the accelerometer, or the ESC emergency-stop hazard signal on CAN (`ESC_HAZActive`). It has its own switch in Config → Dashcam (on by default).
     - **Events inbox & on-device learning**: notable IMU and ESC events (along with a 3-second 16 Hz waveform snippet) are stored in `car.db` (`sensor_event`) rather than forcing an immediate Log/Dismiss prompt. From **Car Diary → Events** or **Config → Dashcam → Events**, the driver can inspect events, play matching clips, import any event into Car Diary (with a lossless 5 s trimmed clip), or label what actually happened in 1 tap (`Hard brake`, `Pothole / bump`, `Speed bump`, `Curb / scrape`, `Real impact`, `Normal driving`). Once 6 labeled examples exist, an interpretable on-device pattern learner adapts classifications to the car's suspension and roads while hard safety guardrails remain active.
     - **Parked motion**, only with **Park monitoring** on (below).
     - **Record** (floating panel, or the "Dashcam clip" action on a Climate card button or a finger gesture): a manual recording.
     In Park with Park monitoring off, Events mode pauses EVS + encoder after 30 s (`state=paused_park`) and resumes automatically when leaving Park.
     While **Valet Mode** is active, Events mode records continuously whenever the car is out of Park (and for 30 s after parking) in `_valet` clips so every maneuver is captured in full, and keeps the encoder and RAM pre-roll warm while awake in Park so leaving Park starts immediately with zero gap.
   - **Manual recording** (Record, also in Park): records until you tap again, for at most 30 minutes, or until the car goes off (`state=manual`, `manual_since`). Its clip (`_manual`) is held in `keep/`. Clips from automatic events are not held: they stay in the ring buffer like any other clip.
   - The CAN airbag crash output (`ACU_CrashOutputSts`) and the radar's AEB status and warning (`FRS_AEB_Status`, `FRS_AEB_WarningType`) are only logged (`CanSafetyMonitor`, logcat `can safety:`): nothing triggers on them yet.
   - Not car-tested: real impacts and real emergency braking.
   - **Park monitoring** (works **only while the car is awake** — car on, charging, or Parking Mode; cameras power off when the car sleeps): after 30 uninterrupted seconds in `PARK` the recorder writes nothing until something moves. The encoder keeps running; a hardware decoder turns one key frame a second back into a picture (`KeyframeMotion`), and `MotionGate` compares it with the scene it has learned. The last `N` s of video wait in memory (`PreRoll`).
   - On motion a clip named `dash_<time>_park` opens with that pre-roll and closes when it has been quiet for about 14 s. These are ordinary ring-buffer clips; nothing is held.
   - When the car leaves `PARK` the watch ends (within about 5 s: the helper reads the gear every 4 s) and in Continuous mode the pre-roll opens the ordinary clip that follows, so a drive starts a few seconds before the shift. A parked clip still open then is closed, and the drive gets its own clip.
   - The pre-roll never spans a sleep: frames more than 2 s apart are not one piece of video, and what was kept before is dropped.
   - If the decoder cannot start, or analyses none of 15 key frames in a row (`MotionStall`), the watch is given up until the car leaves `PARK` and the recorder writes continuously. A dead detector must never mean no recording.
3. **Close Before Sleep**: The unit suspends rather than shutting down. When the car goes off it first broadcasts `ACTION_SHUTDOWN_HU` (vendor) and the cameras stop at that moment; the screen goes off about three seconds later. On the first of these, or on CarPowerManager `SUSPEND_ENTER`, the open segment closes at once (a fragmented MP4 needs no key frame to end), and the next one starts at the first key frame when pictures return. `SHUTDOWN_ENTER` stops the recorder cleanly.
4. **Self-Restart**: If the recording loop stops on its own (EVS not ready, a codec error), ModeHelper restarts it while recording is wanted: at once, then after 30 s, 1, 2, 4, 8 and at most 10 minutes. Turning the dashcam off is never undone.
5. **Status File**: `dashcam/recorder.state` holds `state` (`recording`, `watching`, `standby`, `manual`, `paused_park`, `light` or `stopped`; `light` = dashcam Off, cameras on only so **Sun and cameras** can read the light, nothing written), the open segment's `stem`, a `beat` refreshed every 5 s, the last `error`, the recording `mode` (`off`, `events`, `continuous`), and `manual_since` (wall-clock ms) while a manual recording runs. Drive Assist reads it to show the live segment as recording and to refuse recovering it.
6. **Graceful Teardown**: Intercepts `Intent.ACTION_SHUTDOWN` to write the last fragment and the segment index before the process dies. `adb reboot` bypasses the framework shutdown, so it never sends this broadcast and always leaves the active segment as an orphan.

---

## 2. Video Pipeline & Storage Budget

The native EVS engine renders a composite 2x2 camera quad (front, rear, left mirror, right mirror) directly into the hardware encoder's input surface.

### Video Encoding Specifications

| Parameter | Configuration | Notes |
|---|---|---|
| **Resolution** | 1920 x 800 | 4 camera views in 2x2 layout (~960x400 per camera) |
| **Codec** | H.264 / AVC | `video/avc`, Baseline profile |
| **Bitrate** | 16.0 Mbps | Target only; no bitrate mode is set, so the encoder default applies |
| **Frame Rate** | 25.0 fps | Native EVS camera sensor stream rate |
| **Keyframe Interval** | 1.0 s (`IFRAME_SEC = 1`) | Enables fast seeking and bounds crash data loss |
| **Segment Length** | 300 seconds (5 min) | ~600 MB per segment (measured) |
| **Timestamp Model** | Monotonic segment elapsed | Eliminates EVS hardware timestamp jitter and muxer rejections |

### Storage Directory & Permissions

Video clips and subtitle sidecars are stored in Drive Assist's external files directory:

```text
/sdcard/Android/data/com.geely.drivemem/files/dashcam/
```

* On Android 9 (API 28), `modehelper` (running as `uid system`) writes directly to this path, while Drive Assist reads it with zero runtime storage permissions (`READ_EXTERNAL_STORAGE` is not required).
* Held clips protected from eviction are stored in `/files/dashcam/keep/`.

### Ring Buffer Budget Management

`DashRecorder.enforceBudget` runs on the close thread after each segment
closes, while the next one records; the live segment is never touched. The
logic is `SegmentFiles.repair` then `SegmentFiles.evict`:
1. A dead fragmented `.mp4.tmp` is repaired into a clip (see section 4). An
   older build's `.mp4.tmp` (no `moov`) is deleted once 10 minutes cold if a
   `.h264` beside it holds the same frames. Subtitles and thumbnails with no
   video left beside them are deleted once 10 minutes cold.
2. Every file in `dashcam/`, `keep/` and `diary_clips/` (the short Car Diary
   clips, beside `dashcam/`) counts against the budget (default
   **10 GB**, about 85 minutes at 16 Mbit/s; set from the Recordings panel).
3. Over budget, whole segments go oldest first: closed clips (`.mp4`) and
   orphans (a `.h264`, or a `.mp4.tmp` that could not be repaired,
   untouched for 10 minutes), each with all its sidecars.
4. Never evicted: anything in `keep/`, any clip with a `<stem>.hold`
   marker beside it, and the Car Diary clips in `diary_clips/` (a diary
   clip goes only when you delete its diary entry). All of them still
   count against the budget.

The clip list in Config shows the Car Diary clips too, under a **Diary**
chip, with Play and USB only.

A segment marked for keeping (Hold on a clip that is still recording; parked
motion never holds a clip) leaves a `<stem>.hold` marker. The recorder moves
that clip into `keep/` the moment the segment closes
(`SegmentFiles.keepIfHeld`).

---

## 3. WebVTT Telemetry Sidecar (`.vtt`)

Each video segment is accompanied by a synchronized WebVTT subtitle track, one short line a second. It holds only what tells how the car was driven (`SubtitleLine`).

### Sample Track

```webvtt
WEBVTT

00:00:00.000 --> 00:00:01.000
09:03:32 · 62 km/h · D · max 60

00:00:01.000 --> 00:00:02.000
09:03:33 · 49 km/h ↓↓ · D · -18 kW · BRAKE · max 60
```

### Data Schema & Sources

| Metric | Source | Property ID / Provider |
|---|---|---|
| **Time** | System clock | wall-clock time of the sample, `HH:mm:ss`. The date is the clip's name |
| **Speed** | VHAL | `291504647` (`PERF_VEHICLE_SPEED`, km/h) |
| **Speed change** | from the speed | `↑` rising or `↓` falling by 2 km/h a second or more; doubled (`↑↑`, `↓↓`) at 10 km/h a second or more, about 0.28 g. Nothing when steady |
| **Gear** | VHAL | `289408001` (`GEAR_SELECTION`: 1=N, 2=R, 4=P, 8=D) |
| **Power** | CAN or the OBD2 dongle, through Drive Assist | battery power in whole kW (the hub's `energy.power_kw`): `+12 kW` drawing, `-18 kW` regenerating. Only out of Park (`DashPower` to `PowerSignal`) |
| **Brake pedal** | CAN, through Drive Assist | `BRAKE` while the pedal switch is pressed (the hub's `can.brake`, `ESC_BrakePedalSwitchStatus`). Only while the CAN reader is live |
| **Speed limit** | VHAL | camera sign, then navigation limit, then navigation speed; only plausible values (5-200) |
| **Event cue** | Drive Assist / the recorder | for about 2.5 s after an event, the line ends with the event: `JOLT FRONT 0.9g` / `IMPACT FRONT 1.6g` (`FRONT`, `REAR`, `LEFT`, `RIGHT`), `BUMP 0.9g`, `EMERGENCY BRAKE 0.6g`, `EMERGENCY BRAKE (ESC)`, or `MANUAL` when a manual recording starts. An impact, jolt, bump or emergency brake cue ends with `CRUISE ON` when cruise control was on (the hub's `car.cruise`, 3 to 7) |

The arrow is the change of the speed, not a pedal. So `↓` also shows a
lift-off that slows the car by regeneration. There is no accelerator signal.

`BRAKE` is the pedal. The brake switch is on the CAN bus, which Drive Assist
reads, not the helper that records. Drive Assist passes the hub's `can.brake`
on with a broadcast (`DashBrake` to `BrakeSignal`): once when the pedal
changes, and again every 2 s while it is pressed. The helper believes
"pressed" for 5 s after it last heard it, so the line cannot go on saying
`BRAKE` if Drive Assist stops. A tap shorter than a second still reaches one
line. While the CAN reader is down (its status is in Config > System) there
is no `BRAKE` at all: the line cannot tell "not pressed" from "not known".

The outside temperature and the compass heading are no longer written, and
the recorder no longer runs the GPS (the heading was its only use there).
Coordinates are not written to the sidecar.

*Synchronization*: Video timestamps and cue times both come from the
segment's own clock (`SystemClock.uptimeMillis()` since the segment started),
not from encoder timestamps, so they stay in step. The file is flushed after
every cue, so a segment that never closes keeps all its telemetry.

---

## 4. Crash Resilience: Fragmented MP4

A normal MP4 keeps its index (`moov`) at the end, written only when the file
closes; a crash leaves nothing playable. The recorder therefore writes a
**fragmented MP4** (`FragmentedMp4`):

1. **Index first**: the `moov` is written at the start and describes no
   samples. The video follows as one `moof`+`mdat` fragment per key frame
   (one a second), each forced to storage as it is written. At every moment
   the `.mp4.tmp` is a playable video up to its last fragment. A crash or a
   power cut loses at most about one second. Each frame is written once.
2. **Seeking**: Android 9's `MPEG4Extractor` seeks a fragmented file only
   through a segment index (`sidx`) placed before the first fragment. Room
   for one is reserved after the `moov` (a `free` box). At close, the index
   and the total duration are filled in by scanning the fragment headers:
   small reads, no rewrite.
3. **Clean close**: the file is renamed `.mp4.tmp` -> `.mp4`, its subtitles
   `.vtt.tmp` -> `.vtt`, and a thumbnail is made.
4. **Self-repair**: a `.mp4.tmp` whose writer died (not the live segment, a
   minute cold) is repaired at the next ring-buffer pass: the torn last
   fragment is cut, the index is written, and it becomes a normal clip with
   its thumbnail (`SegmentFiles.repair`). There is nothing to recover by hand.

Checked on the car on 2026-09-26: a hard kill of the recorder mid-segment
left a file that was repaired into a 116 s clip with every frame decodable
and working seek.

### Older recordings (`.h264` orphans)

Builds before this change wrote a raw `.h264` beside a `MediaMuxer` file, and
a crash left an orphan `.h264`. Those are still handled:

* **In-app Recovery**: the Clips screen's **Recover** button remuxes an
  orphan's `.h264` into an `.mp4` without re-encoding, keeps its subtitles,
  and makes its thumbnail, in the separate `:cliprecovery` process. Android
  9's `MPEG4Writer` needs four-byte start codes (`00 00 00 01`) in both the
  samples and the SPS/PPS; `ClipRecovery.sample` and `ClipRecovery.csd`
  produce them.
* **Desktop Recovery**: `./tools/recover-dashcam.sh /path/to/dash_*.h264`
  (needs [FFmpeg](https://ffmpeg.org/)) writes `dash_….recovered.mp4` beside
  each orphan and never changes the source.

### Gallery State Representation

* **Active Recording**: Identified by recent mtime (<15 s). Displayed with an active indicator; deletion and playback actions are disabled.
* **Recoverable Crash Fragment** (older recordings only): an orphaned `.h264` file with no closed `.mp4` and not the live segment. Displayed with an "Unclosed / Recoverable" status and direct recovery/delete options.
* The live segment is named in `recorder.state`; it is always shown as recording, even if its files look cold.

---

## 5. Home Assistant Integration & Remote Access (planned, not implemented)

> [!NOTE]
> Nothing in this section exists in the code yet: there is no embedded HTTP
> server and no `drivemem/<vin>/dashcam/vtt` topic. It describes an intended
> design.

To prevent saturating Home Assistant server storage, video files remain on the vehicle's local ring buffer while metadata is offloaded over lightweight channels.

```text
Vehicle (IHU629G)                                Home Assistant
┌───────────────────────┐                        ┌────────────────────────┐
│ MqttReporter          │ ─── WebVTT Sidecar ──> │ File Sensor / Track    │
│                       │     (18 KB via MQTT)   │ (Searchable telemetry) │
│                       │                        │                        │
│ Embedded HTTP Server  │ <── HTTP GET Video ─── │ Browser Video Player   │
│ (Port 8080)           │     (Stream on demand) │ (<video> + <track>)    │
└───────────────────────┘                        └────────────────────────┘
```

1. **Lightweight Telemetry Sync**: Completed `.vtt` sidecars (~18 KB) are published to Home Assistant via MQTT topic `drivemem/<vin>/dashcam/vtt`.
2. **On-Demand Video Serving**: Drive Assist hosts a lightweight local HTTP daemon. When an operator selects a clip in Home Assistant, the browser streams video directly from the car over LAN/Wi-Fi.
3. **Network Gating**: Background offloading is permitted only when `AdbGate.isHome(ctx)` confirms connection to the driver's authenticated home Wi-Fi gateway.

---

## 6. Dashcam Gallery & Playback UI

The gallery is implemented as an embedded tab within `TelemetryActivity` (Settings/Config):

* **No Dedicated Activity Stack**: Embedded in the settings view to preserve system navigation bar behavior.
* **Clip Pinning (`keep/`)**: Operators can tap "Hold" to move clips to the protected directory, preventing automatic ring buffer eviction.
* **Custom WebVTT Rendering**: Android's native `MediaPlayer` does not render WebVTT subtitles directly. `ClipPlayerActivity` parses the `.vtt` sidecar and renders a custom HUD overlay matching Drive Assist styling.
