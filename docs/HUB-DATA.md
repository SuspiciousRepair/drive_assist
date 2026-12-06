# Car data: what is available, and when

Every car value the app uses goes through the **hub**: `CarActor`'s cache,
with change-only delivery on `EntityBus` (rule 7 in `CLAUDE.md`). This page
lists the hub keys, where each value comes from, how often it updates, and
when it is available.

**Blast radius:** each key is one string constant. To find every reader of a
value, search the code for that key or its constant.

Property IDs and scales of the car's own (VHAL) properties are in
[field-catalog.md](field-catalog.md). This page is about availability.

## 1. When anything updates at all

- The app must be running and the **head unit awake**. The head unit
  suspends instead of shutting down; while it is suspended, nothing below
  updates, and every value keeps its last state until the next wake.
- On the trusted home Wi-Fi, modehelper's `WifiGuardReceiver` holds a wake
  lock while the car's Parking Mode is on, so the head unit stays awake
  there for the duration picked in the car. With Parking Mode off it sleeps.
- A value that is not available reads `NOT_AVAILABLE` in the hub. Consumers
  must handle that; it is not zero.

## 2. Hub keys

### Car properties (VHAL), always while the car service is connected

| Key | What | Update |
|---|---|---|
| `car.gear` | gear (1 N, 2 R, 4 P, 8 D) | on change (push) |
| `car.park_mode` | parking mode | on change |
| `car.drive_mode`, `car.regen_mode` | drive mode, regen level | on change |
| `car.avas_mode` | AVAS (pedestrian warning sound): 0 off, 1.. sound type. Reported by modehelper (`AvasState`): Drive Assist may not read it (`CAR_CONTROL_AUDIO_VOLUME`) | on change, read every 4 s by modehelper; on request |
| `car.door_pos`, `car.window_pos` | doors, windows (per area) | on change |
| `car.door_lock` | door locks (per area): 1 locked, 0 unlocked (`DOOR_LOCK`, 641736874) | on change |
| `car.hvac_recirc`, `car.hvac_direction`, `car.hvac_rear_defrost` | climate state | on change |
| `car.hvac_fan` | climate fan level, 0 (climate off) to 8 (`HVAC_FAN`, 356517120) | on change |
| `car.aeb` | AEB (automatic emergency braking) on/off (`557858874`), true/false. Config → Drive's switch reads it | on change |
| `car.hvac_front_defrost` | front-windshield defogger button (MAX_DEFROST, 354419975), true/false. Each change is a `comfort_event` row (`defrost`, `front on`/`front off`) and goes to MQTT/HA as `front_defrost` | on change |
| `car.charge_a` | charging current at the port, A. 0 without a read while `car.plug_connected` is 0 | every 2 s |
| `car.plug_connected` | cable in the port (1/0) | every 2 s |
| `car.is_charging` | charging (derived: current AND plug) | when either input changes |
| `telemetry.outside_temp` | outside temperature, °C | every 15 s |
| `telemetry.ambient_color_set` | cabin light colour picked by hand (`0xRRGGBB`) | every 4 s while the screen is awake |
| `telemetry.ambient_mode` | cabin light mode: `537526787` picked colour, `7` follow drive mode | every 4 s while the screen is awake |
| `telemetry.ambient_color` | colour the cabin light really shows (derived, `AmbientLight`: the drive mode's colour in follow mode, else `ambient_color_set`) | when any input changes |
| `telemetry.ambient_brightness` | cabin light brightness, 0..20 | every 4 s while the screen is awake |
| `telemetry.speed` | speed, km/h | every 1 s, **only while the Comfort screen is open** |
| `car.phone_projection` | CarPlay or Android Auto link (from `CarplayState`): the OEM phone app's CarPlay or Android Auto broadcast, an Apple USB device on the cable, or the last broadcast kept from before an app restart | every 4 s |
| `car.tire_warn_fl`, `car.tire_warn_fr`, `car.tire_warn_rl`, `car.tire_warn_rr` | soft-tyre warning per wheel (`TireWarning`), raw value: 0 = no warning. **No pressures**: this car's warning is indirect (ITPMS_TYRE_WARN, wheel speeds), the pressure properties are "not supported". The value of a real warning is not yet seen; anything not 0 counts as a warning | on change (watch), and every 60 s while the screen is awake |
| `car.tire_warn` | 1 when any wheel warns, else 0 (derived) | when a wheel changes |
| `car.aux_12v_v` | auxiliary 12V battery rail voltage, V (`BODY_BATTERY_U_BATT_INFO`, `557875206`, `raw × 0.1 V`, 0.1 V steps). Works without OBD2 or CAN (`Aux12vHub`) | every 10 s |
| `car.aux_12v_low` | factory low-12V battery flag (`VPOWERINFO_BATTERY_LOW`, `557883432`), 1 when active else 0 (`Aux12vHub`; `PEPS_WARNING_BATTERY_SAVING` `557887632` excluded because it fires during normal 13.9 V operation) | every 15 s |
| `car.screen_temp_raw` | the head unit screen's own temperature, the car's raw number (`MCU_DISPLAY_TEMP_VAL`, `557885075`; `ScreenTempHub`). The unit is not known yet: 0.01 °C is a guess (2249 to 2051 seen on one evening drive). It follows the cabin temperature. Not shown and not sent anywhere | every 60 s |
| `car.soh` | battery state of health from the car itself, %, one decimal (`BMSH_BAT_SOH`, `557885544`, raw × 0.1 %; `SohHub`). No dongle needed. 999 on the car when the dongle gave 99.9 % (2026-12-01). Read every 60 s; a raw 0 is "no value" |
| `battery.soh` | **the SoH key to read**: `car.soh` when the car has a value, else `obd.soh`, else `NOT_AVAILABLE` (`SohHub`, derived in the hub). Kept once a day in `battery_health_reading` with its source, `car` or `obd2` (`BatteryHealth`); sent to ABRP |

### `telemetry.tick`: the 30-second snapshot

One map every 30 s with: `battery` (SoC, whole %), `battery_raw_pct`,
`odometer`, `range`, `speed`, `gear`, `gear_label`, `ac_on`, `trip_km`,
`charge_a`, `charge_v`, `is_charging`, `plug_connected`, `park_mode`,
`park_timer`, and the energy window: `instant_power_kw_est`,
`power_spent_kw`, `power_regen_kw`, `energy_spent_kwh`, `energy_regen_kwh`,
`energy_net_kwh`, `energy_measured`, `energy_quality`,
`energy_spent_est_kwh`, `energy_regen_est_kwh`, and `climate_kw` (only with
CAN). `charge_a`/`charge_v` exist only while plugged in. Saved to
`telemetry_sample` and sent to MQTT/Home Assistant.

A tick runs its due polls first and publishes `telemetry.tick` after, so a
listener that reads other hub keys gets this tick's values, also on the
first tick after a suspend. `ChargeSession` counts a tick's power for the
time since the last tick, but only up to 90 s
(`ChargeSession.MAX_SAMPLE_GAP_MS`): a longer gap (the head unit slept) adds
no energy.

### CAN (`CanHub`), always on

There is no switch: the reader always runs while Drive Assist and
modehelper are installed (Config > System shows its status under **Car
data (CAN)**). Needs: modehelper installed, the roadcastd reader running.
Updated every 2 s, quantized. `NOT_AVAILABLE` when the reader has not sent
a heartbeat for 3 s.

| Key | What |
|---|---|
| `can.live` | reader live (1/0) |
| `can.pack_v`, `can.pack_a` | pack voltage, current (+ = discharge) |
| `can.power_kw` | pack power, V × I. `NOT_AVAILABLE` while volts or amps are not valid, also when `can.live` is 1 |
| `can.climate_kw` | climate (compressor + heater) power, raw `VCU_ThermalPwrAct`. Reads low (see `plan/archive/implemented/CAN-ENERGY-ROADMAP.md`, "Power map") |
| `can.drive_kw` | drive motor power, raw `VCU_DrvPwrAct`. Not battery power: use `can.power_kw` for that. The art also gets every change directly through `CanEnergyReader.DriveListener` (the wheel glow follows the foot; 2 s is too slow for that) |
| `can.charger_w` | on-board charger's mains input, only while AC charging |
| `can.speed_kmh` | vehicle speed, 0.1 steps (`ESC_VehicleSpeed`, frame 0x125, **raw × 0.05625**: the raw count is 1/64 m/s; roadcast's catalog says ×1, which is wrong). The art also gets every change directly (~10 Hz while moving) through `CanEnergyReader.SpeedListener` |
| `can.brake` | brake pedal switch, 1 pressed / 0 released (`ESC_BrakePedalSwitchStatus`, frame 0x125). **Not polled: injected the moment it changes**, so it has no 2 s delay. `NOT_AVAILABLE` while the car flags it invalid or the reader is down. Also passed on to ModeHelper for the dashcam subtitle (`DashBrake`) |
| `can.esc_haz` | ESC emergency-stop automatic hazard trigger, 1 active / 0 inactive (`ESC_HAZActive`, frame 0x125). Injected on change (`CanSafetyMonitor`); double-gated with speed ≥ 15 km/h and `can.brake == 1` to trigger an Emergency Brake dashcam clip |

A CAN value also needs its frame to have **changed once** since the reader
started. A frame that stays constant (for example climate power while the
climate is off) reads "never observed" and stays `NOT_AVAILABLE` until it
changes.

### OBD2 dongle (`ObdHub`), only with OBD2 on and the dongle connected

Needs: the OBD2 switch on, **car Bluetooth on**, the dongle paired and
plugged in. Updated every 2 s; a value older than 15 s becomes
`NOT_AVAILABLE`. The dongle itself answers about every 2–3 s.

| Key | What |
|---|---|
| `obd.connected` | dongle link up (1/0) |
| `obd.soc` | SoC with one decimal |
| `obd.pack_v`, `obd.pack_a`, `obd.power_kw` | pack voltage, current, power |
| `obd.batt_temp_c` | battery temperature, °C. **Only the dongle has it** |
| `obd.soh` | battery state of health, %, one decimal (BMS DID 4B37). Read once per connection, then every 10 min; valid while the dongle is connected. The car gives the same number with no dongle (`car.soh`); consumers read `battery.soh` |
| `obd.soc_real` | the battery computer's own SoC, %, one decimal (DID 4B35). `obd.soc` is the number the car shows; this one is a little higher |
| `obd.charge_limit_kw`, `obd.discharge_limit_kw` | power the battery allows in and out now, kW (DIDs 4B3C, 4B3A) |
| `obd.cell_v_max`, `obd.cell_v_min` | highest and lowest cell voltage, V, three decimals (DIDs 4B1D, 4B1F) |
| `obd.cell_v_max_no`, `obd.cell_v_min_no` | which cell has it, 1 to 120 (DIDs 4B1E, 4B20) |
| `obd.cell_temp_max_c`, `obd.cell_temp_min_c` | hottest and coldest cell sensor, °C (DIDs 4B23, 4B25) |
| `obd.socket_temp_c` | charge socket temperature, °C (DID 4BDA) |
| `obd.ah_charged`, `obd.ah_discharged` | Ah into and out of the battery in its life (DIDs 4B0C, 4B0B) |

The twelve keys from `obd.soc_real` down are read in turn, one per poll round (about every 2 s), so each is about half a minute old at most. They are valid while the dongle is connected and start empty at each new connection; one that gets no good answer three rounds in a row goes empty again. Shown in Config → Integrations → OBD2; no other consumer yet.

### Best measured source (`EnergyHub`), derived in the hub

| Key | What |
|---|---|
| `energy.power_kw`, `energy.pack_v`, `energy.pack_a` | from CAN when `can.live` is 1 **and** CAN has the value, else from the dongle, else `NOT_AVAILABLE` |
| `energy.source` | `can` or `obd2`, by the same rule on the power value |
| `energy.climate_kw` | climate's real power: `can.climate_kw` through `ClimatePower` (1.19 × raw + 0.2 kW while on), plus the fan (`car.hvac_fan` through `FanPower`, up to 0.12 kW; a 12 V load CAN's climate signal leaves out). CAN only |
| `energy.other_kw` | 12 V loads and losses: `can.power_kw` − `can.drive_kw` − `energy.climate_kw`. All CAN, never mixed with the dongle, so the three add up. CAN only |

### GPS position (`LocationHub`), always while the app runs; live fixes while driving

| Key | What | Update |
|---|---|---|
| `location.fix` | `LocationHub.Fix`: lat, lon, altitude m, bearing, speed km/h (GPS), accuracy m. Altitude is NaN when the fix has none (saved as NULL, never 0). Source: `GpsReader`: the live GPS fix from `GpsOwner` when it is 10 s old or less, else the last known one (GPS, then passive, then network). `NOT_AVAILABLE` with no fix | polled every 2 s; published only when the car moves to another ~5 m cell. The cache always holds the newest fix |

MQTT/HA, ABRP, the 30 s sampler (altitude), trip ascent / descent, trip
routes and charge places all read this key. `GpsReader.read` is
package-private.

`GpsOwner` holds the one location listener (GPS every 2 s). It does not
need MQTT. It listens while a consumer is on (trip routes, MQTT telemetry
with a broker set, or ABRP with "send location") and the car is out of
Park, or in Park for less than 2 minutes. After that it removes the
listener, so the GPS is not held on in a parked car, and the key holds the
last known fix until the car leaves Park. Only GPS fixes become the live
fix; a network fix never replaces one.

### Motion sensor (`ImuHub`), only while out of Park with CAN live

| Key | What it is | Update |
|---|---|---|
| `imu.vert_g`, `imu.long_g`, `imu.lat_g` | largest acceleration of the last second, up/down, forward/back and left/right, in g, 0.1 g steps. From the head unit's accelerometer, turned into car axes by `ImuFilter`. 0 when the stream stops | every 1 s, on change |

It needs the CAN speed (`CanEnergyReader`), so it is off while the CAN
reader is not live: the car's own speed can be 30 s old, and the bump detection for the
diary would take a door slam at a stop light for a bump.

| Key | What it is | Update |
|---|---|---|
| `car.cruise` | cruise control state, the car's own number: 0 off, 1 and 2 armed, 3 to 7 on (3 the car sets the speed, 6 and 7 stopped behind traffic, 5 not known; `docs/field-catalog.md`) (VHAL `557887630`, else `557884450`; `CruiseHub`). The car does not give the set speed. `ImuHub` adds the poll when the motion stream starts and takes it off when it stops, so it exists only then. Written in `imu-summary.tsv` (column `cruise`) and at the end of an event cue | every 2 s |

### Camera light (`CameraLight`), only with "Sun and cameras" picked

| Key | What it is | Update |
|---|---|---|
| `light.camera` | light around the car, 0 (black) to 255 (white), in steps of 4: the mean grey of the four-camera picture (ModeHelper `LightMeter`). About 100 outdoors before sunset, 53 at sunset, 30 to 50 at night, 64 in a lit garage by day | every 5 s, on change |
| `light.dark` | 1 when it is dark around the car, else 0 (`LightGate`: under 68 for 60 s makes it dark, over 82 for 20 s makes it light) | on change |

ModeHelper owns the cameras and sends the level, also with the dashcam
Off. With the car off or no 360 cameras there is no level, and both keys
say "not available" (set on the next watchdog tick, up to 10 minutes
later; at once when another Day and night choice is picked).

### Sessions (built on the hub thread from `telemetry.tick`)

| Key | What | Update |
|---|---|---|
| `trip.live` | the open trip (`LiveTrip`): start, driving time, distance, spent / regen / net kWh, SoC start → now, energy source. `LiveTrip.NONE` when no trip is open. During the 75 s Park grace it keeps its last value (the trip row is already saved in `car.db`); it becomes `LiveTrip.NONE` when the grace ends or a trip edit ends the trip | on each tick while a trip is open, only when a shown value changes (0.1 km, 0.01 kWh, whole minutes); not during the Park grace |
| `parking.temp_trail` | outside temperature during the stay in Park (`TempTrail`): 10-min buckets, empty while the head unit sleeps, plus the true lowest and highest reading of the stay (`min()` / `max()`) | on each tick while parked, when the trail changes |

`trip.live` uses the same `DrivingConsumption` rules as the stats pages, so
the home card and the finished trip agree. After an app restart mid-trip it
replays the trip's rows once, then adds one tick at a time.

### Events

`trip.completed` (a trip row was saved: at the shift to Park when it
qualifies), `trip.changed` (a trip row was saved, or taken back because the
car drove again inside the 75 s Park grace), `charge.completed`, `charge.cost_updated`,
`charge.dismissed`, `parking.changed`, `valet.changed`, `valet.progress`,
`diary.changed`, `toll.changed` (a toll passage or booth was found or
edited), `parking_cost.changed` (a parking price was saved or cleared).

### Today's Stats page (`StatsHub`), only while the Stats page is on the screen

| Key | What | Update |
|---|---|---|
| `stats.today.day` | today's totals: km, time, speeds, energy, battery, height; the header, the Driving card and the Consumption card | when one of these numbers changes |
| `stats.today.charging` | today's charging summary; the Charging card | when a charge changes |
| `stats.today.sessions` | today's trips, charges, Valet stays and parking prices; the sessions list | when a session or a price changes |
| `stats.today.map` | today's routes and charge places; the map | when a route gets a point or a charge place changes |

These keys are a copy for the screen, not a second count. `car.db` is the
only truth. One function reads it (`DailyStatsView.loadToday`, the same load
every other day uses), and the keys carry its result; nothing else writes
them. The read runs on `StatsHub`'s own thread, on each `telemetry.tick` and
on each event that changes a trip, a charge or a cost, and only while the
page is on the screen. The hub sends a key only when its value changed, so
each card is drawn again only when its own data changed. Each value is a
`StatsHub.Part`: equal when the data of its part is equal.

Other days and the Week / Month / Year views do not use the hub: the page
reads them from `car.db` once, and again when an edit event arrives.

### Speed limit (`SpeedLimitHub`), only with "Detect tolls via OpenStreetMap" on

| Key | What | Update |
|---|---|---|
| `road.speed_limit` | the speed limit of the road the car is on, km/h (Integer), from OpenStreetMap `maxspeed` (also `maxspeed:forward` / `:backward`). The road is the nearest one within 30 m that goes the car's way (heading within 35°; one-way roads count one way only). `NOT_AVAILABLE` when no road with a limit is found, the tile is not downloaded yet, or the switch is off | on each `location.fix` change at 8 km/h or more with accuracy 35 m or better; slower or worse fixes keep the value. With no road found, the last limit stays for 150 m while the car keeps its heading; a turn of more than 45° clears it at once. A road whose end the car has passed by more than 8 m does not count. The road is looked up 2 s ahead of the fix (speed × 2 s along the heading), and at the fix itself when nothing is there, so a turn shows the new street sooner. Another road must win two fixes in a row before it replaces the one shown (two carriageways side by side). With no fix (`location.fix` not available, 10 s without GPS) both keys go to not available; a poor fix more than 150 m from the last match clears them too |
| `road.name` | the name of that road (String), OSM `name`, else its number `ref` (e.g. "SP-348"). Goes with `road.speed_limit`: kept and cleared with it. `NOT_AVAILABLE` when no limit is known or the road has neither | with `road.speed_limit` |

The car itself gives no limit: its sign camera value
(`DHU_ROAD_CAMERA_LIMIT_SPEED`) and both navigation values are empty on
the owner's car. **Read by `ClusterText`**, which shows the limit on the
cluster's song line and the road name on its singer line (Config switch
"Speed limit on the cluster").
The limits come from the same coarse 0.5° tiles (~55 km) as tolls, and
behind the same switch: the route is never sent. Only motorway, trunk,
primary, secondary and tertiary roads (and their ramps) that carry a limit
tag are downloaded. A tile is downloaded in Park with internet (the tile
where the car is, and the tiles of the last trip), at most 6 per pass, and
again after 30 days; the lookup then runs on the car with no signal. A new
area has no limit until the next stop with internet. On the owner's trips
(2026-12-02), 97 % of the points at 60 km/h or more found a limit
(motorways 100 %, main roads 91 %, motorway ramps 38 %).

