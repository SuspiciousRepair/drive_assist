# Vehicle Property & Hardware Signal Catalog

Exhaustive engineering reference of verified Vehicle Hardware Abstraction Layer (VHAL) properties, Geely adaptation function IDs, and OBD2 diagnostic signals on the Geely IHU629G head unit platform.

---

## 1. Probing Methodology & Verification Framework

To systematically verify signals without false positives or synthetic defaults, property investigation follows a disciplined eight-step methodology:

1. **Origin Identification**: Classifies the candidate source:
   * *Symbol match*: Exported constants in `android.car.jar` (proves symbol existence only).
   * *Directed diff*: Comparing pre/post `Discovery.snapshot` state captures across isolated hardware operations.
   * *OEM decompile*: Extracting exact `functionId`, `areaType`, and resolution logic from disassembled OEM applications.
   * *Direct OBD2*: Querying ECU registers directly via UDS commands over CAN.
2. **Registration Verification (`CONFIGCHECK`)**: Queries `CarPropertyManager.getPropertyList()` and range declarations. A degenerate range (`min=max=0`) indicates unpopulated hardware. Note that certain valid properties (e.g. `SEAT_OCCUPANCY`, `DOOR_POS`) bypass `getPropertyList()` enumeration but answer validly via typed accessors (`getFloatProperty`, `getIntProperty`).
3. **Property Scope (Area-Indexed vs. Scalar)**:
   * *Area-Indexed*: Requires querying explicit bitmasks (doors: 1, 4, 16, 64; windows: 16, 64, 256, 1024; seats: 1, 4, 16, 32, 64).
   * *Scalar*: Global powertrain and trip metrics operate on Area `0`. Querying additional areas on scalar properties yields redundant results.
4. **Resolution via Wrapper (`WRAPREAD`)**: Geely adaptation layer `functionId`s must be resolved via `CarAccess.wrapFuncId(funcId, areaType)` prior to invoking `CarPropertyManager`. Direct reads using raw function IDs query incorrect registers.
5. **Predefined Semantics & Units**: Physical units, quantization steps, and scaling formulas must be established before reading to differentiate genuine telemetry from uninitialized memory buffers.
6. **Cross-Validation with OEM UI**: Comparing readouts against live OEM dashboard indicators (`com.flyme.auto.energy`, `com.flyme.auto.hvac`, cluster displays) confirms calibration alignment.
7. **Physical Actuation for Writable (RW) Properties**: Software write verification requires:
   * Baseline read.
   * Property write dispatch.
   * Settling delay for mechanical or electrical transition.
   * Independent follow-up read and direct physical confirmation (actuator movement, relay click, dash icon).
8. **Dynamic State Logging**: Properties such as power flow, energy consumption, and cruise states report `0.0` or `null` while stationary. Validation requires continuous logging during active driving or fast charging.

### Diagnostic Command Interface

```bash
# Full property sweep snapshot
adb shell am broadcast -n com.geely.drivemem/.util.BootReceiver -a com.geely.drivemem.DISCOVER

# Direct property write
adb shell am broadcast -n com.geely.drivemem/.util.BootReceiver -a com.geely.drivemem.WRITEPROP --ei prop <id> --ei area <area> --ei val <int_val>
adb shell am broadcast -n com.geely.drivemem/.util.BootReceiver -a com.geely.drivemem.WRITEPROP --ei prop <id> --ei area <area> --ef fval <float_val>

# Read-only query
adb shell am broadcast -n com.geely.drivemem/.util.BootReceiver -a com.geely.drivemem.READPROP --es props "<id1,id2>" --es areas "<a1,a2>"
```

Status Key:
* ✅ **Confirmed**: Verified live on vehicle hardware with observable effect or validated telemetry.
* 🟢 **Validated Read**: Confirmed state reporting, write actuation pending further verification.
* 🟡 **Candidate**: Theoretical or decompile lead, unverified on hardware.
* 🔴 **Dead / Unwired**: Declared in software tables but unpopulated or rejected by physical vehicle hardware.
* ⚪ **NOOP / Inert**: Accepts commands without error but produces no physical actuation.

---

## 2. Powertrain & Driving Telemetry

