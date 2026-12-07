# Parked Monitoring and Resilient Background Operation

Status (updated 2026-12-06): partly built. This began as a research draft;
the body below is still that draft. Built in `modehelper`: the default-off Park
monitoring switch (`ParkedMonitorPolicy`, 30 s settle, wired in
`ModeHelperService`), the motion gate (`KeyframeMotion`, `MotionGate`,
`CarEdgeZones`, `MotionEventPolicy`, `MotionStall`), the in-memory pre-roll
(`PreRoll`), and `_park` clips written by `DashRecorder`. Built in
`probes/visionprobe/`: an offline `yolo11n.onnx` labeller (`LabelService`) with
YOLO box decoding + NMS (`YoloDecoder`), per-camera proximity & car-edge
contact zones (`CameraZones`, `ZoneTracker`), class-agnostic localized
car-edge pixel-intrusion detection (`EdgeMotionMeter`), debug overlays
(`ZoneOverlay`), and `_valet.mp4` support. The second-consumer `dvr` analysis
tap in the body was dropped: motion now reads the dashcam's own key frames,
so the "simultaneous consumer" questions below no longer apply. Still open: graduating `visionprobe` into an optional standalone Vision Add-on
APK integrated with Drive Assist's `sensor_event` inbox (owner decision
2026-12-06: never bundle ONNX Runtime or vision models inside `drive_assist.apk`),
a local-network alert for an event, a 12 V cutoff and a maximum armed time for
parking mode, charging-session arming, and the energy and 12 V measurement.
Deep sleep stays out of scope.

Implementation note: a default-off **Park monitoring** switch
is now wired through Drive Assist to the normal privileged helper. When enabled,
the helper starts the metadata-only analysis tap after thirty continuous seconds
in Park and stops it immediately on disarm. The normal dashcam may already be
running, so the upcoming logged soak is intentionally a simultaneous-`dvr`
consumer test. It remains experimental: no inference, event clips, or deep-sleep
keepalive is enabled.

While armed, the recorder writes **only on motion** (owner decision
2026-09-27): the encoder keeps running for `KeyframeMotion`, the last 6 s wait
in memory (`PreRoll`), and an event opens a `_park` segment that starts with
that pre-roll and closes when the event ends. Nothing is held automatically --
auto-holding kept every parked clip at home (plants in front of the camera),
600 MB each, never evicted. `MotionGate` learns pixels that change on most
samples (leaves in the wind) and leaves them out.

Corrections from the car's clips of 2026-11-20: the pre-roll drops what it
holds across a sleep (frames more than 2 s apart); on leaving Park it opens
the ordinary clip that follows instead of being dropped, and a parked clip
still open is closed; a decoder that stops analysing (`MotionStall`, 15 key
frames) ends the watch until Park is left, and the recorder writes
continuously. Known and left as is: a light that comes on is recorded as
motion (the 90 % whole-picture rule cannot see a change in one of the four
cameras), and someone moving in one spot for more than about 4 s is learned
like leaves.

## Goal

Offer optional activity monitoring only while the vehicle is demonstrably
awake—in parking mode or while charging. It should capture useful evidence and
send a local-network alert without compromising the 12 V battery, privacy, or
factory camera behaviour. Deep-sleep operation is out of scope for the first
version.

## Product modes

1. **Driving / resume only (default).** Existing services recover after head
   unit resume, but camera capture and analytics are not retained while parked.
2. **Awake parking / charging monitoring.** Opt-in mode. After thirty
   uninterrupted seconds in Park, arm the motion gate; do not continuously
   record while idle. Run camera capture and CPU inference without attempting
   to defeat vehicle sleep; disarm immediately when Park is left or the awake
   state ends.
3. **Awake parking recording without detection.** An optional continuous or
   ring-buffer variant. It has simple semantics but higher storage and energy
   cost, so it should not be the first shipped mode.