## 3. Which value exists in which setup

| Value | Neither | Dongle only | CAN only | Both |
|---|---|---|---|---|
| Pack power, V, A | no | dongle (~0.5 Hz) | CAN (10 Hz) | **CAN** |
| Driving energy (trip kWh) | SoC estimate | measured (dongle) | measured (CAN) | measured (**CAN**) |
| Battery-side charge kWh (`charge_session.kwh_battery`) | no | dongle | CAN | **CAN** |
| Wall-side charge kWh (`charge_session.kwh`) | port A × V | same | same | same |
| Battery temperature | no | dongle | no | dongle |
| SoC with a decimal | no | dongle | no | dongle |
| SoC, whole % | VHAL | VHAL | VHAL | VHAL |
| Climate power | no | no | CAN | CAN |
| Charger mains input (W) | no | no | CAN | CAN |
| ABRP `power`, `voltage`, `current` | not sent | dongle | CAN | **CAN** |
| ABRP `batt_temp` | not sent | dongle | not sent | dongle |

"No" means nothing reports it: the app never puts an estimate in its place,
except the SoC-based driving energy, which is marked "estimated".

## 4. Paths outside the hub (allowed exceptions)

- `EnergyIntegrator` gets **every** CAN sample (10 Hz) and every OBD2
  reading directly, because it integrates each one and the hub delivers
  changes only. CAN wins while `energy.source` is `can` (`EnergyHub` decides,
  once); the dongle's samples are dropped then, so energy is never counted
  twice. When CAN is live but has no power value, the dongle's samples count.
  CAN samples also carry the drive and climate values held at that moment,
  for the trip's energy split.