| Property ID | Type | Area | Access | Semantics & Formulas | Status |
|---|---|---|---|---|---|
| `557885165` | `float` | 0, 1 | R | High-voltage battery SoC (%) | ✅ |
| `289407492` | `float` | 0, 1 | R | Cumulative vehicle odometer (km) | ✅ |
| `289407752` | `float` | 0, 1 | R | Estimated remaining range (km) | ✅ |
| `291504647` | `float` | 0 | R | Vehicle road speed (`PERF_VEHICLE_SPEED`, km/h) | ✅ |
| `289408001` | `int` | 0, 1 | R | Transmission gear (`VehicleGear`: `1`=N, `2`=R, `4`=P, `8`=D) | ✅ |
| `0x2140800f` | `int` | 0 | R | Adapted gear selection alias | ✅ |
| `658548345` | `float` | 0, 1 | R | Current trip distance (km) | ✅ |
| `557884279` | `int` | 0 | R | Outside ambient air temperature: `(raw - 80) / 2 = °C` | ✅ |

---

## 3. Climate Control (HVAC)

| Property ID | Type | Area | Access | Semantics & Values | Status |
|---|---|---|---|---|---|
| `354419984` | `boolean` | 75, 0, 1 | RW | Master HVAC power toggle | ✅ |
| `354419973` | `boolean` | 75 | RW | A/C compressor inverter enable (`HVAC_AC_ON`) | ✅ |
| `354419978` | `boolean` | 75, 0, 1 | RW | `HVAC_AUTO_ON`. **NOOP** (accepts writes, changes nothing) | ⚪ |
| `354419975` | `boolean` | 75 | RW | Max windshield defrost (`MAX_DEFROST`) | ✅ |
| `354419988` | `boolean` | 2 | RW | Rear window electric defroster (`HVAC_ELECTRIC_DEFROSTER_ON`) | ✅ |
| `354419976` | `boolean` | 75, 0, 1 | RW | Cabin air recirculation flap (`true`=recirculate, `false`=fresh air) | ✅ |
| `0x15600503` | `float` | 31, 44, 1, 4, 0 | RW | Target setpoint (16..32 °C, whole degree quantization). Crossing the midpoint triggers heat-pump cycle reversal | ✅ |
| `356517120` | `int` | 75, 0, 1 | RW | Blower fan speed (`0` = stopped, `1..8` = active levels) | ✅ |
| `557846559` | `int` | 0 | RW | Blower fan speed (Geely adaptation alias `0x2140101F`) | ✅ |
| `557846560` | `int` | Any | RW | Airflow direction bitmask: `1`=FACE, `2`=FLOOR, `3`=FACE\|FLOOR, `4`=DEFROST, `6`=DEFROST\|FLOOR. Value `5` is rejected | ✅ |
| `356517121` | `int` | Any | RW | Airflow direction standard alias (`0x15400501`) | ✅ |
| `0x2140105b` | - | - | - | `HVAC_WAKE_REQ` (Remote climate wake request) | 🟡 |
| `0x2140a371` | - | - | - | `AC_REMOTE_SET_STS` (Remote climate status set) | 🟡 |
| `0x2140a369` | - | - | - | `AC_REMOTE_CONTROL_STS` (Remote climate execution status) | 🟡 |

### Sensors the car does not expose

* **Cabin Temperature**: `HVAC_IN_OUT_TEMP` and `AC_INSIDE_TEMP` (`557884281`) return `NOT_AVAILABLE` or constant sentinel `0` (-40 °C). The vehicle ECU regulates cabin temperature using an internal thermistor, but does not surface the value across VHAL.
* **Duct Temperature**: Vent output temperature is unmapped across VHAL.
* **Environmental Sensors**: No humidity sensors or solar load / sun-angle sensors are present.
* **Zoning & Seat Heating**: Dual-zone temperature controls and seat heating/ventilation properties declared in AOSP tables are unwired on this vehicle trim.
* **`HVAC_AUTO_ON` (`354419978`)**: Accepts writes without error but executes no physical actuation (NOOP).


### Physical and actuator invariants