The UI should show selected mode, camera status, last successful check-in,
current 12 V reading, and the exact reason a mode stopped.

## Architecture boundaries

- **Lifecycle controller:** A small persisted state machine owns transitions:
  `driving -> settling -> parked armed -> event capture -> battery protect ->
  stopped`. Persist state and transition generation before side effects so a
  killed process cannot re-arm after a deliberate stop.
- **App liveness:** Keep using foreground services, durable heartbeat, and the
  suspend-aware `ELAPSED_REALTIME_WAKEUP` watchdog. A watchdog may restart a
  failed service; it must not itself keep the car awake.
- **Network liveness:** Treat Wi-Fi, MQTT, and remote access independently.
  Reconnect with bounded backoff; queue alerts and clips locally rather than
  holding systems alive indefinitely for a network.
- **Camera/hardware liveness:** This is separate from Android liveness. First
  release runs only while the confirmed awake-state signal is true; do not use
  a wakelock to preserve EVS, camera power, or the render engine through
  suspend.
- **Safety controller:** One owner for 12 V, temperature, storage, and timeout
  gates; fail closed if readings are absent or stale.

## Activity detection

Implement in stages to control risk and power use:

1. **Safe analysis source.** Use the existing `dvr` composite supplied by
   `evsengine` (1920×800, 25 fps) as the only candidate analysis source. It is
   lower resolution than direct EVS's 5120×800 raw composite and, unlike direct
   EVS, is documented as safe alongside factory camera UI. Do not use direct
   EVS: it is single-client and preempts factory camera behaviour. First
   validate whether `dvr` can feed an analysis consumer and an encoder at once,
   or whether a tee/decoder is required.
2. **Cheap change gate.** Sample reduced-resolution `dvr` frames and calculate a
   per-quadrant frame-change score, masking static vehicle/body regions. Use a
   debounce window and minimum changed-area threshold before ML work.
3. **CPU object classification.** Run a small quantized on-device model only
   on gate-positive frames—for example person, vehicle, and animal. Start at
   1–2 fps and establish a measured CPU and thermal budget. Record confidence,
   class, camera quadrant, and timestamp; retain the clip as the source of
   truth.
4. **Event policy.** Retain a small reduced-resolution pre-event ring in
   memory. On a qualifying detection, retain that preview evidence and begin
   or promote DVR recording for the continuing event. The exact path depends on
   the result of the safe-consumer test: a simultaneous `dvr` tee permits an
   encoded pre-roll; an attach switch preserves only the reduced-resolution
   pre-roll. Extend while activity persists, apply cooldown and deduplication,
   create a thumbnail, and publish a local alert. Detections are probabilistic,
   never a security guarantee.

The `dvr` feed is a 2×2 composite, so each camera quadrant is about 960×400.
It is suitable for a gate and conservative nearby-object classifier, not
reliable distant, small, or low-light identification. The gate should downscale
its own analysis copy; per-camera cropping and model evaluation are explicit
   quality gates.

   A gate pulse is not itself a clip boundary. Merge repeated pulses into one
   event and finish only after a conservative quiet tail; this prevents
   changing light or an intermittently visible person from creating a clip
   storm.

## Power, safety, and privacy gates

- Require thirty uninterrupted seconds in Park, a verified stationary state,
  and confirmed awake parking-mode or charging state before arming. Disarm
  immediately if Park is left, state ends, is stale, or becomes unavailable.
- Do not equate door lock with vehicle power state. Lock state may be an extra
  user policy condition, not the primary lifecycle signal.
- Enforce configurable maximum armed duration and a hard 12 V low-voltage
  cutoff with hysteresis. Persist the stop reason and require a safe recovery
  condition.
- Begin with conservative low-rate capture and inference; increase briefly
  only after motion. Measure full-session energy use, not just CPU percentage.
- Maintain storage quota, rolling retention, atomic clip finalisation, and
  recovery for interrupted recording.