- `ImuHub` reads the accelerometer at 16 Hz on its own thread, because the
  hub cannot take that rate. `ImuFilter`, the bump detection for the diary
  and the art read that stream, with the CAN speed of the same moment. The
  hub gets the 1 Hz `imu.*` keys in addition.
- `AbrpUploader` reads `EnergyIntegrator.meanPowerKw`, the mean battery
  power over the last 6 s of those samples, because the hub keeps only the
  latest value. It is from the same source as `energy.power_kw` (the mean
  starts over when the source changes); with too few samples ABRP gets
  `energy.power_kw` instead.

## 5. What is saved on the car

| Where | What | When |
|---|---|---|
| `car.db` `telemetry_sample` | the 30 s snapshot, incl. `battery_temp_c` (dongle), `climate_kw` (CAN), and `drive_mode` / `regen_mode` (from `car.drive_mode` / `car.regen_mode`) | every 30 s; parked samples kept 90 days, the samples of trips, charges and Valet stays kept for good |
| `car.db` `trip`, `charge_session` | per trip / per charge totals; on a trip CAN measured (≥ 90 % of its time), where the energy went, raw: `can_net_kwh`, `drive_spent_kwh`, `drive_regen_kwh`, `climate_raw_kwh`, `climate_on_s`, `fan_kwh` (read through `sensors.EnergySplit`); `charge_session.lat` / `lon` where it charged (with "Record trip routes" on) | when the trip or charge ends |
| `car.db` `trip_point` | the route (`state.RoutePoints`): time, lat, lon, altitude, GPS speed, bearing, accuracy, `drive_mode`, `regen_mode`, `power_kw` (`energy.power_kw`), and the trip's `spent_kwh` / `regen_kwh` so far. Raw, for later analysis | every 5 s while out of Park, only after 25 m of movement, with "Record trip routes" on (default on). `trip_id` is NULL until the trip is saved; points of a trip too short to keep are deleted. Kept for good |
| app internal storage `files/speed-limits/tile_<south>_<west>.bin` | the roads with a speed limit of one 0.5° tile (`SpeedLimitIndex`): points and limits, about 1 MB for São Paulo. A cache, not data: deleting it only means a new download | downloaded in Park with internet, again after 30 days. Not in backups |
| `files/obd2-reading.log` | every dongle reading | while the dongle is connected (5 MB, then restarts) |
| `files/obd2-events.log` | why the dongle gave nothing: connect failures, link lost, rounds with no answer (with the dongle's raw answer) | on each change; a repeat at most once a minute (1 MB, then restarts) |
| `files/abrp-attempt.log` | every ABRP send and its payload | while ABRP is on (5 MB, then restarts) |
| `files/can-events.log` | Car data (CAN): the app's link to the CAN reader, modehelper's reports (started and why, failed), and each trip with no split and why (for example "app restarted 18 min into the trip") | on each change; the same line at most once per 10 min (1 MB, then restarts) |
| `files/car-events.log` | when the car was locked and unlocked (`LockEventLog`), from `car.door_lock`; ModeHelper's cluster lines (`HelperEvents`): the car's own day/night message, and the head unit's mode sent to the cluster after a car start | lock lines: one line per change of the whole car. Cluster lines: two at every start, at 15 s and 90 s, even when nothing changed, and one each time the car sends its day/night message (1 MB, then restarts) |
| `files/screen-temp.tsv` | `car.screen_temp_raw` with the outside temperature beside it (`ScreenTempHub`), to learn its unit and range | one line per change, at most one a minute (1 MB, then the file moves to `screen-temp.prev.tsv`) |

`files/` is `Android/data/com.geely.drivemem/files/` on the car's storage.