1. **Internal Closed-Loop Regulation**: The factory HVAC ECU actively controls compressor displacement and vent blending to converge on the target setpoint (`0x15600503`). External software cannot close its own temperature feedback loop and must treat the setpoint as an absolute thermal target.
2. **Heat-Pump Mode Boundary**: The vehicle uses a single refrigerant heat-pump loop for both heating and cooling. The center of the setpoint range acts as an operational mode boundary; crossing it causes the heat-pump four-way reversing valve to switch cycles.
3. **Blower Autonomous Modulation**: While pursuing a newly applied setpoint, the vehicle ECU may adjust blower speeds autonomously to manage thermal transfer over the evaporator/heater core.
4. **Actuator Churn on Redundant Writes**: Writing an identical state flag to `CarPropertyManager` (e.g., commanding `HVAC_AC_ON = true` when already active) causes the HVAC controller to re-plan airflow and re-cycle dampers, creating audible actuator noise. All software writes must be transition-gated.
5. **Actuator Cost Hierarchy**:
   * **Level 1 (Free / Silent)**: Air direction dampers and recirculation flap. Zero electrical penalty, no cabin acoustic noise.
   * **Level 2 (Electrical Cost)**: A/C compressor activation. Consumes high-voltage battery power.
   * **Level 3 (Target Boundary)**: Setpoint adjustment. Directs thermal convergence.
   * **Level 4 (Acoustic Cost)**: Blower fan level. Direct acoustic disturbance; higher fan speeds should only be applied when lower-tier levers cannot satisfy thermal demand.

---

## 4. High-Voltage Battery & Charging

| Property ID | Type | Area | Access | Semantics & Values | Status |
|---|---|---|---|---|---|
| `605029888` | `int` | 0, 1 | RW | AC charge current limit (5..32 A) | ✅ |
| `605291008` | `float` | 0, 1 | R | Live charging current (A). Measures mains AC during AC charging, battery pack DC during DCFC | ✅ |
| `605290752` | `float` | 0, 1 | R | Live charging voltage (V). Measures mains AC (~240V) during AC charging, battery pack DC (~400V) during DCFC | ✅ |
| `605028608` | `int` | 0 | RW | `CHARGE_SWITCH`: `609`=STOP, `610`=RESTART, `611`=START_NOW | ✅ |
| `557887621` | `int` | 0 | R | Physical charging port connection: `3`=plugged in, `0`=unplugged | ✅ |
| `287310603` | `boolean` | 0 | R | AOSP `EV_CHARGE_PORT_CONNECTED`. Unwired (returns `false` during active charging) | 🔴 |
| `606098432` | `float` | 0 | R | `CHARGE_FUNC_BATTERY_CHARGING_CURRENT_POWER`. Dead (returns `0.0` at 50A DCFC) | 🔴 |
| `606109184` | `float` | 0 | R | `DRIVE_MAXIMUM_ELECTIC_POWER_LIMIT`. Dead (returns `0.0` during active power taper) | 🔴 |
| `557885544` | `int` | 0 | R | `BMSH_BAT_SOH`: battery state of health, raw × 0.1 %. 999 when the OBD2 DID 4B37 gave 99.9 % (2026-12-01). `0` = no value | ✅ |

### Fast Charging (DCFC) Detection Logic

To distinguish DC fast charging from AC charging reliably across power tapering curves:
* **Mains AC Charging**: Current $\le 32	ext{ A}$, voltage $pprox 220	ext{--}245	ext{ V}$.
* **DC Fast Charging**: Pack voltage $\ge 250	ext{ V}$ (consistently $380	ext{--}415	ext{ V}$), current up to $50	ext{ A}$. Pack voltage threshold cleanly separates modes even when DCFC current tapers at high SoC.

---

## 5. Drive Modes & Dynamics

| Property ID | Type | Area | Access | Values / Semantics | Status |
|---|---|---|---|---|---|
| `570491136` | `int` | 0, 1 | RW | Drive mode: Eco=`570491137`, Comfort=`570491138`, Sport=`570491139`. Holds persistently when vehicle is in ready/driving state | 🟢 |
| `537003264` | `int` | 0, 1 | RW | Regenerative braking: Low=`537003265`, Mid=`537003266`, High=`537003267` | ✅ |
| `557885172` | `int` | 0 | RW | Brake pedal feel: `1`=Comfort, `2`=Sport | ✅ |
| `557885465` | `int` | 0 | RW | Comfortable Stop (smooth braking deceleration): `1`=ON, `0`=OFF | ✅ |
| `557875211` | `int` | 0 | R | Vehicle on/off (`IGNITION_STATE`): `2`=off, `3`=on the way on (about 10 s), `4`=on. The car resets the drive mode when it is switched off. Found by Funkyfal; seen on the owner's car 2026-11-19 (4→2 at switch-off, 2→3→4 at switch-on). modehelper re-arms the drive/regen restore on →4 and writes nothing while it is not 4 (#130) | ✅ |