- Keep clips on-device by default. Remote access and alerts must be opt-in,
  authenticated, encrypted, and restricted to a trusted local network or
  explicitly configured private tunnel.

## Validation milestones

### Current on-car evidence

- An attended, isolated `dvr` analysis attachment was accepted at 1920×800 and
  delivered 111 reduced analysis samples at approximately 1.94–2.13 fps.
  The observer kept the factory 360° camera application visible throughout and
  reported no glitch.
- The `ImageReader`'s three full-resolution RGBA buffers account for roughly
  21 MB of graphics allocation (about 29 MB process PSS in the short run).
  No images, clips, or classifier outputs were written.
- A first longer run was intentionally invalidated when the existing core
  service watchdog restarted the normal recorder after its heartbeat became
  stale. The attended diagnostic now refreshes that heartbeat only while it is
  actively isolating the test; a forced watchdog check confirmed no restart.
- Compatibility is therefore provisionally passed. The energy/thermal/12 V
  budget is not passed: it still requires a separate attended 15-minute run,
  with vehicle voltage and temperature readings recorded, before any automatic
  runtime path is enabled.

1. **Awake-state and consumer characterisation:** Identify and validate
   authoritative parking-mode and charging signals. With explicit on-car
   approval, test whether `dvr` supports simultaneous consumers without
   disrupting factory camera UI; log frame delivery, DVR start latency, process
   survival, Wi-Fi, CPU load/temperature, and 12 V voltage for 15 min, 2 h,
   and a full charging session. Verify clean disarm at state exit.
2. **Non-interference:** Prove the DVR path does not preempt or degrade reverse
   camera and factory surround-view operation.
3. **Energy budget:** Compare baseline, foreground-service-only, low-rate
   frame gate, and gated object detection. Define a measured voltage/time
   budget before extended operation.
4. **Detection quality:** Test day/night, rain, headlights, pedestrians,
   cyclists, passing traffic, shadows, and static scenes. Track false alerts
   and missed events by camera quadrant.
5. **Failure injection:** Force process death, network loss, camera errors,
   low storage, stale voltage values, and state transitions. Confirm safe
   disarm, clip integrity, and no uncontrolled restart loops.
6. **Limited pilot:** Default disabled; expose diagnostics and logs before any
   broad enablement.

## Hardware feasibility assessment

The existing evidence supports a feasible awake-state prototype, not a promise
of reliable overnight or deep-sleep object detection:

- The current camera path delivers a hardware-produced 1920×800, 25 fps DVR
  composite and already feeds a hardware H.264 encoder. It is the safe source
  for both analysis and capture. Whether it can supply both consumers at once
  is not yet documented and must be proven before feature design depends on it.
- No in-repository evidence establishes an NPU or GPU inference API. CPU
  inference on sparse, gate-positive frames is the intended first approach;
  benchmark it before selecting another accelerator or model.
- The decisive first-release dependency is an authoritative signal that the
  parking-mode or charging session remains awake. EVS/render-engine availability
  is tested only in that state. Deep-sleep camera operation stays out of scope.

## Explicit non-goals for first iteration

- No continuous 25 fps ML inference.
- No attempt to prevent deep sleep using indefinite wakelocks.
- No vehicle-control actions from detections.
- No cloud account or mandatory upload.
- No claim that this is a certified security system.

## Per-camera proximity & car-edge contact fence (Option B)

Because the EX2 `dvr` feed is a fixed-mount 2×2 fisheye composite (view `0`
left mirror, `1` right mirror, `2` front grille, `3` rear tailgate), the
vehicle's own bumpers, door sills, and wheel arches sit along a stable curved
silhouette at the bottom of each rotated view.

### Implemented design