---

## 6. Cruise Control & ADAS

| Property ID | Type | Area | Access | Values / Semantics | Status |
|---|---|---|---|---|---|
| `557884450` | `float` | 0 | R | Cruise control state: `0` = off; `1`, `2` = armed, not on (what tells them apart is not known); `3` = on, the car sets the speed; `6` = on, stopped behind traffic, moves off by itself (first 10 s); `7` = on, stopped longer, waits for the driver; `5` = on, short, meaning not known; `4` not seen. The hub's `car.cruise` | 🟢 |
| `557887630` | `int` | 0 | R | Cruise control state (integer form, same value: read side by side on 2026-12-01) | 🟢 |
| `557885075` | `int` | 0 | R | Head unit screen temperature, raw (`MCU_DISPLAY_TEMP_VAL`). 2249 to 2051 on one evening drive (2026-12-01), falling slowly. Unit not known; 0.01 °C is a guess. Logged in `screen-temp.tsv` to find out | 🟡 |
| `289408009` | `int` | 0 | R | Standard ACC status (`0x11400409`). Constant `4` (unwired) | 🔴 |
| `557875204` | `float` | 0 | R | Radar target distance: drops to `-1.0` when no lead vehicle detected | 🟡 |
| `557884437` | `int` | 0 | RW | Lane Departure Warning: `1` = ON, `2` = OFF (requires modal confirmation on disable) | ✅ |
| `557884439` | `float` | 0 | RW | Lane Departure Warning status echo: `1.0` = ON, `0.0` = OFF | ✅ |
| `557858878` | `boolean` | 0 | RW | Forward Collision Warning (FCW): `true` = ON, `false` = OFF | ✅ |
| `557858879` | `int` | 0 | RW | FCW Sensitivity: `0`=Disabled, `0x200e0201`=Late, `0x200e0202`=Medium, `0x200e0203`=Early | ✅ |
| `557858874` | `boolean` | 0 | RW | AEB (Autonomous Emergency Braking) master switch: `true` = ON, `false` = OFF. Distinct from FCW above — this is the active-braking system, FCW is only the alert. Turning it off also forces FCW off (557858878 → `false`, 557858879 → `0`) and grays out the FCW row in the OEM UI. **The OEM UI re-arms this to ON on every vehicle power-on** — confirmed both by the on-screen warning text and by matching `AEB_PROP_ID`/`KEY_AEB_RESTORE_ON_BOOT` in a decompiled reference app (`backup-centralex/jadx-out`, package `com.ex.auto`), which keeps it off across power cycles by rewriting it after boot. Verified via directed diff (OEM ADAS screen toggle) and via a direct write from `modehelper` (`setBooleanProperty`, no `SecurityException`, readback confirmed the change, then restored) — both 2026-09-12. Writing it this way bypasses the OEM UI's own confirmation dialog entirely (that dialog is enforced client-side in the settings app, not at the property layer). Write access from Drive Assist itself (not platform-signed) remains untested | ✅ |
| `557887557` | `int` | 0 | RW | Leading Vehicle Departing Alert: `1` = ON, `0` = OFF | ✅ |

---

## 6a. AVAS (Acoustic Vehicle Alerting System)

Not to be confused with ADAS above — AVAS is the low-speed pedestrian
warning sound, a completely different system with a different control
path. The OEM Settings "Som" screen only exposes which *tune* plays
(`Clássico` / `Tom Galático` / `Caminhada Espacial`, a plain `int`
`CarPropertyManager` property) — it never shows a mute/off control at all,
for any tune.

Muting is a separate call, not a property write: `android.car.media.CarAudioManager`
(a hidden framework class, reached by reflection — `getCarManager("audio")`,
confirmed real by decompiling the reference app, see `CarAccess.audioCall()`
in `drivemem`) exposes `getAVASMode()` / `setAVASMode(int)`, where `0` =
muted and `>=1` = the active mode. This is the mechanism the reference app
(`backup-centralex/jadx-out`, `KEY_AVAS_MUTED`) uses for its own AVAS mute
toggle — not a Settings-app UI patch.

**Confirmed 2026-09-12, live from `modehelper`:** `isAVASModeSupported()` →
`true`; baseline `getAVASMode()` → `1`; `setAVASMode(0)` muted it (readback
confirmed `0`); `setAVASMode(1)` restored it (readback confirmed `1`). No
`SecurityException` — unlike the identical call attempted from Drive Assist
itself, which fails with `requires permission
android.car.permission.CAR_CONTROL_AUDIO_VOLUME`. Same pattern as the AEB
property write: the platform-signed helper can do it, the normal app can't.

---

## 7. Lighting & Body Electronics

### Exterior & Interior Lighting

| Property ID | Type | Area | Access | Values / Semantics | Status |
|---|---|---|---|---|---|
| `537528576` | `int` | 5 | RW | Cabin ambient LED color 1 (Hex `0xRRGGBB`, palette only — see below) | ✅ |
| `705102592` | `int` | 0 | RW | Cabin ambient LED color 2, used by bicolor (`SETTING_FUNC_TRANSITION_END_COLOR` = VHAL `BODY_LIGHT_ATMO_COLOR_STATE2` `557885041`) | ✅ |
| `537526784` | `int` | 0 | RW | Cabin light mode — see "Cabin light modes" below | ✅ |
| `555745741` | `boolean` | 0 | RW | Cabin light "follow drive mode" switch | ✅ |
| `704708864` | `int` | 5, 0, 1 | RW | Cabin ambient LED brightness (`0` = off, `1..20` = active; slider range 0..20 confirmed on the car) | ✅ |
| `557885013` | `boolean` | 0 | RW | Ambient lighting master toggle (`true`=ON, `false`=OFF) | ✅ |
| `557883730` | `int` | 0 | RW | Interior illumination on door open: `1` = ON, `0` = OFF | ✅ |
| `557885462` | `int` | 0 | RW | Low Beam Headlight Height: `0` = Level 0; Levels 1..5 encoded as `0x2b020200 + level` | ✅ |
| `557884456` | `int` | 0 | RW | Intelligent High Beam switch: `2` = ON, `1` = OFF | ✅ |
| `557875206` | `int` | 0 | R | `BODY_BATTERY_U_BATT_INFO` (`0x21408006`): auxiliary 12V rail voltage in tenths of a volt (`raw × 0.1 V`; e.g., `128` = `12.8 V` parked, `139`–`140` = `13.9–14.0 V` in READY; previously mislabeled as high-beam echo during a READY-state toggle diff) | ✅ |
| `557883682` | `int` | 0 | RW | Follow Me Home delay: `0` = Off, `537134849` = 30s, `537134850` = 60s, `537134851` = 90s | ✅ |

### Cabin light modes (measured 2026-11-14)

The car's light settings offer four modes: **one colour**, **follow drive
mode**, **bicolor** and **gradient**. Short "scene" effects (phone call,
welcome, A/C) also exist; they last a few seconds and are not modelled.