- **Normalized per-view geometry (`CameraZones` in `probes/visionprobe/`,
  mirrored in `CarEdgeZones` in `modehelper/`):** 11-knot piecewise-linear
  car-body silhouette curves `bodyY(view, u)` defined in active-view upright
  coordinates `(u, v) ∈ [0, 1]²` (independent of YOLO letterbox padding, and
  mapped with 180° rotation onto `modehelper`'s raw 480×200 `dvr` luma frames).
- **Tight contact fence (`contact`, immediate 1-keyframe trigger):** catches
  brief touches, grazes, bag brushes, or door dings that do not linger or trip
  a shock sensor. Evaluates all human/rider/vehicle classes (`person`,
  `bicycle`, `motorcycle`, `car`, `bus`, `truck`, rejecting low-confidence
  full-frame ego-car wrap boxes) against the curved band hugging the body arc.
- **Class-agnostic localized car-edge pixel intrusion (`EdgeMotionMeter`):**
  divides each view's tight contact strip into 8 horizontal bins with
  per-sample flicker learning (`NOISY = 100`) so a localized hand, bag, door
  edge, or shopping cart fires immediately even when extreme fisheye warp
  lowers YOLO confidence, while wind-blown foliage and whole-frame exposure
  jumps are suppressed.
- **Outer proximity band (`proximity`, dwell-filtered `>= 2` keyframes):**
  checks `person` foot anchors (`bottom-center`) across consecutive keyframes
  to reject casual passersby while flagging someone lingering too close.
- **Valet clips (`_valet.mp4`) & moving-car guard:** `LabelService` scans both
  `dash_*_park.mp4` and `dash_*_valet.mp4` and checks multi-view outer-scene
  change (`EdgeMotionMeter.isCarMoving`) across all four cameras per keyframe;
  when the vehicle itself is rolling or turning, raw pixel-diff intrusion is
  suppressed so driving motion does not false-trigger.
- **Lightweight `modehelper` awareness:** `KeyframeMotion` constructs
  `MotionGate.withDvrZones(480, 200, true)` using a precomputed `byte[]` mask
  to skip static ego-car body pixels (headlight/cloud reflections on bumper,
  doors, and plate recess) and report peak per-view car-edge change counts
  (`edgeView`, `edgeChangedPixels`) with zero extra runtime CPU cost.

### Offline validation findings

Auditing `yolo11n.onnx` + `YoloDecoder` + `CameraZones` across 55 saved real
EX2 parked shots spanning all four cameras (`v0` left: 5, `v1` right: 4, `v2`
front: 14, `v3` rear: 32) gave:

- **27 `none`, 11 `proximity`, 17 `contact`**: distant driveway/gate walkers
  and adjacent-bay vehicles stayed `none`; bay walk-bys landed in `proximity`
  (without empty-corner false `contact` on diagonally tilted fisheye boxes);
  close bumper/door/charge-port approaches landed cleanly in `contact`.
- **Edge cases identified and addressed:**
  - Low-confidence full-frame `car` boxes wrapping our own visible fender in
    tight parking garages were eliminated by rejecting `car`/`bus`/`truck`
    boxes spanning `>= 88%` width down to `v2 >= 0.94` below `0.70` score.
  - Low-light YOLO `person` hallucinations on static background objects near
    dark rear corners appeared in single-frame offline audits; on multi-frame
    clips, real-car logging should verify how often static background boxes
    recur and whether static-box suppression across keyframes is warranted.

### Next car-test criteria

1. Build and install updated `visionprobe` (`probes/visionprobe/build-visionprobe.sh`
   and `install-visionprobe.sh`) on the head unit; run across several normal
   parked sessions and at least one valet session (`_valet.mp4`).
2. Visually audit overlay `shots/` and `labels.jsonl` telemetry (`zone`,
   `zone_reason`, `zone_class`, `dwell_frames`, `edge_motion`, `edge_peak_bin`,
   `moving_keyframes`) across daylight, night, rain, and tight parking bays:
   - Deliberate close approach / light touch / bag brush against each side
     must register `contact` on the first keyframe (`contact_box`,
     `contact_edge_motion`, or `contact_edge_intrusion`).
   - Casual passersby walking past front, rear, or adjacent bay must remain
     `none` (or `proximity` only when lingering `>= 2 s`).
   - Driving segments inside `_valet.mp4` must show `moving_keyframes > 0`
     with zero raw pixel-diff false triggers, while stationary valet touches
     still register `contact`.
3. Verify on-device `infer_ms` and `fill_ms` remain within the existing CPU
   budget and check `ModeHelper` logs for `car-edge activity on view X` on
   real parked motion events without regressing clip recording or recall.
4. Track low-light static background false positives over a multi-night soak
   before wiring any user-facing notification or MQTT alert.

## Packaging & integration architecture: optional Vision Add-on APK

**Owner decision (2026-12-06):** Vision / camera-fence analysis will ship as an
optional standalone add-on APK (graduated from `probes/visionprobe/`), **never
bundled into `drive_assist.apk`**.

### Why a separate add-on instead of bundling

- **Base APK stays small (~3.3 MB):** Drivers who do not enable parked vision
  never download ONNX Runtime native libraries or `yolo11n.onnx` (~25–30 MB),
  keeping OTA updates fast over car Wi-Fi.
- **Process & memory isolation:** MediaCodec keyframe decoding and ONNX CPU
  inference stay in their own background process (`THREAD_PRIORITY_BACKGROUND`).
  An OOM kill, decoder hiccup, or thermal throttle in vision analysis cannot
  affect `drivemem` (telemetry, CAN, charging, Car Diary) or `modehelper`
  (dashcam recording).
- **Clean dependency & license boundary:** Keeps ML runtime binaries, model
  artifacts, and optional model updates completely decoupled from the core app's
  build and release cycle.

### Integration contract with Drive Assist

1. **Optional discovery & UI:**
   - Drive Assist detects whether the Vision Add-on package is installed (same
     pattern as `modehelper`).
   - Under Dashcam → Parked monitoring settings, Drive Assist surfaces a
     **Vision Add-on** row showing connection state (`Not installed` / `Active`,
     last clip analyzed, and enable/disable toggle) — zero clutter when absent.
2. **Authenticated event handoff into `sensor_event`:**
   - When the add-on finishes analyzing a settled `_park.mp4` or `_valet.mp4`
     clip and detects a `contact` or `proximity` breach, it sends a structured
     event to Drive Assist (authenticated with the same `PendingIntent`
     sender-proof pattern as `DashEvents`, or an atomic drop file in a shared
     app-private directory).
   - Minimum payload fields: `clip_name`, `clip_kind` (`park` / `valet`),
     `event_ts_ms`, `zone` (`contact` / `proximity`), `zone_reason`
     (`contact_box`, `contact_edge_motion`, `contact_edge_intrusion`,
     `proximity_dwell`), `zone_class`, `view` (`0..3`), `dwell_frames`,
     `edge_motion`, and optional debug snapshot path.
   - Drive Assist persists qualifying detections in the `sensor_event` inbox
     alongside IMU/braking events, tagged with tentative non-definitive labels
     (e.g., *"Close to car"* / *"Possible car-edge touch"*).
3. **Unified review, Car Diary import & feedback loop:**
   - Drivers inspect parked/valet fence events in the same scrollable **Events**
     inbox, jump directly to the linked clip, or import a scratch/incident into
     **Car Diary** (with a trimmed 5 s clip via `DiaryClipTrimmer`).
   - 1-tap ground-truth labels on vision events (e.g. `Real touch / scratch`,
     `Too close`, `Passerby`, `Shadow / light`) log feedback alongside the zone
     metrics so per-view curves and intrusion thresholds can be calibrated over
     time.
4. **Centralized alerts & privacy:**
   - The add-on stays strictly local-only (no network permission required). Any
     optional Home Assistant / MQTT alert for `contact` events is published by
     Drive Assist's existing `MqttReporter` using the driver's already-configured
     broker and opt-in policy.