| Mode (as the UI names it) | `537526784` reads | Colours |
|---|---|---|
| One colour | `537526787` | colour 1 (`537528576`) |
| Follow drive mode | `7` (not the SDK's `537526786`) | Eco green, Comfort blue, Sport red. `537528576` and `705102592` keep stale values, so the colour comes from the drive mode |
| Bicolor (`NON_POLAR`) | `537526789` | colour 1 (`537528576`) and colour 2 (`705102592`) |
| Gradient | `537526787` (one colour!) | See "Gradient" below |

`Settings.System` `atmosphere_lamp_mode` holds the mode the OEM settings app
shows. It can differ from the property, as it does for gradient.

**Colours are palette-only.** The light module takes only colours from its
own palette of about 127 entries. A write with any other RGB value returns
without an error and changes nothing (for example, `0xFF0000` was ignored).
The table in the decompiled ecarx `AmbienceLightColorHelper` belongs to a
different model: its red `0xFF0A01` was also ignored. Values the car itself
reported, so known good: red `0xFF010F` and `0xFF0263`, blue `0x0719FF` and
`0x1818FD`, cyan `0x01FFFF`, yellow `0xFBF501`, orange `0xFFA80A`.

**Writing bicolor.** Write the mode, then colour 1, then colour 2, about
700 ms apart. When colour 1 and colour 2 went out 5 ms apart, the car kept
only colour 2 and colour 1 did not change.

#### Bicolor timing

The light module runs the fade itself. No property and no OEM code carries
its timing. It was measured from a 60 fps video of the cabin light next to
an on-screen millisecond clock (red `0xFF010F` / blue `0x0719FF`, brightness
20, 11 full cycles):

- The fade is linear and symmetric: colour 1 → colour 2, then back.
- **One full cycle is 10.2 s** (5.1 s each way). The cycle-to-cycle spread
  was 10.15–10.25 s, which is the 0.05 s sampling step.
- **A mode write restarts the cycle at full colour 1**, even a refused one
  (the failed gradient write below left bicolor running, but restarted it).
  Writing colour 1 again with the same value 1.4 s into a cycle did not
  restart it. Whether a new colour 1 value restarts it is not yet separated
  from the mode write.

**Can the skyline stay in step with the car?** Only for a while, and not
with the current hub:

1. **No phase signal.** The car never says where in the cycle it is. The
   only anchor is the moment a mode change restarts the cycle.
2. **The hub is too slow for that anchor.** The ambient keys are polled every
   4 s (`docs/HUB-DATA.md`). On a 10.2 s cycle, a 4 s error puts the art
   up to 40% out of step. A tight anchor needs the property's change
   callback, or a fast poll while the mode is bicolor.
3. **Drift.** With the period known to about ±0.02 s, the art drifts by up
   to about 7 s per hour after the anchor.
4. **Restarts we cannot see.** A light module wake-up, a scene effect, or a
   change made somewhere else may restart the cycle with no visible property
   change. Not tested.

So the art can start in step with the car after a change it sees, but it
cannot promise to stay in step.

**Decision (owner, 2026-11-14): the art does not animate the bicolor fade.**
It follows only the light's mode and colour, as it already does (in bicolor
it shows colour 1). Do not add a fade timer that tries to match the car.

#### Gradient (not solved)

The OEM UI's gradient fades the picked colour down to dark and back up
("breathe"). Writing mode `537526790` (`BREATHE_MODE`, VHAL
`LIGHTINSIDE_ATMOSPHERE_LAMP_MODE` `0x2140a098` value `2`) is refused: the
mode falls back to `0`, one colour. `SETTING_FUNC_AMBIENCE_BREATHE_MODE`
`705103872` is "not in config list". When the owner picks gradient in the OEM
UI, `537526784` reads one colour while `atmosphere_lamp_mode` reads
`537526790`. So gradient is one-colour mode plus a switch that has not been
found yet. Next step: capture the OEM settings app's writes while gradient is
picked. Related OEM ids: `SETTING_FUNC_TRANSITION_MODE` `705102080`,
`SETTING_FUNC_TRANSITION_START_COLOR` `705102336`,
`SETTING_FUNC_BREATHE_MODE_COLOR` `704709376`.

### Convenience & Peripheral Features

| Property ID | Type | Area | Access | Values / Semantics | Status |
|---|---|---|---|---|---|
| `557885463` | `int` | 0 | RW | Parking Mode duration: `0`=Off, `0x201B0102`=30m, `0x201B0104`=1h, `0x201B0106`=2h, `0x201B0108`=3h, `0x201B010A`=4h, `0x201B010C`=5h, `0x201B0113`=Continuous | ✅ |
| `557883700` | `int` | 0 | RW | Front wiper auto speed reduction when parking: `1` = ON, `0` = OFF | ✅ |
| `557850823` | `boolean` | 0 | RW | Center console Qi wireless phone charger: `true` = ON, `false` = OFF | ✅ |
| `557875221` | `int` | 0 | RW | Display theme mode: `0x20150101` = Light, `0x20150102` = Dark, `0x20150105` = AUTO | ✅ |
| `557883972` | `int` | 0 | W | `SYNC_DAY_NIGHT_MODE_TO_IPK` (`0x2140a244`): the cluster's day/night, `1` = day, `2` = night. Write-only: every read gives `0`. The cluster followed it on the car on 2026-11-25. ModeHelper writes the head unit's mode at 15 s and 90 s after each car start (`ClusterDayNight`) | ✅ (write only) |

**The day/night schedule is not a car property.** While `557875221` is on
its schedule, CarService (`CarNightService`) goes light when *light start* <
now < *dark start*. The two times are `Settings.System` keys, text `HH:mm`:
`control_board_manu_holo_start_time` (light, `06:30` as shipped) and
`control_board_manu_dark_start_time` (dark, `18:00`). CarService reads both
again every minute and at once when one changes; a new light start changed
the head unit's mode within a second on the car (2026-11-30). CarService
also has a sunrise/sunset schedule (`control_board_rise_time`,
`control_board_sunset_time`, fed by `557885035`), but it is never used: its
"manual" check always answers yes, and both keys are empty on the car. A
plain app cannot write these keys; ModeHelper does, for the **Sun** choice
(`NightSchedule`). **Sun and cameras** does not change the two keys for a
dark place: while the 360 cameras see little light, Drive Assist writes
`557875221` = Dark, and writes the schedule value back when they see light
again (`SunSchedule.darkPlace`). It does this only over the schedule value,
so a fixed Light or Dark that the driver picked stays.

---

## 8. Doors, Windows & Latches

### Door State & Locking

| Property ID | Type | Areas | Access | Values / Semantics | Status |
|---|---|---|---|---|---|
| `373295872` | `int` | 1, 4, 16, 64 | R | `DOOR_POS`: `1` = Open, `2` = Closed. Areas: `1`=Driver, `4`=Front Passenger, `16`=Rear Left, `64`=Rear Right | ✅ |
| `641736874` | `int` | 1, 4, 16, 64 | R | `DOOR_LOCK`: `1` = Locked, `0` = Unlocked (`0x264020AA`) | ✅ |
| `371198722` | `int` | 1, 4, 16, 64 | R | AOSP `DOOR_LOCK`. Inert (returns `0` regardless of lock state) | ⚪ |

### Power Windows

Writing to `WINDOW_POS` directly drives the mechanical window regulator:

```text
Window Position Encoding:
0 = Fully Closed
100 = Fully Open
```

| Property ID | Type | Areas | Access | Values / Semantics | Status |
|---|---|---|---|---|---|
| `322964416` | `int` | 16, 64, 256, 1024 | RW | `WINDOW_POS` (AOSP): Areas: `16`=FL, `64`=FR, `256`=RL, `1024`=RR | ✅ |
| `591405227` | `int` | 16, 64, 256, 1024 | RW | `WINDOW_POS` (Geely adaptation alias `0x234020AB`) | ✅ |
| `537396224` | `int` | 0 | R | Auto-close windows on vehicle lock setting (`1` = ON) | ✅ |
| `320867268` | - | - | - | AOSP `WINDOW_LOCK`. Unwired across VHAL; does not restrict VHAL writes | ⚪ |

---

## 9. Seat Occupancy & Belts

| Property ID | Type | Area | Access | Semantics & Values | Status |
|---|---|---|---|---|---|
| `557884820` | `float` | 0 | R | Driver seat belt buckle: `1.0` = Buckled, `0.0` = Unbuckled (`0x2140A594`) | ✅ |
| `557884821` | `float` | 0 | R | Front passenger seat belt buckle: `2.0` = Buckled, `1.0` = Unbuckled (`0x2140A595`) | ✅ |
| `557885046` | `int` | 0 | R | Front passenger seat occupancy: `1` = Occupied, `0` = Vacant | ✅ |
| `356518832` | `float` | All | R | AOSP `SEAT_OCCUPANCY`. Unwired (returns constant `0.0` across all areas) | 🔴 |
| `354421634` | `float` | All | R | AOSP `SEAT_BELT_BUCKLED`. Unwired (returns constant `0.0` across all areas) | 🔴 |
| `641736873` | `float` | 64 | R | Rear seat occupancy candidate. Unwired (constant `2.0`) | 🔴 |

*Architectural Note*: The physical rear seat occupancy and seatbelt switches are routed directly from the Body Control Module (BCM) to the instrument cluster over dedicated harness wiring; signals do not cross into the Android head unit.

---

## 10. Direct OBD2 UDS Parameter Identifiers (BMS ECU `0x7E2`)

Diagnostics querying the high-voltage Battery Management System directly over CAN via a paired Bluetooth ELM327 adapter:

### Bus Initialization Sequence

```text
ATE0         # Echo off
ATSP6        # Protocol 6: ISO 15765-4 CAN (11-bit ID, 500 kbit/s)
ATM0         # Memory off
ATS0         # Spaces off
ATAL         # Allow long frames
ATAT1        # Adaptive timing on
ATH1         # Headers on
ATST64       # Response timeout (64 * 4 ms = 256 ms)
ATSH7E2      # Set target ECU address to 0x7E2 (BMS ECU)
```

### Parameter Identifiers (Service `0x22` - ReadDataByIdentifier)

| Metric | PID Command | Response Length | Decoding Formula (Bytes A, B, C...) | Units / Range |
|---|---|---|---|---|
| **State of Charge (SoC)** | `22 4B 36` | 2 bytes | `(A * 256 + B) / 10.0` | 0.0 to 105.0% (0.1% precision) |
| **Pack Voltage** | `22 4B 21` | 2 bytes | `(A * 256 + B) / 10.0` | 200.0 to 500.0 V |
| **Pack Current** | `22 4B 22` | 2 bytes | `((A * 256 + B) - 5000) / 10.0` | Amperes (+ discharge, - charge) |
| **Battery Avg Temp** | `22 4B 48` | 1 byte | `A - 40` | °C (observed 17--22 °C) |
| Battery Max Cell Temp | `22 4B 23` | 1 byte | `A - 40` | °C (`obd.cell_temp_max_c`) |
| Battery Min Cell Temp | `22 4B 25` | 1 byte | `A - 40` | °C (`obd.cell_temp_min_c`) |
| Cell # of Max / Min Temp | `22 4B 24` / `22 4B 26` | 1 byte | `A` | index (not read by the app) |
| Coolant Inlet Temp (probably) | `22 4B C2` | 1 byte | `A - 40` | °C (not read by the app) |
| Charging Socket Temp | `22 4B DA` | 1 byte | `A - 40` | °C (`obd.socket_temp_c`) |
| Allowed charge power | `22 4B 3C` | 1 byte | `A` | kW (`obd.charge_limit_kw`); **not a temperature** |
| Allowed discharge power | `22 4B 3A` | 1 byte | `A` | kW (`obd.discharge_limit_kw`) |
| Battery's own SoC | `22 4B 35` | 2 bytes | `(A * 256 + B) / 10.0` | % (`obd.soc_real`); `4B36` is the number the car shows |
| Max / Min cell voltage | `22 4B 1D` / `22 4B 1F` | 2 bytes | `(A * 256 + B) / 1000.0` | V (`obd.cell_v_max`, `obd.cell_v_min`) |
| Cell # of Max / Min voltage | `22 4B 1E` / `22 4B 20` | 1 byte | `A` | 1 to 120 (`obd.cell_v_max_no`, `obd.cell_v_min_no`) |
| Lifetime charge / discharge | `22 4B 0C` / `22 4B 0B` | 4 bytes | whole number | Ah (`obd.ah_charged`, `obd.ah_discharged`) |
| Each cell's voltage, module temperatures | `22 4B 59`... | - | answer `7F 22 31` | this car does not have them |
| **Vehicle Speed** | `22 DF 01` | 1 byte | `A` | 0 to 255 km/h |
| **Instantaneous Power** | *(Calculated)* | - | `(Voltage * Current) / 1000.0` | Kilowatts (kW) |

**Battery temperature is `4B48`, `A - 40`.** The temperature DIDs came
from a Car Scanner ("Geely Geometry C" profile) communication log on
2026-09-28, 07:33, 20 °C outside: `4B48`, `4B23`, `4B25` and `4BC2` all
answered `0x3D` (21 °C) and `4BDA` `0x3C` (20 °C). Car Scanner labels them
"Average", "Max. cell", "Min. cell", "Inlet" and "Charging socket", but it
shows max/min/inlet as -9.5 °C (it scales them `A * 0.5 - 40`, wrongly).
Which of `4B48`/`4BC2` is the average was settled from 892 polling rounds in
the same log: `4B48` lies between min (`4B25`) and max (`4B23`) in 97% of
them, `4BC2` is below the minimum in 28% -- the pattern of a coolant inlet.
`4B1C`, `4B85` and `4B8A` answer `7F 22 31` (not supported).

**`4B3C` is not a temperature**, under any offset. It was used first as
`A - 40` (gave -11 °C on a 22 °C day, 2026-09-24), then as `A` (looked right
at 29--32 °C, then climbed 27 -> 80 over three days, fell only 62 -> 56 over
a parked night, and read 67 on the 20 °C morning above). Every
`battery_temp_c` stored 2026-09-13..28 was that byte; CarDb v23 clears them,
first copying their "OBD2 was connected" meaning into `energy_measured`.

The reader writes a logcat warning (tag `DriveMem`) outside `-30..70 °C`;
that exposes a bad response or scaling change without concealing diagnostic evidence.
