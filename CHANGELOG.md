# Changelog

## [Unreleased]

## [v0.13.9] — 2026-12-12

### Fixed
- **Tolls go to the right booth.** OpenStreetMap booths carry a compass
  direction, but mappers draw it both ways: on the AutoBAn and the Washington
  Luís it pointed against traffic, so each toll was saved with the booth of
  the other carriageway (the right price, but "sentido Sul" on a north-bound
  trip, and up to 3 min off where the two plazas are apart). The direction now
  comes from the one-way road the booth sits on. A toll also counts only when
  the car is on that road: a Rodoanel ramp booth 30 m beside the Bandeirantes
  is no longer charged to cars that stay on the Bandeirantes. Each toll area is
  downloaded again once, at the first stop with internet. A map server that
  answers with an error page no longer leaves an area with no tolls for 30
  days. Tolls already saved are not changed. Not car-tested.

## [v0.13.8] — 2026-12-10

### Fixed
- **Speed limit on the cluster shows reliably.** The cluster never accepted a
  song text field with zero length, so a song with no singer or album could
  stop the limit from showing. An empty field is now sent as one space. The
  three fields together also stay within 18 CAN frames (the size of the car's
  own media messages): the album is cut first, then the singer, and the limit
  line stays whole. A cut never splits an emoji. Not car-tested.

## [v0.13.7] — 2026-12-10

### Changed
- **Dashcam keeps 30 s in RAM, and the Clip window gains 30 s.** In Events
  mode the recorder now always keeps the last 30 s in RAM (about 60 MB), with
  no flash writes. A manual recording (the camera button or the Dashcam clip
  gesture) starts with all 30 s from before the tap. An automatic event clip
  still takes only the picked **Clip window**, now 6, 10 or 30 s, before and
  after the event. Needs the updated ModeHelper. Not car-tested.

## [v0.13.6] — 2026-12-07

### Added
- **Sensor events inbox & on-device learning (Car Diary & Config → Dashcam).**
  Notable motion and braking events are saved in a reviewable **Events** list
  with tentative labels, telemetry, and a 3-second motion waveform. Tap once to
  confirm or correct what actually happened (after 6 labels, detection adapts
  on-device to your roads and braking feel), or import any event into Car Diary
  with a 5-second trimmed clip.
- **Per-camera car-edge zones for Park monitoring.** `ModeHelper` masks out the
  static car body silhouette and tracks movement along the car-edge contact
  strip of each of the four 360° camera views to cut down false parked-motion
  triggers from reflections and distant motion. Needs the updated ModeHelper.

### Changed
- **Config → Dashcam is in a new order.** The top card has the mode, the
  status, the storage limit and the space in use. The Event triggers card
  has the impact force and the clip window, then the switches for emergency
  braking, Park monitoring and the camera button. "Copy held clips to USB"
  is now above the clip list.
- **Each Dashcam option has an (i).** The small lines below the options are
  gone. Touch the (i) after the name of an option to read what it does, in
  a window with large text.
- **Harder braking vs. impact physics.** Strong braking — including short brake
  stabs, braking over a bump or in a turn, and hard-stop nose-dive rebound — is
  distinguished from impacts using CAN speed change, pulse width, and jerk,
  while high-G impacts always trigger.
- **ModeHelper security & app internals.** Privileged `ModeHelper` broadcasts
  now require an OS-verified `PendingIntent` proof from Drive Assist, SQLite
  runs in WAL mode, static analysis gates (Checkstyle and SpotBugs) are enforced
  in verification, and large UI/MQTT classes were split into focused modules.
  Needs the updated ModeHelper.

### Fixed
- **Valet Mode dashcam now records continuously while the car moves.** In Events
  mode, shifting out of Park previously disarmed parked motion and dropped back
  to RAM standby, leaving only small parked clips and nothing while the car was
  driven. Events mode now records continuously whenever the car is out of Park
  (and for 30 s after parking) during Valet Mode, keeps the RAM pre-roll warm
  while awake in Park, continues seamlessly from parked motion into the drive,
  and no longer cuts the first Valet clip short. Needs the updated ModeHelper.
- **A dismissed Home Assistant panel stays closed across live refreshes.**
  Dismissed panels now match by stable identity instead of raw HTML hash, so
  live-updating cards (such as camera snapshots) stay closed until replaced or
  cleared.

## [v0.13.5] — 2026-12-05

### Added
- **Darkest mode on a finger gesture (Config → Gestures).** A tap, a pinch
  or a swipe can now make the screen dark at once, on any screen, at any
  hour. The Darkest mode switch does not need to be on. A touch or a gear
  change brings the light back; make the gesture again for dark again.

### Fixed
- **The Stats page no longer rebuilds itself each 30 seconds.** On today's
  page, each car reading built all the cards, the list and the map again:
  the page blinked, and the map lost the picked trip. Now each card changes
  only when its own numbers change, the list only when a trip or a charge
  changes, and the map only when a route changes.
- **The Diary page changes only the cards that changed.** An event about
  one thing (a toll found, a charge price saved) built every card again.
  The status icons on the left bar are also no longer placed again each
  10 seconds.
- **Stats and Diary pages start at the top.** Their first row was 16 px
  lower than the left bar and the home cards.
- **The Diary dot goes away when you close a 12 V battery alert.** The dot
  stayed while the battery state was Watch, also after you marked the alert
  as resolved. Now a closed alert turns the dot off; a worse state makes a
  new alert and the dot comes back. An app update no longer writes the same
  alert again.
- **The 12 V battery state no longer counts readings taken while the car
  wakes.** A reading in the minute before the DC-DC starts is taken under
  load and reads low. Some of these counted as rest and could cause a
  false Watch.

## [v0.13.4] — 2026-12-04

### Added
- **Speed limit on the cluster (Config → Integrations → OpenStreetMap).**
  A new switch shows the road's speed limit behind the wheel, where the
  cluster shows the song name, for example **60 km/h**, and the road's
  name where it shows the singer ("Rua", "Avenida" and the like left out). It needs **Detect
  tolls via OpenStreetMap** on (that switch downloads the limits). It shows
  only out of P, with music playing and a limit known; the song name comes
  back otherwise. Off by default, and shown in Config only while the toll
  switch is on. The road is looked up two seconds ahead of the car, so a
  turn shows the new street sooner; another road must win two GPS readings
  in a row, so two roads side by side do not make the limit jump. The
  limit goes after 10 seconds with no GPS (a tunnel). It shows only with a
  song the Music card knows. Limits download only in Park, for the area
  you are in and the areas of the trip you just drove.
- **Screen brightness on a swipe.** In Config > Gestures, a swipe can now be
  **Screen brightness**: up or right is brighter, down or left is dimmer.
  It moves the car's own brightness setting, one step a swipe. Needs the
  updated ModeHelper.

### Fixed
- **AVAS comes back with your sound.** With AVAS off, the car can turn its
  own default sound on again by itself. Drive Assist kept that sound as
  yours, so the next "on" played the first sound. Now it keeps the sound you
  had. Needs the updated ModeHelper.

## [v0.13.3] — 2026-12-03

### Changed
- **Car Diary clips are never deleted by the dashcam.** In v0.13.2 the
  short clip of a diary entry went with the oldest dashcam clips when the
  storage was full. Now it stays until you delete its diary entry. It still
  counts in the dashcam storage limit, like a held clip. Needs the updated
  ModeHelper.
- **Car Diary clips are in the clip list (Config → Dashcam).** A new
  **Diary** chip shows them, when there is one. A diary clip has Play and
  USB; it has no Hold and no Delete, because it goes with its diary entry.
- **OBD2: an old battery value is not shown as live.** A value from the
  dongle that gets no answer three times in a row goes empty, where it
  stayed for as long as the dongle was connected. The list in Config →
  Integrations → OBD2 also shows the number of the highest and of the
  lowest cell.

### Fixed
- **Short messages are big enough to read.** The small pop-up messages
  ("no lyrics for this song", "recording started", and the like) used
  Android's own size, about 2 mm tall on this screen. They are now twice
  as large, on a card, at the bottom of the screen.
- **Climate card buttons show their state.** A button set to Regen or AVAS
  shows the same icon and colour as on the Turbo card, and a Turbo button
  is in the accent colour while a boost runs. They were plain icons.
- **A Home Assistant button says when nothing was sent.** With no MQTT
  link, a Home Assistant button or gesture did nothing and said nothing.
  Now a short message shows.
- **Two-finger gestures: a touch is not taken for nothing.** With a
  two-finger gesture set to Home Assistant and MQTT off, Drive Assist's
  screens still took every two-finger touch and did nothing.
- **Valet Mode hides the Climate card buttons you picked.** A button set
  to Turbo, Regen, AVAS, a dashcam clip, CarPlay or Home Assistant stayed
  on the card, and worked, when Valet Mode started on that screen. Now only
  the climate buttons stay.
- **Hard braking and impacts, three more cases.** Braking that ended
  inside one second, and braking that was still rising in its second
  second, could be saved as an impact. A hit while you brake could be lost
  when the speed signal stopped right after it. The pedal now counts for
  the whole second, braking that goes on is never an impact, and a hit
  that waits for the next second is saved after two seconds at most.
- **Window purge: the button and the gesture share one memory.** Each
  remembered by itself which glass it had opened, so a window opened by
  one and closed by the other could end at the wrong height or stay open.
- **The Record button's timer counts from any start.** It stayed at 0
  when a gesture or the floating panel started the recording.
- **Sun and cameras: the car does not stay Dark by day.** After the light
  readings stopped (the helper restarted, an update), the car could stay on
  the Dark look for up to 10 minutes. Now it goes back to its schedule in
  about 30 seconds. Cleanup also puts the schedule back, and a backup no
  longer carries the "Dark is ours" mark to another moment.
- **Sun and cameras: nothing is set at night.** At night the app set the
  car's choice to Dark every evening, over the schedule. Now it leaves the
  schedule alone while the schedule is dark by itself.
- **Sun and cameras with the dashcam Off: no camera icon in Park.** With
  Park monitoring on, the left bar showed the camera as watching, and the
  full motion watch ran, with the dashcam Off. Needs the updated ModeHelper.
- **Sun and cameras: the light reading starts again by itself.** After one
  failed read the cameras stayed on with no reading until the next car
  start. Now it tries again after 5 minutes, and the helper remembers the
  choice when it restarts. Needs the updated ModeHelper.
- **Dashcam: Continuous records again with Sun and cameras picked.** With
  **Sun and cameras** on (Config → Appearance) and the dashcam on
  **Continuous**, no clip was written while you drove: the app took the
  camera light reading for the Park motion watch. Events mode and the
  Record button were not affected. Needs the updated ModeHelper.

## [v0.13.2] — 2026-12-02

### Changed
- **Record is no longer on the left bar.** The button that starts a long
  recording by hand moved out of the bar. Pick **Dashcam clip** for a
  Climate card button or a finger gesture in **Config → Gestures**; the
  card button shows the time while it records. The floating panel keeps
  its Record button. If you used the bar button, pick the action once.
- **Camera icon on the left bar: pale when armed, full colour when
  recording.** It was solid blue when armed and solid red when recording.
  Now it has one colour and no red: washed-out while the cameras are on and
  nothing is written, full while a clip is written. **Record** uses the
  same colour while it records.
- **Sun and cameras: a dark place no longer changes the car's times.** In
  a garage or a tunnel the app now sets the car to its Dark look, and back
  to its schedule when the cameras see light again. Before, it moved the
  car's dark time. The two times now always show the sun's times.
- **Day and night card, clearer (Config → Appearance).** Two named groups.
  **The car goes dark**: **Car's times**, **Sun**, **Sun and cameras** (were
  "Follow the car", "Follow the sun"). **Drive Assist stays**: **Light**,
  **Dark**, **Same as the car** (was "Auto"). The note under the tiles is
  gone; a theme with one look only does not show the second group.
- **A copy of the database before each upgrade.** When a new version
  changes how the app stores its data, the app first keeps a copy of the
  old database in its own folder (the newest upgrade only). The daily
  backup is still there too.

### Fixed
- **Car Diary clips no longer fill the storage.** The short clip saved
  with a diary entry was never deleted. Now it counts in the dashcam
  storage limit, and the oldest clips go first, the same as other clips.
  The diary entry stays. Needs the updated ModeHelper.
- **Daily charge totals count every charge again.** A day's charge count,
  kWh and cost left out each charge whose card you had closed. That
  happened when you typed a price, or when the app recounted the day. The
  update recounts every day that has a charge. The cost of ownership was
  not affected.
- **Hard braking is no longer an impact.** A hard stop with the brake pedal
  went to the diary and the dashcam as a front impact. Now it is braking
  when the pedal is pressed, the push is backward and holds, stays under
  what the tyres can give (1.1 g), and nothing pushes to the side or up.
  When the braking starts in the middle of a second, the app waits one
  second: if the braking goes on, it was braking. A hit while you brake
  still counts; with the pedal pressed it can show one second later.
  Checked with a real hard stop in the car's own record.
- **Theme tiles: the picture has round corners.** Its square corners came
  too near the tile's round outline.
- **Music card: lyrics for YouTube Music over Bluetooth.** The player adds
  a note after the artist ("Video available"), and the lyrics search found
  nothing with it. The note is now cut off.
- **Music card: no old CarPlay video after the phone leaves.** CarPlay
  kept its last title after it disconnected, and the card showed it for ten
  minutes. A stopped CarPlay or Android Auto title now goes with the phone.

### Added
- **More battery values from the OBD2 dongle (Config → Integrations →
  OBD2).** The battery's own state of charge, the highest and lowest cell
  voltage and temperature, the power the battery allows in and out, the
  charge socket temperature, and the Ah charged and discharged in the
  battery's life. Read one at a time, so the dongle is not slower.
- **Cruise control state is recorded while you drive.** Off, armed or
  active goes into the motion log (`imu-summary.tsv`, new last column), and
  an impact, bump or emergency brake line in a dashcam clip ends with
  `CRUISE ON` when cruise control was on. The car does not give the set
  speed. Needs the motion sensor and the CAN reader.
- **Battery health with no dongle.** The car gives its battery's state of
  health itself (999 on the car when the dongle read 99.9 %). The battery
  health card and ABRP now use the car's value. The dongle's value is used
  only when the car gives none.
- **The screen's temperature is recorded.** The head unit gives the
  temperature of its own screen, which follows the cabin's. The app writes
  the car's raw number and the outside temperature to `screen-temp.tsv`,
  at most once a minute. The unit is not known yet, so nothing is shown.
- **Every finger gesture has an action you pick (Config → Gestures).**
  Three, four and five fingers each have three settings: swipe up / down,
  swipe left / right, and a tap. A swipe sets the temperature, the comfort
  ruler, the fan or the volume (up or right is more), goes to the next or
  previous song, or swaps with CarPlay or Android Auto. New one-shot
  actions: play / pause, Back and the garage gate. Two fingers have a tap, pinch in and pinch out, on Drive Assist
  screens only (other apps use two fingers themselves). A tap or a pinch
  runs one action from a list. Nothing changes until you pick: the 3-finger swipes and the 4-finger sideways
  swipe do what they did, and the new gestures do nothing. Not car-tested.
- **Gestures and buttons for Home Assistant.** A gesture or a Climate card
  button can be set to Home Assistant 1, 2, 3 or 4. The car then sends one
  MQTT message, and an automation in Home Assistant does the work (lights,
  a door). A swipe also says its way, for "more" and "less". They show as
  triggers of the Drive Assist device, and only with MQTT on. See
  docs/MQTT-GUIDE.md. Not car-tested.
- **Climate card buttons you pick (Config → Gestures).** The buttons under
  cooling and heating can each be recirculation, the window purge, the rear
  defroster, climate off, Turbo, Regen, AVAS mute, a dashcam clip, or open
  CarPlay or Android Auto. There are three; one set to nothing does not
  show. This takes the place of "Rear defroster button on the Climate card"
  in Config → Elements: if you had it on, it is Button 3. Not car-tested.
- **Music card: Previous button, and Play/Pause shows one icon.** The
  three music cards now have Previous, Play/Pause, Next and Lyrics. The
  Play/Pause button shows Pause while a song plays and Play while it does
  not. Not car-tested.
- **Lyrics: the lines glide.** When the song goes to the next line, each
  line slides up to its new place and grows or fades on the way.
- **Day and night: sun and cameras (Config → Appearance).** A third tile,
  only on cars that report the 360 cameras. It is **Sun**, and the car also
  goes to its dark look where the cameras see little light: a garage, a
  tunnel, a storm, a dawn that is still dark. The dark look comes after a
  minute of little light, so a bridge changes nothing. It goes after 20
  seconds of light. The cameras never make a night light. Every screen
  follows, because the car itself does the change; CarPlay follows too when
  the CarPlay night fix is on. The light is read from the cameras' picture,
  one frame every 5 seconds. The cameras stay on for it while the car is
  on, also with the dashcam **Off** and in Park; nothing is recorded for
  it, and the left bar shows no camera icon for it. Each change
  writes a line in `car-events.log`. The two light limits come from one
  evening of parked clips; noon and driving are not measured yet. In Park
  the reading rides on the parked motion watch (about 2 % of one processor
  core, as before); the cost while driving is not measured yet.
- **Trip page: colour the route by road score.** Touch the colour key under
  the height chart to colour the route and the height chart by road score;
  touch it again for speed. Each stretch has the colour of its own road
  score: green is smooth, red is rough or a hard bump, grey has no
  motion-sensor data. The touch works only on a trip that has road data.
  Not car-tested.

## [v0.13.1] — 2026-11-30

### Added
- **CarPlay night fix (Config → Integrations).** Under a bridge, in a
  tunnel or in a garage the car's lamps come on, and CarPlay goes dark and
  then light again. With this on, the lamps no longer tell CarPlay "night":
  it follows only the head unit's own day/night. Off by default. ModeHelper
  makes a copy of the car's phone projection service on the car, with that
  one call removed, and mounts the copy over the original; the car's own
  files are not changed. It does this only when the service is the version
  the change was made for (1.4.8.260128023317), and puts the copy back
  after each car start. Turn on and Turn off wait for Park, because the
  service restarts and an open phone session restarts with it. If the
  service crashes, the copy is taken off and the switch goes off. Turn off,
  or Cleanup, brings the factory service back. The same change, made by
  hand, ran for a day on the car with no flicker and no crash; the switch
  itself is not car-tested. Android Auto gets the same signal from the same
  service; that is not tested.
- **Dashcam clips on the trip map.** A trip's page marks each event clip,
  held clip and hand-started recording on the map, where the car was when
  it began. Touch a mark to play it. With a continuous recording, pick a
  place on the height chart and touch **Play clip**: the video opens at
  that moment.
- **Power in the dashcam subtitle.** The line shows the battery power in
  kW while the car is out of Park (`+12 kW` drawing, `-18 kW`
  regenerating).
- **Day and night: follow the car or follow the sun (Config → Appearance).**
  Two tiles, each with its two times. **Follow the car** is how it was.
  With **Follow the sun**, the car's own day/night schedule changes at
  sunrise and sunset where the car is, not at its fixed 06:30 and 18:00.
  Darkest mode now has its own card, with less text. The car still
  does the change itself; Drive Assist only sets the two times of the car's
  schedule, and works them out from the car's place with no internet. A car
  set to always Light or always Dark stays there. Pick **Follow the car**, or
  run Cleanup, and the car's own times come back. With no place yet, or where
  the sun does not rise or set that day, the times stay as they are.
  On the car, the two times were set from the sun; the change at sunset and
  at sunrise is not car-tested yet.

### Changed
- **Straighter pictures in the clip player.** The single camera views and
  Orbit now use the car's own camera calibration: where each camera is, how
  it points and how its lens bends. Things that stand up are upright, the
  left and right views are level, and in Orbit the pictures of two cameras
  meet with less of a break. The front camera's angle is measured from
  recorded clips. Not car-tested.
- **Fewer car reads while nothing needs them.** The dashcam subtitle no
  longer reads the speed limit while the car stands still, and reads nothing
  while the cameras give no picture. The cabin light and the tyre warning are
  not read while the screen is asleep, and the charging current is not read
  without a cable. Less work for the head unit with the car off.

### Fixed

- **Trip scores came back empty after the car slept.** After the head unit
  sleeps, its motion sensor can stay silent until a reboot, so trips had no
  Driver and Road score, no bump marks on the map and no impact events.
  Drive Assist now sees a sensor that sends nothing for 20 seconds while
  the car is out of Park, and ModeHelper restarts the head unit's sensor
  chip (through the local root shell, at most once in five minutes, twice
  in one drive). The sensor is back in about two seconds. `car-events.log`
  gets a line for each request and for the data coming back. Trips already
  recorded without scores stay without them. The restart was done by hand
  on the car, in Park; the automatic path is not car-tested.
- **The PIN for Config is a page of its own.** The keypad was a window that
  did not cover the whole Config page. Config now opens after the PIN page,
  and the PIN page closes by itself when a trusted phone or Wi-Fi appears.
- **A trusted Wi-Fi with more than one router is known again.** A home mesh
  has many routers; the car knew only the ones heard on the day you trusted
  the network, and asked for the PIN on the others. A network the car is
  connected to with its password now counts by its name.
- **The trusted Bluetooth phone counts when it is near, not only when it is
  connected.** The car now asks the paired phone if it is there.
- **The trusted iPhone on the cable stays known after the app restarts**
  (an update in the middle of a CarPlay session made the PIN come back).

## [v0.13.0] — 2026-11-29

### Added
- **Finger gestures (Config → Gestures).** Three fingers up or down change
  the car's temperature by 1 °C; right or left change its fan by one level.
  Four fingers sideways swap Drive Assist and CarPlay or Android Auto. A 4-finger and a
  5-finger tap each run an action you pick, such as the rear defroster.
  They work on every Drive Assist screen. **Also on other apps' screens**
  (off at first) makes them work over the map, music, CarPlay and Android Auto too; that
  app also gets your fingers. The swipes can move the comfort ruler instead
  of the car's own climate. Over other apps' screens, a small touch reader
  runs as root: ModeHelper starts it, and it only reads the touchscreen.
  Not car-tested with Android Auto.
- **Optional DriveSync v1 companion sync (build your own server).** Off by
  default, configured under **Config → Integrations → DriveCompanion**. Syncs
  daily stats, trips, GPS routes, charging sessions, tolls/parking, car diary
  entries, battery health readings, Valet stays, trip joins and splits, and the
  trimmed Car Diary clips (only when the server offers `blobs.v1`) atomically
  over an open HTTP/JSON standard (`protocol/v1/`), and optionally accepts
  two-way inbox edits (`inbox.v1`): your server can then change charge,
  parking and toll costs, toll places, diary entries, trip joins and splits,
  and service intervals. It syncs every 5 minutes and after trips and charges,
  on any network. While it is on, Phone access **Auto** does not start the
  phone page on home Wi-Fi. The app now allows plain `http://` addresses;
  use `https://`, because over plain HTTP the data and the token are not
  encrypted. Requires building or self-hosting your own DriveSync v1 server.
  Upgrades local storage to `CarDb` v41 with an ordered `sync_journal`
  outbox. Not car-tested.
- **Phone button on the left bar.** It shows while CarPlay or Android Auto
  is connected. Touch it to go to that phone screen. It does not show in
  Valet Mode. Android Auto is not car-tested.
- **Dashcam modes: Off, Events, Continuous (Config → Dashcam).** **Events**
  keeps the last 6 s or 10 s in memory, with no writes to storage, and saves
  a clip only on a trigger: an impact (with its side) above 10 km/h,
  emergency braking above 15 km/h with the brake pedal, motion while parked
  (with Park monitoring on), or the camera button. With Park monitoring off,
  Events pauses 30 s after you shift to P. **Continuous** records 5-minute
  clips as before; there an event only adds a tag to the subtitles. The
  camera button on the left bar and on the floating panel starts a manual
  recording. It is kept from rotation, and it stops at 30 minutes or when
  the car goes off. Clips get tags and filters, and trimmed Car Diary clips
  now come with their subtitles. Continuous stays the default; a car where
  recording was off starts in Off. Real impacts and emergency braking are
  not car-tested.

### Changed
- **The comfort ruler shows a hotter or colder setpoint.** When the climate is
  between marks (set on the car's own screen, or by a 3-finger swipe), the
  hollow mark now sits where its heating or cooling effort is. A car set to
  27–30 °C shows on W3–W4, not on W2. Taps work as before.
- **A trip can be opened and edited as soon as you put the car in P.**
  Before, the trip showed only 75 s later. The 75 s wait stays: if you drive
  again inside it, it is still the same trip. If you edit a trip, a toll or
  a parking price inside the 75 s, the trip ends at once, and the next drive
  is a new trip. A trip now ends at the shift to P, not 75 s later. Not
  car-tested.
- **Wider left bar, tighter cards.** The left bar is as wide as the CarPlay
  bar, with bigger buttons and the status icons in one row. The gaps between
  cards are smaller on every screen.
- **Car data (CAN) is always on.** The switch in Config → System is gone;
  the card still shows the reader's status. A car where the switch was off
  starts to read CAN again.
- **Trip screen: no Efficiency line under the Energy by use chart.** The
  chart already shows Wh/km. Trips with no chart keep the line.
- **The Bluetooth PIN fix no longer writes `/system`.**
  `bt-pin-fix/apply-pin-1234.sh` now mounts a changed copy of the PIN file
  over the original; `revert-pin-0000.sh` takes it off. A reboot also takes
  it off. The commands are the same. Not car-tested with a real pairing.
- **ModeHelper pairs a Bluetooth device with its PIN in one command.**
  `BT_PAIR` with a PIN other than 0000 now mounts the PIN file, pairs, and
  takes the mount off by itself, in Park only. Cleanup also takes the mount
  off. Not car-tested with a real pairing.

### Fixed
- **Valet Mode hides more.** The floating panel over other apps no longer
  shows Turbo, Regen, AVAS or the dashcam button in Valet Mode, as the home
  screen already did. Finger gestures are off in Valet Mode. Not
  car-tested.
- **A downhill trip shows its real efficiency.** When regen gave back more
  than the trip used, the battery ends a little fuller. The efficiency now
  shows that, below zero (for example -5 Wh/km), in the trip list, the
  day's efficiency, the live trip badge and the CSV. Before, it showed only
  the energy spent (121 Wh/km on a trip with -0.0 kWh net). Not car-tested.
- **Energy by use chart: a battery that ended fuller.** It now shows on the
  right, as "To battery", and the two sides of the chart add up. Before, it
  showed "Battery 0" and the right side came up short. Not car-tested.
- **A charge left plugged in ends when the battery is full.** Before, the
  charge stayed open until the cable came out: the card still said
  "charging", and "Time at 100%" started only at unplug. Now, after 10
  minutes at 100%, the charge ends at the time it reached 100%. Not
  car-tested.
- **The cluster no longer stays light at night (or dark by day) after a
  start.** When the day/night switch time passed while the car was off, the
  screen behind the wheel kept the old mode. After each car start, ModeHelper
  now sends it the head unit's mode, 15 s and 90 s after the start, and
  writes each send to `car-events.log`. Not car-tested.
- **CarPlay no longer shows as connected with no phone.** The app took the
  car's CarPlay music link as a sign of a phone; the car keeps that link
  with no phone at all.

## [v0.12.1] — 2026-11-28

### Added
- **Rear defroster button on the Climate card.** Turn it on in Config →
  Elements. It sits next to recirculation and the window button, and lights
  up while the defroster is on.

### Fixed
- **An update is checked once more right before it installs.** The helper
  and the setup installer look at the gear and at charging again just before
  the install starts. An install does not start out of Park or during a
  charge.
- **The update window opened from Config closes when the car leaves Park.**
  Before, only the window on the home screen did.
- **A repeated "force" update command is ignored.** The word is now read as
  a whole word, and a retained copy that the broker sends again does nothing.
- **Dates and car values are safe across threads.** Date formatting no
  longer shares one formatter between threads, and values published from
  another thread are handed to the car thread.

### Changed
- **The setup installer shows the driver release notes** of the newest
  version, not the full technical changelog.
- **The build checks more.** The helper and the installer are compiled and
  checked on every push, and Android Lint errors now stop the build.

## [v0.12.0] — 2026-11-27

### Added
- **Trip scores: driver and road.** Each trip now gets two scores from 0 to
  100, from the head unit's motion sensor. **Driver** is how smooth the drive
  was: hard brakes, launches, sharp turns, and slowing with regeneration.
  **Road** is how rough the surface was, with the hard bumps counted. Open a
  trip from the stats page: the scores are with the trip's numbers, with a
  line for the events and an **(i)** that explains them. The trip map marks
  each hard bump. Only trips recorded from this version on have scores, and
  a trip needs 20 seconds of movement. A Valet stay shows the same scores on
  its detail screen, and a bump there opens the dashcam clip of that moment.
- **Valet Mode locks the screen down.** While Valet Mode is on, the home
  screen shows only Climate and the Valet card, and the music volume goes to
  zero when it starts. Config is closed until Valet ends; with a PIN set,
  the PIN opens it.
- **Config → Security: a PIN.** Set a PIN of 4 to 6 digits and choose what it
  guards: ending Valet Mode, opening Config, or both. With no PIN set,
  nothing asks for one. The PIN is not asked while the car sees something of
  yours: your iPhone on the USB cable, a known Wi-Fi router, or a trusted
  Bluetooth phone or beacon. Valet can end by itself when that trusted phone
  comes back. **Forgot PIN?** works with a trusted device near, or when the
  car is parked at the safe place you saved. The PIN stays on the car: it is
  not in backups.
- **Tolls from OpenStreetMap.** Turn on **Detect tolls via OpenStreetMap**
  under **Config → Integrations → OpenStreetMap** (off by default). The car
  then marks each toll plaza and Free Flow gantry it drives through, also on
  trips made before the toll places were downloaded. Tap a toll on the trip
  screen to set its price; the price is remembered for that booth. Tolls
  count in the Car diary's cost of ownership. The car downloads the toll
  places of wide areas (about 55 km across), never your route.
- **Join and split trips** (#210). A short stop no longer has to cut a drive
  in two. On the stats page, tap the link icon on Sessions, then the first and
  the last trip: everything between them (other trips, stops, a charge on the
  way) turns blue, and **Join** makes one trip of it. On a trip's screen,
  **Split** cuts it at a place where you shifted to P: the first one is
  picked at once, **‹ ›** step through the others, and the two new trips show
  before you commit. **Undo join** and
  **Undo split** put the trips back: the recorded trips are never changed. The
  height chart labels its toll lines, and a joined trip's stops and charges;
  the shifts to P show only while splitting. Exports keep the trips as recorded.
- **Odometer on trips and charges** (#210). Each trip shows the odometer at
  the start and the end, and each charge the odometer at plug-in: on the stats
  lists, the trip's route screen and the charge's page. The trips CSV has two
  new columns at the end, `odometer_start_km` and `odometer_end_km`. Handy for
  an expense app that logs by odometer.
- **Parking prices.** Tap a **Parked** line on the stats page to type what
  the stop cost: a car park or paid street parking, with an optional place
  name. The car remembers the place: the next stop there offers the name and
  the last two prices as one-tap buttons (street parking takes the prices of
  street stops nearby). The Valet card and the Valet screen have a **Cost**,
  and the home Parked card has a **+ R$** button for the stop you are in.
  The trip screen shows the parking on arrival and the trip's tolls +
  parking, and the Car diary's cost of ownership counts parking with the
  tolls in its road group. The price dialog shows where the car was parked
  when OpenStreetMap maps are on.
- **Stats: a Parking filter.** Next to Trips and Charges, **Parking** lists
  the parked stops (15 minutes or more, or priced) and the Valet stays. It
  replaces the Valet filter. The counts are on the filter buttons only; the
  "7 trips · 0 charges" line above them is gone.
- **Tolls: add one the car missed.** On the trip screen, touch the height
  chart where the toll was and tap **+ Add a missed toll**. Later trips in the
  same direction find it too. Each toll now also shows as a mark on the
  height chart.
- **Phone access: app version.** The phone page shows the installed Drive
  Assist and ModeHelper versions at the bottom, or says that ModeHelper is
  not installed. One tap selects the text, so
  you can copy it into a message or an issue.
- **Phone access: tolls and parking.** Edit toll booth prices (also both
  directions, or off) and parking costs with the phone keyboard, and
  download both as CSV.
- **Car diary.** A new page on the stats screen (third icon) for what you do
  to the car and what it costs: maintenance, tires, fluids, fees and
  insurance, accessories, parking, tolls and tickets. It shows what is due
  next, by distance or time, and the cost of ownership for the period you
  pick (money, per km or percent). Change the intervals, or give any item
  its own schedule, under **Config → Maintenance**. Export as CSV to a USB
  stick or your phone.
- **Car diary: impacts.** The car's motion sensor notes a hard bump while
  driving; in Park the diary asks whether to keep it, with the place on the
  map and, on a car with the dashcam, a 5-second clip. Three sensitivity
  levels, or off, under **Config → Maintenance**.
- **Car diary: battery health.** The main battery's numbers and a 60-day
  chart of the 12 V battery at rest. Readings taken while the car wakes or
  just after a recharge have their own colour and do not count against the
  battery.
- **Car diary: pick-up date.** Under **Config → Maintenance → My car**, set
  the day you got the car (and its odometer then, for a used car). An item
  with no entry yet, such as the first service, then counts its months from
  that day and not only the distance.
- **Car diary: postpone an item.** When the shop looks at a part that is due
  and says to wait, add an entry for that item and pick **Postponed** with
  the odometer (or the day) to wait for. The diary keeps the note, stays
  quiet until then, and does not count the part as changed.
- **Car diary: a ticket finds its place.** Type the hour on the notice and
  the diary takes the place and speed from that day's saved route.
- **Right-hand drive (RHD) layout.** Detected automatically from the car's
  steering-wheel side on first start, and changeable anytime under
  **Config → Appearance → Driver side** (**Left** or **Right**). In
  right-hand mode, the home sidebar, card columns, full-bleed art, floating
  overlay, settings sidebar and two-pane layouts mirror to keep primary
  panels on the driver's side while card contents, menus, controls, charts,
  maps, calendars and text stay left-to-right. Backups keep your choice. Not
  yet checked on a real right-hand-drive car.

### Changed
- **Lyrics give way, and come back when you ask.** The big lyrics card goes
  back to its normal size when other cards need its room: a second column of
  cards, or the Home Assistant panel. Tap **Lyrics** again and it grows back
  over the second and third columns, on top of the cards there; **✕** shows
  them again. It gives way again when more cards come. Before, the tap only said there
  was no room.
- **Trip screen: tidier numbers.** Every unit is smaller and dimmer than its
  number. The odometer is on the same line as the distance. The toll button
  is the same size as the buttons beside it, and they no longer touch the map.
  On the height chart, a charge or a stop keeps its mark when a toll is close to it. The map marks a charge made
  at a stop inside the trip, such as on a joined trip.
- **Window targets go in steps of 10** (#208). In Config > Doors, each
  window's open target is now set with ‹ and ›, one row per window like
  Config > Maintenance, from 0 (stays shut) to 100.
  The glass shows no movement below 10, so a typed 5 did nothing. An old
  typed value moves to the nearest step: 5 becomes 10.
- **A new comfort ruler: one tap, one small change** (#209). The ruler was
  5 cooling steps, and one tap could swap the fan, the temperature and the air
  direction together: the fan could jump from 1 to 6. Now it is one list of
  small moves: 10 cooling marks and 5 heating marks. A tap goes to the next
  mark and changes one setting. Cooling starts gentle: outside air, then the
  AC at fan 1 with the air on the glass, so no cold air hits your arm. Air to
  the face and the loud fan speeds come last. Heating starts as a little warm
  air at the feet. The first tap from off is always the gentlest mark.
  - **After a change on the car's own climate screen**, a tap moves only the
    setting that is out of line, one place. It no longer applies a full preset.
  - **The bar is a level meter**: 10 grey marks when off; they fill with
    colour as you tap.
  - **Touch the bar to go to a mark at once.** Touch a mark, or slide a
    finger along the bar and lift it: from off to C7 is one touch. The touch
    area is higher than the bar. The two buttons stay for small moves.
  - **One list for all weather**: a mark always does the same thing. The
    ruler no longer changes the climate by itself when the weather changes.
  - **Learn mode is gone.** The marks are fixed, so the Climate page of the
    settings is removed. What the old ruler learned is not used.
  - **Home Assistant / MQTT**: the comfort `pointer` now goes from 10 (most
    cooling) to -5 (most heating); `cool_max` is 10.
- **The climate log saves more.** Each row of the climate log now also has
  where the air goes (face, feet, glass) and the rear window defogger. This
  is data for a better comfort ruler (#209).
- **Stats: tap the map for all routes.** The map beside the sessions has no
  title or button any more. Tap it to see every route of the day, week,
  month or year you are looking at.
- **The Settings PIN covers the screen.** The keypad now sits on a plain
  background, so the Settings page cannot be read behind it.

### Fixed
- **Trip screen: a stop's mark on the height chart was a blank white box.**
  It now shows its parking icon and the time parked.
- **Old trips no longer turn into 0 km.** A trip reads its distance,
  odometer, battery and energy from the 30 s readings, and readings older
  than 90 days were deleted. From about 90 days after recording started, old
  trips would have shown 0 km and 0 kWh. Now only the parked readings between
  trips are cleaned up after 90 days; the readings of trips, charges and Valet
  stays are kept, so old charges also keep their detail charts.
- **Drive mode and regeneration come back after a remote A/C start.** When
  the car was woken from the phone app with nobody inside, the restore gave
  up before you got in. It now tries again when the screen comes on.
- **The cameras stay closed when the car is off.** ModeHelper no longer opens
  them when it starts with the car off and the screen off.
- **Tire pressure is due by time only**, not also every 1,500 km.

## [v0.11.5] — 2026-11-27

### Fixed
- **Drive mode and regeneration are remembered across a car start (#201).**
  Drive Assist now remembers the drive mode and the regeneration level the
  car is set to. It does not matter where you changed them: the car's own
  screen, Drive Assist, or the Regen cycle button. It puts them back in Park
  when the car starts. Before, only a choice made in Config was saved, so a
  mode set in the car came back as the default. Turbo and the Strong-regen
  toggle stay temporary and are not saved.
- **AVAS mute and AEB come back at start (#201).** A choice made in Drive
  Assist is put back after each start. AEB turned off in the car's own
  screen stays temporary; AEB turned off in Drive Assist stays off until
  you turn it on there.

### Changed
- **Config > Drive mode has no "Restore at car start" switches.** The
  switches under Advanced are gone. The restore is always on for drive mode
  and regeneration.

## [v0.11.4] — 2026-11-27

### Fixed
- **The crack-windows button closes windows set to open only a little.**
  With a window's target below 14 (of 100) in Config > Doors, the button did
  not see it as open, so the next press tried to open it again instead of
  closing it (#208).

## [v0.11.3] — 2026-11-23

### Added
- **Music card: an icon when the lyrics have no timing.** Some songs have
  only plain lyrics, which do not move with the song (tap the lower half to
  go down a line, the upper half to go back). A small struck-through clock
  now shows at the top of the lyrics card while they are up.
- **Music card: the sound settings button is an equalizer.** The gear in
  the card's corner, which opens the car's sound settings, is now three
  sliders.
- **Music card: press and hold the cover to reload it.** A wrong cover kept
  from another song no longer stays. Holding the cover makes the car forget
  that album's kept cover and take the phone's cover again.
- **Music card: fix lyrics that are early or late.** Tap the lock at the
  top of the lyrics card, then tap each line as it is sung. One tap moves
  every line; more taps also fix lyrics that drift. The car keeps the fix
  for each song; the turning arrow undoes it, and so does holding the
  cover.

### Changed
- **Charging stats uses the Stats page's charging event card.** Both
  Charging stats and the daily Stats page now share one charging-event card
  layout (plug icon, time range and duration, and four aligned columns for
  battery, energy added, average power and cost). The Home screen keeps its
  own compact finished-charge card. Tapping a charge on the Stats page now
  opens the full charge page, and tapping its Cost column opens the price
  dialog directly.

### Fixed
- **Climb and height no longer count GPS height jumps.** GPS height can
  jump by 100 m or more while the car is stopped or slow, at the start of a
  trip, or right after a tunnel. A change steeper than any road (15 m of
  height per 100 m driven) is now left out of the trip's climb (↑ ↓), the
  day's highest point and the height chart. GPS height is also not used in
  the first 90 seconds of a trip, while it settles, and the chart leaves out
  points with a vague GPS position. On a trip on 2026-11-23 the climb went
  from ↑318 ↓270 m to ↑168 ↓126 m. Trips already saved keep their old
  numbers; their height chart is cleaned when it opens.
- **Music card: the album name and cover keep up with the song.** A phone
  that sends the album a moment after the song's name left the card on the
  last song's album name and cover until something else changed. A new
  album now redraws the card and loads its own cover.

## [v0.11.2] — 2026-11-23

### Changed
- **Home: a finished charge's card goes once it has a price.** Add the
  price (zero counts) and the card closes, and the Parked card comes back.
- **Home: a finished charge's card has a ✕.** It closes the card, and the
  Parked card comes back. The card also closes, for good, when the car
  leaves Park, so an old charge is not on the screen at the next stop. A
  charge that ends after the car left Park never shows. The price can still
  be added in Charging stats.
- **Charge page: clearer charts and names.** The charts are now three, one
  under the other, each with its own scale: power, temperature and battery
  %. Power is blue for AC and green for DC. The battery temperature line
  takes the colour of its value, as on the home screen's temperature bar:
  green is fine, amber is warm, red is hot. The outside temperature is a
  thin grey line, and the battery % is grey. **Parked at 100%** is now
  **Time at 100%**. The energy shows the plug icon and "AC" or "DC". The
  cost has a pencil icon, to show that you can tap it to change it.

### Fixed
- **Updates over the air reach the car again.** The setup installer always
  had version 1. When one stayed on the car (it removes itself after it
  runs, and once it did not), the helper skipped every later installer as
  "already at version 1", and the car said the update was applied. The
  installer now has the build's version, and the helper never skips it.
- **Stats page: "Energy by use" now keeps a trip when the app restarts
  during it.** An app update or restart in the middle of a drive threw
  away where that trip's energy went, so the trip was left out and the
  chart showed less than the day's trips used. The app now saves it every
  30 seconds and takes it back after a restart. A trip loses it only if
  the restarts together leave out more than about a tenth of the drive.
  Trips from before this version stay as they are.
- **Music card: the cover is the song's own.** A new song often comes
  first with the last song's cover, or the phone's grey "no cover"
  picture, and its real cover a moment later. The card kept that first
  picture for the whole song. It now shows the real cover when it comes,
  and the head unit no longer keeps a wrong cover for the album.

## [v0.11.1] — 2026-11-23

### Changed
- **Stats page: a new "Battery" card.** The big number is now the battery
  you used in the day, week or month, in percent, with every drop added up.
  Before, it showed the level at the start and at the end, which says little
  for a week. What the car lost while parked counts too. The card also shows
  the lowest and highest level, the energy the charges put in with their
  count, and the lowest and highest outside temperature. With an OBD2
  dongle it adds the battery's own temperature.
- **Stats page: the "Trip" card is now "Driving".** Average speed is now the
  speed while moving. The old number counted every stop, so a day in town
  read under 10 km/h. A new block shows the number of trips and the km per
  trip. A day from before this version that is more than about 90 days old
  shows no moving speed: the readings it needs are no longer kept.
- **Stats page: the top row stays in place.** The date, its two arrows
  and the day / week / month menu no longer scroll away with the cards, so
  you can change the day from the bottom of a long list.
- **Stats page: no distance next to the date.** The Driving card's big
  number is the distance.

### Fixed
- **Trip page: the height chart no longer starts below 0 m.** On a trip
  near sea level the chart's bottom label could read a negative height,
  such as "-78 m", that the car never measured. The chart now starts at
  0 m. It goes below 0 only when the trip really measured a height under
  sea level. The two height labels are now round numbers, such as "600 m"
  and "800 m", not "639 m" and "839 m".

## [v0.11.0] — 2026-11-23

### Added
- **A page for each charge.** Tap the charging card on the home screen to
  open it, during the charge (it updates every 15 seconds) or after it. On
  the left, two charts share one time line. The top chart shows the
  charging power in kW, the battery temperature (with an OBD2 dongle) and
  the outside temperature. The bottom chart shows the battery %. Touch a
  chart and move your finger: a line crosses both charts and shows every
  value at that time. The line goes away 4 seconds after you lift your
  finger. On the right: the battery levels, the energy added,
  the charging time, the average and peak power, the temperatures, the cost
  (tap it to set it) and a map of the place. After a charge that reached
  100%, **Parked at 100%** shows how long the car stood full before the
  next drive, or until now if it has not moved. The detailed readings are
  kept for 90 days; an older charge shows only the numbers.
- **Choose the currency for charge costs.** Go to **Config → Elements →
  Localization**. Tap R$, $, €, £ or ¥, or type your own symbol and tap
  Save. The default is R$. All charge costs use it: the home card, the cost
  window, Charging stats and the Stats page. A backup keeps the choice.
- **The music card shows what your phone plays, with no sign-in.** Turn on
  **Config → Integrations → Music → Phone music** (off by default). The
  card then shows what the phone plays through the car (Bluetooth, Apple
  CarPlay or Android Auto), from any app: title, artist, album, cover when
  the phone sends one, Play and Skip. Drive Assist reads this from the
  car's own music apps, which share it with any app; no permission is
  asked. Nothing leaves the car for this. The card hides when the phone
  disconnects (for CarPlay, 20 seconds after the cable is pulled), and a song paused for more than 10 minutes leaves it. Play
  on the card starts Bluetooth music through the car's own Bluetooth music
  app, so the car's sound switches to Bluetooth too.
- **Song lyrics on the music card.** Turn on **Config → Integrations →
  Music → Lyrics search** (off by default). The **Lyrics** button on the
  music card grows it to two columns and the full height of the screen: at
  the top the art, song, artist and album; under them the line sung now in large type, the line
  before it and the next two, in time with the song; and Play, Skip and a
  shrink button (two arrows pointing in) at the bottom. The card remembers the last choice, open
  or closed, from song to song. The card keeps its normal size when the Home
  Assistant panel is up, or when the other cards need more than one
  column; the Lyrics button then says there is no room. The lyrics come from LRCLIB (lrclib.net), a free lyrics site:
  the car sends it the song, artist and album names, once per song, and
  keeps the answer; with the switch off it sends nothing. Some songs have
  only untimed lyrics there: the card shows them, and a tap on the lower
  half of the lyrics goes down one line, on the upper half back one. For a
  song with no lyrics at all the Lyrics button is dim, and a tap on it says
  so.
- **A gear on the music card for the car's sound settings.** The small
  gear in the card's top-right corner opens the car's own sound settings,
  with the equalizer presets (Standard, Pop, Rock, ...). On a car whose
  settings app has no such screen it opens the Volume page, and with
  neither there is no gear.

### Removed
- **The Spotify sign-in.** The music card no longer signs in to Spotify. It
  shows what the phone plays through the car (see "Phone music" above),
  from Spotify or any other app. The **Spotify** tile in Config →
  Integrations is now the **Music** tile. It has the three switches: **Phone
  music**, **Large card** and **Lyrics search**. Your choices for these
  switches are kept. The first start after the update deletes the stored
  Spotify sign-in from the car. A backup no longer keeps it, and a restore
  does not put it back. The phone settings page no longer has the Spotify
  client ID field.

### Changed
- **Charging stats: each charge is the home screen's charging card.** The
  list shows every charge as the same card as the home screen, with its
  date: energy added, time, battery levels and average power, and the cost
  on the right (tap it to set the price). Tap the card to open the charge's
  page with the charts and the map. The small chart and map buttons are
  gone; the charge page has both. The battery-bar chart between the list
  and the map is gone too: each card shows its battery levels, and the
  list takes its room and reaches the bottom of the screen.
- **Charging stats: fewer small texts.** Each card at the top keeps one
  line under its big number and its two boxes, in larger type. **Charges:**
  the energy, AC and DC. **Cost:** the cost per 100 km and the price per
  kWh for AC and DC. **Battery health:** the last charge to 100% (moved
  here from Charges) and the hours below 10% and 20%. **Battery temperature:** the highest and the
  day, and the time and temperature at 100%. The LFP comfort range moved
  behind the card's (i). Units are smaller than their numbers.
- **The cost window says the currency.** The price field now reads "Total
  cost in R$" (or the symbol chosen in Config → Elements → Localization).
- **Home: a smaller charging card with more information.** The card now has
  two lines, like the trip card. While the car charges, the first line shows
  the time charging and the time left to 100%. The second line shows the
  battery level at the start and now, and the energy added. On the right, a
  tile shows the charging power in kW, with a small power curve. When the
  charge is done, the card shows the energy added, the time, the battery
  levels and the average power. Tap the card to open the charge's power
  curve. Tap the cost tile on the right to add the price. The "Dismiss"
  button is now inside these two windows, not on the card.
- **Home: the charging card and the Parked card work together.** While the
  car charges, the charging card takes the place of the Parked card. When
  Valet mode is on, the Valet card shows alone, with no charging card.
- **Home: the trip card has no close button.** The "×" at the end of the
  first line took room from the text, and the minutes could be cut off. To
  hide the card, use its switch in Settings.
- **The Orbit view in the clip player lines up.** Orbit turns the four
  cameras into one view you drag with a finger. Where two cameras met, the
  picture jumped: there was a hard line, and the road on one side did not
  continue on the other. Now the player knows where each camera is on the
  car, so the two pictures meet better, and they are mixed in a narrow band
  where they meet. A thing near a corner of the car (a person, another car)
  can still show a double edge there: two cameras see it from two places.
  The view is now a wide stripe that shows about 220 degrees: the middle is
  sharp, and the sides are squeezed, so you see what is coming from a side
  before it turns to the middle. Above the picture, where no camera sees
  (the mirror cameras see only up to the horizon to the side), the view
  fades to black instead of showing a jagged edge.
- **The dashcam asks the car for its 360 cameras.** The dashcam needs the
  four 360 cameras, and it was on by default on every car. On a car without
  them it tried to start again and again. Now ModeHelper reads the car's
  equipment row (the bytes the factory wrote to say which options the car
  has) and records only when the row reports the cameras. If it does not,
  or the row cannot be read, the dashcam stays off and the Dashcam page says
  why. **Settings → System** has a new **Car equipment** card with the values
  the car reported, and the phone page has them as text. If the answer is
  wrong for your car, send those lines in a GitHub issue: one car has
  confirmed the values so far.
- **No AEB switch on a car without AEB.** The same equipment row says if
  the car has automatic emergency braking. In the car's own list of trims,
  AEB is fitted exactly where the 360 cameras are. On a car without it,
  **Settings → Drive** no longer shows the AEB switch or its "Restore at
  start" row, and ModeHelper writes no AEB setting. The **Car equipment**
  card also shows the AEB value, the cabin ambient light value and the
  steering side, for reports.
- **No ambient light controls on a car without the ambient light.** On
  such a car, Home Assistant no longer gets an "ambient light" it cannot
  switch (one announced by an older version is removed), and the buttons
  use the theme's own colour, not a cabin light colour that is not there.
- **No Clips card on the phone page of a car without the 360 cameras.**
  There is no dashcam on that car, so there are no clips to list.
- **Shorter dashcam subtitle.** The line under a clip now shows only the
  time, the speed, the gear, and the speed limit when the car knows one.
  An arrow after the speed shows it rising (↑) or falling (↓), doubled for
  a hard stop or a hard start (↓↓, ↑↑). The date, the outside temperature
  and the compass heading are gone; the date is in the clip's name. The
  recorder no longer runs the GPS.
- **The dashcam subtitle shows the brake pedal.** `BRAKE` is on the line
  while the pedal is pressed. It needs the car's CAN reader, which is on
  by default (Config > System); with it off, the line shows no brake mark
  at all.
- **The cost window opens in any gear.** It no longer needs Park, and
  it stays open when the car leaves Park.
- **The car keeps more songs.** Lyrics of the last 1000 songs (was 300;
  about 3 MB) and, new, one cover for each of the last 200 albums (about 10 MB). A
  song heard again counts as new, so favourites stay. A Bluetooth song with
  no cover shows its album's cover, if seen before.

### Fixed
- **The charge page says "Charging now" only while current flows.** In
  the 3 minutes after a charge stops, it showed "Charging now". A page
  opened just after a charge ended could also show an older charge.
- **The music card follows the player that really plays.** A CarPlay
  song left on "playing" after the cable came out could hide Bluetooth
  music. Now a player that went quiet is skipped.
- **The music card finds the phone again by itself.** When a car music
  app lost its link, the card stayed empty until Drive Assist restarted.
  Now it tries again after 15 s, then less often.
- **The cover is not loaded again on every update.** CarPlay sends an
  update every 5 s, and each one loaded and blurred the same cover again.
- **Only Drive Assist can put BRAKE in a dashcam clip.** Another app could
  send the same message to the helper.
- **The charge page no longer shows "-1%".** A charge that started with
  the battery level unknown shows only the level at the end.
- **The Stats page scrolls again.** A change in this version took away the
  page's scrolling, so the cards below the first screen could not be
  reached.
- **A trip's map shows only its own charges.** Before, a charge at the
  trip's start or end place, up to one hour before or after, was on the
  trip's map even when another drive came between them. Now a charge shows
  only when no other drive came between it and the trip. Short moves to
  find the charger (each under 1 km) do not count as drives. Each move also
  lets the charger be that much further from where the trip ended.
- **"Later" on the update window now means later.** Before, the window
  came back on the next app start, the next daily check, or the next
  update message, for the same version. Now, after **Later** (or a tap
  outside the window), the home screen does not show it again for that
  version. It comes back when a newer version comes out, or when you tap
  the update check in Config yourself. The **Skip this version** button is gone: Later
  now does that job. A version you skipped before stays quiet.
- **Car app translations: the car's permission screens too.** The car's
  permission app now gets better Portuguese and Spanish text: the location
  permission said "Localizando permissões" ("locating permissions") and now
  says "Localização", the uninstall screens were in English, and the
  Spanish "uninstall failed" message said it had worked. Tap Install again
  in **Config → Integrations → Car app translations**, or wait for the next
  car start. The page's hint is now one short sentence and names the four
  apps.
- **Home: the trip card keeps its driving time after an app restart.** When
  the app started again in the middle of a trip (an update, for example),
  the card's driving time started again from 0. The distance and the start
  time were correct, so the card could read "2 min · since 10:02" one hour
  into the trip. The app now reads the trip's driving time back from its
  own records.
- **Park monitoring: the first seconds of a drive are recorded.** When the
  car left Park, the dashcam started the drive's clip up to 5 s late. That
  clip now starts with the last 6 s kept in memory, so it begins before the
  shift.
- **Park monitoring: a drive is no longer labelled "parked: movement".** If
  something was moving when the car left Park, the parked clip went on into
  the drive for up to 5 minutes. It now closes there, and the drive gets
  its own clip.
- **Park monitoring: no old video at the start of a clip.** The first clip
  after the car woke could start with a second of video from before it
  slept, and carry that old time as its name.
- **Park monitoring cannot stop the dashcam.** If the motion detector
  stops working, the dashcam records all the time until the car leaves
  Park, as with the switch off. Before, it would have recorded nothing.
- **ModeHelper uses much less processor after an update.** After each
  update ModeHelper prepares a faster copy of itself, but it kept running
  the slow copy until the head unit restarted, which can be days. With park
  monitoring on, it used about half of one processor core. It now starts
  itself again one time as part of the update, before the dashcam starts.

## [v0.10.0] — 2026-11-20

### Added
- **Car app translations (Config > Integrations).** Better text for the
  car's own Energy, Wi-Fi/Bluetooth and Settings apps in Portuguese,
  English, Spanish and Thai: lines left in Chinese, English left inside
  other languages, and wrong meanings (the maintenance tag "Saúde" now says
  "Saudável"). Tap Install. The text is the newest commit of
  `SuspiciousRepair/integration-oem-translations` on GitHub: ModeHelper
  checks for it on Install and at each car start, and downloads it only
  when it changed (with no network it uses the text it kept). An app is
  patched only if the SHA-256 of the car's own copy is the one the text was
  made for (today the apps of system 1111); any other build is left alone.
  ModeHelper patches a copy (only
  the text table changes) and puts it in front of the original with a bind
  mount, through the local ADB. The car's own files are never changed.
  Remove takes the copies away. After a reboot ModeHelper makes them again,
  with the same check, only while the integration is on, and a copy whose
  app crashes is taken away at once (if that fails, the next crash tries
  again). Install, Remove and the copies after a reboot happen only in
  Park, because they restart these three apps; out of Park they wait, and
  the page says so. The Cleanup screen removes it too. The
  Wi-Fi signal word ("强") is in the app's code, not its text, so it stays
  Chinese.
- **The ABRP log shows ABRP's answer.** `abrp-attempt.log` now keeps what
  ABRP replied, not only the HTTP code: a reply of 200 can still mean the
  data was refused.
- **The OBD2 log says why the dongle gave no reading (#144).**
  `obd2-events.log` records connect failures, a lost link and runs of
  rounds with no answer, with the dongle's raw answer, so a gap in a charge
  or a trip can be explained afterwards.

### Fixed
- **Combustion mode plays again.** The car would not play our lock sound:
  its player may read only the car's own sounds, not files from our app,
  so locking played nothing or the car's sound. ModeHelper now places our
  sound on top of the lock sound picked in the car's own Settings (a bind
  mount, through the local ADB). Picking another sound there takes ours
  away, and so does Car's sound. After a restart of the car, ModeHelper
  puts it back. The car's own files are never changed.
- **Drive mode and regeneration come back after a slow start (#130).**
  The saved choice was put back only in the 15 seconds after the screen
  woke. A driver who waited before pressing the brake started the car
  after that, and the car kept its own default. Now the car's on signal
  starts the restore again. Drive mode and regeneration are written only
  in Park, a few times, for up to 3 minutes, and the restore stops when
  you pick another mode in the car. AEB and AVAS keep the 15-second
  window. The on signal and the restore rules come from Funkyfal's fork.
  If the car puts a second default over our write while it is landing,
  that is not taken as your pick: the saved mode is written again.
- **The charging map fills in its blank pieces again.** A map piece that
  did not download (weak signal) stayed blank when you opened the screen
  again before it was tried once more. Now every open map is told to try
  again, and a network coming back is noticed even with an always-on VPN.
- **Cleanup says when the lock sound could not be put back.** Before, a
  failure was silent and our sound stayed mounted after the uninstall. It
  is now tried again once ADB is open, and a failure is written in the
  cleanup log.

### Changed
- **Extra dark is now Darkest mode, and it is darker (#130).** The
  screen light alone went down too little to see. Now a dark layer also
  covers the Dashboard while it is dimmed. The speed and the numbers stay
  readable. A touch or a gear change brings the light back, as before.
  Same switch, new name: Config → Look → Darkest mode. Its settings show
  only while it is on:
  - **Its own hours**, 21:00 to 06:00 unless you change them: the car's
    dark mode started it too early in the evening. Drag the two handles
    on a 24-hour line with midnight in the middle.
  - **On every screen**: the dark layer covers every app, not only the
    Dashboard. The car's own top and bottom bars get the low screen light
    only.
  - **Darkness**: Darkest mode always dims the screen to its lowest
    light. Darkness makes it even darker with the dark layer: 0 % is the
    lowest light only, 100 % turns the screen off (70 % unless you change
    it). If Drive Assist stops while the screen is dark, the helper turns
    the light back on by itself, in about half a minute at most. The
    screen also lights again when the mode's hours end or the car leaves
    dark mode. With ADB off, the helper opens it for a few seconds to set
    the screen light, then closes it again.
  - **Try it**: goes dark at once, in Park and by day too.
- **Energy by use: regen is a source now.** The chart starts with where
  the energy came from: the battery, and regen (what the motor sent back
  while braking, which the car used again). Both go into Used, and Used
  goes to drive, climate and other. Drive is now the motor's whole energy
  out, so it is larger than before. Regen in the chart is the motor's
  number. It is larger than what reached the battery: part of what the
  motor sends back never gets there. On the trip screen the chart
  replaces the net energy line (the chart's Battery is the same number);
  trips with no chart keep the line.
  Known issue: the stats page chart counts only the trips that have a
  split. A trip has none when the app was installed or restarted during
  it. On such a day the chart's Battery Wh/km can differ from the
  efficiency next to it, which counts every trip.
- **A log for "Exact energy" (CAN).** `can-events.log` (next to the other
  logs, see `docs/DIAGNOSTICS.md`) writes one line whenever something
  changes: the app connects to the CAN reader or loses it, modehelper
  starts the reader (and why) or cannot, and a trip ends with no split
  for its energy chart, with the reason (for example, the app was
  installed during the trip). It holds no readings.
- **Releases check their documents.** `tools/check-docs.sh` runs in CI and
  at release validation: broken links in the Markdown files, hub keys
  missing from `docs/HUB-DATA.md`, plans missing from the plan index, and
  an in-app changelog that is not the newest release notes. A tag with no
  section in `CHANGELOG.md` and `RELEASE-NOTES.md` is refused. The list a
  person goes through is in `docs/RELEASE-PROCESS.md`, "Documentation".

## [v0.9.1] — 2026-11-19

### Changed
- **Valet: a detail screen.** Tap a Valet card on the stats page to open
  it: a map of every move (one green dot where the first move started and
  one checkered dot where the last ended, so many moves do not crowd it),
  a timeline of the whole Valet time with each move where it happened,
  the dashcam clips recorded in that time (tap one to play it), and the
  numbers: moves, time moving and parked, distance, top speed (red above
  20 km/h), top power, battery and outside temperature low to high. Valet
  times from before 16 Nov 2026 saved no route, so they show no map.
- **Trip maps: green start, checkered finish.** The start of a trip is a
  green dot and the finish a round checkered flag, in place of a white
  dot and a white ring that were easy to mix up.
- **Trip maps are saved on the car while driving.** The trip screen's map
  is downloaded about once a minute during the drive and again at the
  end, so a trip that ends where there is no signal (a garage) still
  shows its map there. A trip end that could not get the whole map tries
  again when the car is online. Only the map the trip screen shows is
  downloaded, never an area around the car.
- **Trip maps fill their gaps.** A piece of map that did not load (for
  example while the car was joining a network) now loads again by itself
  a few seconds later, and at once when the car is back online. Before,
  the gap stayed until the screen was opened again.
- **Trip screen: the height chart shows at least 200 m.** Small hills no
  longer look like a roller coaster: 50 m of climb now fills about a
  quarter of the chart. Bigger climbs keep their own range.
- **Trip screen: speed is two numbers.** Average and top speed are two
  big numbers, each with its name small under it. Tap them for what they
  mean: the average counts only the time the car was moving.
- **Energy by use: one unit at a time, tap to switch.** Each part of the
  chart shows one number, in kWh, Wh/km or % of what was used, with the
  unit small after it. A tap switches the unit, and the choice is kept,
  on the trip screen and on the stats page.
- **Stats page: the day grid's colours explained.** The colour key has an
  (i): tap under the grid to see what each colour means in km. The colours
  follow your own driving, five groups of 20% of your driving days each.
  The selection box around a day, week or month now has rounded corners,
  like the squares.
- **Charging page: battery health.** The low-battery card is now
  "Battery health". It counts the hours spent below 10% and below 20%,
  not the days that dipped below them, and shows the battery's state of
  health read through the OBD2 dongle.
- **Charging page: kWh per charge.** The Charges card shows the kWh per
  charge under the count, which follows the numbers above it.
- **Charging page: outside temperature without a dongle.** With no OBD2
  dongle, the battery temperature card shows the car's outside air
  temperature in the same way, with an (i) that says which one it is.
- **Charging page: the places map is its own card**, with no frame or
  title, as tall as the cards next to it.

## [v0.9.0] — 2026-11-18

### Changed
- **Trip routes are on a map.** The trip route and All routes screens now
  draw the route over an OpenStreetMap map, with the streets under the
  line. No API key and no use limit. The map is kept on the car, so a
  place seen once shows again with no internet; with no internet and no
  saved map, the route shows on the plain background as before.
- **Charging page: where we charged.** A map card next to the battery
  range chart shows a pin at each place the car charged in the month or
  year shown, with the number of charges there. Touch a pin to select its
  newest charge in the list and the chart; selecting a charge lights its
  pin. Only charges from 16 Nov 2026 on saved their place, so older
  charges have no pin.
- **Config → System → Trip routes: clear the saved map.** Shows how much
  map is saved in the car, with a button to clear it. The map downloads
  again the next time it is shown.
- **Config → Drive mode: the regen buttons show the regen icon.** Low,
  Medium and High now show the same ring as the Turbo card and the
  floating panel, filled to their level, in place of the three dots.
- **Regen icon: the arrow always comes out of a lit segment.** The ring
  now fills from the segment that carries the arrow, so on Low and Medium
  the arrow no longer starts from a dim part. On the Turbo card and the
  floating panel too.
- **Config → Drive mode is calmer.** The Eco/Comfort/Sport and regen buttons
  are about half as tall, and the selected one is a quiet tint instead of
  green, amber, red or blue. When "Show the Turbo card" is off, its
  duration and button switches are hidden, and the "Regen button
  cycles" switch is hidden while the card has no Regen button. The "Restore defaults" button is
  gone: it only picked Eco and Média, the same as two taps, and its message
  showed raw placeholders. No button in Config stretches across the page
  any more (this also makes the MQTT page buttons small).
- **Stats page: "All routes" moved.** The loose "Todas as rotas" button in
  the top bar is gone. The "N trips · N charges" count on the day's trip
  list is now that button, with a map icon. In Day view it opens on that
  day; in Week and Month it shows all days. Each trip keeps its own map.
- **Stats page: charge and trip cards line up.** A charge's energy added
  now sits in the same column as a trip's net energy (the second one),
  next to the battery, instead of at the right of the title line.
- **Extra dark goes darker.** At its floor the screen now goes to 2 of 255
  instead of Android's lowest, 10 (1 turns the screen off).
- **Climate: C3 blows softer.** C3 now runs the fan at 3, not 4. Before, the
  step from C2 to C3 doubled the fan in the same tap that moved the air from
  the windshield to your face, which felt like too much. C1, C2, C4, C5 and
  all warm levels are unchanged.
- **Consumption is now shown in Wh/km, everywhere.** 15.2 kWh/100 km is now
  152 Wh/km: whole numbers, shorter, and the unit ABRP uses. The car's own
  screens still show kWh/100 km (ten times smaller). This changes the stats
  page, the trip cards, the trip screen, the live badge on the Dashboard and
  the CSV export (`efficiency_kwh_100km` is now `efficiency_wh_km`). Stored
  data is unchanged.
- **Stats page: new "Energy by use" card.** For trips measured by CAN, a
  Sankey chart shows where the energy went: used, what came back as regen,
  and the net split into drive, climate and other (12 V loads and losses),
  each part in kWh and Wh/km. Every band is to scale. It sits next to
  Consumption, which no longer repeats net / used / regen. The trip screen
  shows the same chart. The trip you are driving shows it too, live, and a
  trip keeps it after an app update mid-drive when CAN measured most of it.
- **Stats page: "Time & Speed" and "Relief" are one "Trip" card.** Driving
  time, average speed, and the net climb with the climb and descent under it.
  The distance is no longer repeated there: the chart above shows it.
- **Trip cards** show where each km went, under the consumption: drive ·
  climate · other, in Wh/km.

### Added
- **Charge page: four data cards and a month/year picker.** Recargas
  (count, AC/DC split, the charge to 100 %), Custo (total, per 100 km, per
  kWh for AC and DC), Bateria baixa (lowest daily battery, days under 10 %
  and 20 %) and Temperatura da bateria (highest, average, lowest, and time
  at 100 %). They replace the metrics card and the Energy balance chart.
  The period is a calendar month or year, picked like on the stats page.
  Each day's battery temperature is now kept for good. (#119, #120, DB v32)
- **Stats page: a year of days.** One square per day, coloured by its km,
  replaces the 14-bar chart. Tap a day, a week or a month; days with no
  driving show too. (#118)
- **Trip routes as GPX files**, one per day, to the USB stick (with the
  export) and to the phone page. The CSV export gets the trip and charge
  places. (#106)
- **Cleanup removes all of Drive Assist.** It now also removes the helper
  app and the CAN reader, restores the lock sound, and asks whether to keep
  or close ADB. It no longer offers to remove other apps. (#104)
- **The climate ruler's table is a file**, with one set of columns for each
  outside temperature band, so a level no longer moves inside one band.
  (#117)
- **Climate ruler learn mode.** Config → Climate (a new page). When you
  change the climate by hand on the car's panel after a ruler tap and keep it
  10 minutes, it is counted. Once a week, with the climate off, each level
  takes the setting you kept most often that week (at least 2 times): fan,
  temperature, air direction or recirculation. It learns per outside
  temperature band, keeps every level stronger than the one below it, and
  never changes 0, C5 or W5. The page lists what was learned and when.
  "Reset ruler to default" deletes it. On by default; the switch turns it off.
- **Charge spots on the route maps.** All routes shows every place the car
  charged, with the blue plug for AC and the green CCS2 plug for DC (a place
  with any DC charge shows DC; charges within 100 m are one place). A trip's
  map shows only the charge right before it at its start, or right after it
  at its end. A charge's place is where the last trip before it ended; charges
  saved since the route update (16 Nov) get it too.
- **Where a trip's energy went.** Trips measured by CAN save how much went to
  drive, to climate (air-con, heat pump and fan) and to everything else. Open
  a trip to see it. With or without the OBD2 dongle, the three parts add up to
  the trip's energy. (#96, #98)
- **Live power by use** in Config → OBD2, CAN block: drive, climate and other.
  (#96)
- ABRP now gets the battery's average power over each 6 s, not one instant
  reading. (#96)

### Fixed
- **The floating button shows after a new install.** Its draw-over-apps
  permission was granted only on an update, so a fresh install (after a
  reset, or a downgrade) never got it. Now the floating panel asks for it
  whenever it starts without it, opening ADB for the moment if needed.
  (#123, #124)
- **Review fixes** from the week of 16 Nov: settings restore, climate
  learn mode, Extra dark and more, 11 in all. (#116)
- **The AVAS switch no longer jumps from off to on** when you open Config →
  Drive. It drew from a saved copy that went stale whenever AVAS changed
  elsewhere (the Home AVAS button, the car's settings). The copy is gone:
  the AVAS and AEB switches show the car's own state, and appear a
  moment later if the car has not answered yet. The app now also asks
  for AVAS when it starts, so the answer is usually already there.
- **Charge stats: the Energy balance chart shows today.** It ended at
  yesterday, so an overnight charge that ended this morning showed only
  its evening part, and today's driving and charging were missing until
  the next day. The 30 bars now end with today.
- **Tapping a charge opens its details**, on the charge page and on the
  stats page: the cost in its own block with a clear "Change" button (or
  "+ Cost" when there is none yet), the battery % as a light line with
  its start and end value, and the charging power
  curve. In Park only, like before. On the stats page this replaces the cost
  window the tap used to open; on the charge page, while driving, the tap
  only selects the charge.
- **Charges saved no place.** The place was taken from the GPS when the
  charge ended, and by then the GPS is long off. It now comes from where the
  last trip before the charge ended (the car does not move while it charges),
  and older charges get theirs filled in once. (DB v31)
- **CAN battery current read 0.2 A low** (about 80 W at 400 V), so CAN power
  was always a little below the OBD2 dongle. (#97)

## [v0.8.0] — 2026-11-17

### Added
- **Extra dark at night.** New switch in Config → Look → Dark mode. When the
  car is in dark mode and you drive for a minute without touching the
  screen, the Dashboard goes as dark as the screen allows: the backlight
  goes to its lowest level. A touch or a gear change brings the light back; the first
  touch only lights the screen, it does not press a button. Only the
  Dashboard is dimmed, and the car's brightness setting is not changed.
  Off by default. (#89)
- **Front defogger in Home Assistant.** When you press the front-windshield
  defogger button, the app sees it at once: the climate ruler shows
  "defrosting" without the old wait of up to 30 s, the climate log saves each
  press with the outside temperature, and Home Assistant gets a
  "Desembaçador dianteiro" on/off sensor.
- **Soft tyre warning in Home Assistant.** The car's own flat-tyre warning,
  per wheel, as five Home Assistant problem sensors ("Pneu baixo" and one per
  wheel), so an automation can alert your phone. This car has no tyre
  pressure sensors: its warning compares wheel speeds, so there are no
  pressure numbers, only "this tyre is low".
- **Trips record their route.** While you drive, the app saves a GPS point
  every 5 s (only after 25 m of movement), with the drive mode, the regen
  level and the energy used so far. Each charge saves where it was. It all
  stays in the car and goes into the backup. Config → System → Trip routes.
  On by default. (#19)
- **Tap a trip to see its route.** On the stats page, tap a finished trip
  (in Park). The route is drawn as lines on a plain background, no map,
  north up. Each part has the colour of its speed, with the same buckets
  and colours as the stats page: 0–40, 40–80, 80–120 and 120+ km/h. Only
  trips driven with route recording on have a route. (#19)
- **All routes in one picture.** New **All routes** button on the stats page
  (in Park). It draws every recorded route together, in the speed colours,
  next to the list of those trips, with the height profile underneath.
  Step through the days with Previous / Next; Show all goes back to every trip. Touch a
  route or a trip to select it, then **Open this trip** to see its own
  route screen.
- **The route screen shows the height and the trip's numbers.** Under the
  route: the height along the trip, in the same speed colours. Touch it to
  mark that place on the route. On the right: distance, time (moving and
  stopped), average and top speed, energy, kWh/100 km, battery, climb and
  descent, lowest and highest point, outside temperature. (#19)

### Changed
- **The drive mode and regen level are kept as raw data only.** v0.6.0 also
  saved each trip cut into parts per mode. That table is removed; the modes
  stay on the 30 s samples and now on every route point. (#19)
- **The Regen and AVAS quick buttons follow the car.** The home card and
  the floating panel now share one controller and read the level from the
  hub, so a change made on the car's own screen shows at once. (#68)
- **Integrations tiles update while the page is open.** A tile no longer
  stays on "Connecting..." after the integration connected. (#75)
- **A restore sent from a phone cannot change ADB, phone access or the
  commands switch.** It also does not store the backup key. The update
  address can still be set from the phone. The car's own Restore is
  unchanged. (#80)
- **The lock sound link may be http or https.** The download follows at
  most 3 redirects, ends in 20 s, runs one at a time, and the file must be
  a WAV of 1 MB or less. (#78)
- **The route and height views and the home badges draw faster.** They
  build their shapes and text once, not on every frame. (#76, #81)

### Fixed
- **A home AC charge is no longer shown as a DC fast charge.** The app
  calls a charge "DC" when its highest port voltage passes a line. The line
  was 250 V, and home mains can go just above it: one reading of 250.1 V in
  a whole night turned that night into "DC". The line is now 300 V. DC on
  this car reads about 400 V. Old charges are fixed too. (#93)
- **The first Cooler or Warmer tap of a trip starts from what the car really
  runs.** When the car wakes it puts its last climate back by itself, and a
  tap in the first seconds moved from an old value: "Cooler" could make the
  cabin warmer. Now the first tap after a quiet minute reads the car first.
  (#87)
- **The dashcam Record switch stays on after a tap.** In Park with Park
  monitoring on, the recorder waits for movement before it writes, and the
  switch read that as off and flipped back. (#61)
- **A change you make right after the car starts now stays.** "Restore at
  car start" put your saved drive mode, regen, AEB and AVAS back for the
  whole first minute after the car woke, so turning AVAS on and then
  shifting out of Park within that minute muted it again. The car applies
  its own defaults when it wakes (AVAS on, regen Medium), sometimes a few
  seconds late, so Drive Assist still writes your choice for a short while:
  now 15 seconds instead of 60. After that, the car's screen, other apps
  and the home buttons win. (#88)
- **Trip energy stays measured when CAN is on but gives no power.** With
  "Exact energy" on and the OBD2 dongle connected, the app threw away the
  dongle's readings each time the CAN reader was alive, also when CAN had
  no battery volts or amps. The trip then used the estimate. Now the
  dongle's readings count until CAN really has a value.
- **The first 30 s sample after the app starts now has the drive mode and
  the regen level.** The app read them from the car only after it had saved
  that first sample, so it was empty after every app update or restart.
- **A charge no longer gains energy while the head unit sleeps.** After a
  long sleep, the first 30 s sample used the power from before the sleep
  and counted it for the whole sleep (8 h at 6.5 kW gave 52 kWh that never
  went in). Now the app reads the car first, and a sample that comes more
  than 90 s after the last one adds no energy.
- **CAN power no longer shows an old value.** When the battery volts or
  amps from CAN became invalid, the app kept the last power for as long as
  the CAN reader was alive. Now there is no CAN power until both are back.
  Also: the CAN reader stops for sure when "Exact energy" is switched off,
  and it connects again when the reader sends nothing for 5 s.
- **Trip routes get real GPS fixes without MQTT.** The GPS listener lived
  in the MQTT telemetry service, which is off by default. Now it runs while
  trip routes, MQTT or ABRP need it, and stops 2 minutes after Park. A fix
  with no altitude is saved as empty, not 0 m. (#67)
- **The average speed on the route screen is right after a GPS gap.** A
  30 km trip with few points showed 600 km/h. (#70)
- **The USB export always copies car.db and the CSV files.** A file with
  the same size as the old copy was skipped, so the stick kept old data.
  (#69)
- **A failed daily backup waits before it tries again** (1 h, then 2 h,
  4 h, up to one day), and a backup file is written to the drive before it
  gets its final name. (#73)
- **A restore that fails late still saves the trip ids and restarts the
  app.** Before, the open trip and charge could point to the wrong rows.
  (#77)
- **The dashcam Record switch no longer throws you back to Clips** 10 s
  after a tap, and no longer clears a GB limit you are typing. (#72)
- **The parked card keeps the true lowest and highest temperature** of the
  whole stay. On a long park the range got narrower. (#79)

## [v0.7.0] — 2026-11-15

### Added
- **Phone access: use your phone with the car, on the same Wi-Fi.** Config
  → System → Phone access → Show QR code. Scan it to pair the phone. The
  page on the phone downloads trips and charges (CSV), the newest backup
  and dashcam clips, restores a backup from the phone, and types the long
  settings (MQTT, ABRP token, Spotify client ID, update address) with the
  phone keyboard. Off by default: it runs only while the QR code shows.
  Auto also runs it on the home Wi-Fi. It works only in Park and only on
  private addresses. (#58)

### Changed
- **The backup keeps every setting.** It used a fixed list, so settings
  added later were left out (for example the grayscale cards, the lock
  sound and Keep ADB always on). Now only the app's own state is left out.
  After a restore, ModeHelper gets back its own settings too (drive, regen,
  dashcam). An imported custom lock sound is still not in the backup. (#56)
- **The floating button's panel shows the same quick buttons as the Turbo
  card.** Config → Drive → Turbo → "Buttons on the Turbo card" now picks
  Turbo, Regen and AVAS for both places. The AVAS button works the same way
  as on the card, with the sound and muted icons. (#15)

### Fixed
- **The floating panel's Regen button follows "Regen button steps through
  Low, Medium and High".** It was always a Strong-regen on/off button. The
  home card and the floating panel now share the same Regen code. (#15)
- **A new regen icon** on the Turbo card and the floating panel: a ring in
  three segments with a chevron at one tip and a bolt in the middle. One
  segment is filled for Low, two for Medium, three for High. (#15)
- **The floating panel updates as soon as you leave the app.** A button
  you switched off in "Buttons on the Turbo card" stayed on the panel until
  the next time you opened and left the app. (#15)
- **Long button names shrink to fit** on the Turbo card and the floating
  panel, so the Thai Regen name is no longer cut with three buttons.

## [v0.6.1] — 2026-11-15

### Fixed
- **The AVAS button on the Turbo card now turns AVAS on and off.** Drive
  Assist is not allowed to read AVAS (the car asks for a system
  permission), so the button always sent "on". ModeHelper now flips AVAS
  and reports the car's state back. The button shows a sound icon when
  AVAS is on and a muted icon when it is off. The AVAS switch in Config →
  Drive now shows the car's real state too. (#15)

## [v0.6.0] — 2026-11-15

### Added
- **Drive mode and regen level are saved for efficiency statistics.** Every
  30 s sample now records the drive mode and the regen level, and each trip
  is split into parts with one mode each (km, spent, regen and net kWh), kept
  for good. This is the data for kWh/100 km per mode; the screens come later.
  Only trips from this version on have it. (#19 plan, phase 0)
- **Copy dashcam clips to a USB stick.** Config → Recordings: each finished
  clip has a **USB** button, and **Copy held clips to USB** copies every held
  clip at once. Clips go to `Drive Assist/Dashcam/` on the stick, with their
  subtitles (speed and time, shown by players such as VLC) and thumbnail.
  A clip already on the stick is not copied again, and the copy stops early
  when the stick is too full. (#18)
- **Regen button can step through all three levels.** Config → Drive →
  Turbo → "Regen button steps through Low, Medium and High". Off by
  default: the Regen half of the Turbo card keeps toggling Strong regen.
  On: each tap moves Low → Medium → High → Low, and the mark shows the
  car's current level. (#15)
- **Pick the buttons on the Turbo card: Turbo, Regen and AVAS.** Config →
  Drive → Turbo → "Buttons on the Turbo card". Turbo and Regen are on by
  default, so the card looks as before. Turn on AVAS to get a button that
  turns the pedestrian warning sound on and off; its dot is lit when AVAS
  is on. It reads the car's real AVAS state, and it uses the same path as
  the AVAS switch in Config. With no button picked, the card is hidden. (#15)

## [v0.5.0] — 2026-11-14

### Added
- **Lock sound.** Settings → Doors → Lock sound. Pick the sound the car
  plays when you lock it with the key: the car's own, or your own WAV file
  (1 MB or less). Import it from a USB stick (`LockChime.wav` at the top
  of the stick, the same name Tesla uses) or from a link. **Combustion
  mode** is one switch: on, the car farts when you lock it; off, your pick
  comes back. It stays after a restart. Choosing a sound in the car's own
  Settings replaces it, and the card shows that. Needs the new ModeHelper.
- **Backup and restore in the app.** Settings → System → Backup. One file
  (settings, trips, MQTT certificates), locked with your backup password
  (AES-256), goes to the USB stick and to the car storage, by hand or by
  itself once a day in P. After a reinstall the app offers the newest backup
  and asks its password. A restore puts the settings back and adds the
  backup's trips to the ones on the car, never twice. `tools/car-backup.sh`
  drives the same backup over ADB and keeps the APKs; `tools/backup-open.sh`
  unlocks a backup on a computer.
- **Week and Month consumption without OBD2.** When a period has no driving
  energy at all, Consumption & Efficiency now shows kWh/100 km from the
  charges (kWh charged plus the battery drop across the period, over the km
  driven), labeled as charge-based. It includes energy used while parked.
  A charge that runs across the edge of a period is split by time. With
  "Exact energy" (CAN) on, the energy measured going into the battery is
  used; without it, AC charges count about 90 % of the wall energy (charger
  loss). Single days are unchanged. (#21)
- **"Keep ADB always on" (Wi-Fi & ADB > Advanced), off by default.** For
  apps that start a root helper through the car's own ADB, such as
  GeelyTelemetry (Capy). Before, the helper closed ADB 5 minutes after
  every wake and when the car left the home Wi-Fi, which stopped those
  apps. While on, anyone on the same network can get a root shell; the
  setting says so.
- **Exact energy from the CAN bus, no OBD2 dongle, on by default.**
  Settings → System → Car data (CAN). The battery's volts and amps
  are read from the car's own CAN bus through a small reader that
  ModeHelper starts. Energy comes from CAN first, then OBD2, then the
  SoC estimate. Charges also record the energy that went into the battery.
- **Export charges and trips as CSV to USB.** The Export to USB button on the
  charging screen now also writes `drive_assist_charges.csv` and
  `drive_assist_trips.csv` next to `car.db`. They open in Excel, Numbers or
  Google Sheets. (#7)
- **"Keep Wi-Fi on" switch** (Settings → System → Wi-Fi & ADB), on by
  default. Turn it off to let the car manage Wi-Fi itself. Wi-Fi and ADB
  settings moved from the MQTT page to System. (#14, #11)
- **"Restore at start" per setting** (Drive → Advanced), on by default.
  ModeHelper writes the saved drive mode, regen, AEB and AVAS only in the
  first minute after the car wakes, instead of every 4 s. A change made on
  the car's own screen or by another app now stays. The AEB and AVAS
  switches show the car's real value, and a tap applies at once.
  (#12, #13, #16)
- **One Integrations page.** Config has one Integrations item with a tile
  per integration (Home Assistant, OBD2, ABRP, Spotify) and its live state:
  off, searching, connected, needs setup, failing.
- **Two-line parked card** with the time parked, battery start → now, and a
  temperature range bar (lowest–highest while parked, dot = now).
- **Two-line driving card** with distance, time, battery start → now, net
  energy and a kWh/100 km tile on a fixed colour scale (≤12 green, ≥20 red).

### Changed
- **Day-session cards share one layout.** Trip, charge and valet cards show
  one main number on line 1 and four labelled columns on line 2. Trip
  energy now reads as net energy, with "spent − regen" under it.
- **Settings are grouped into fixed-width cards** instead of rows across the
  whole screen.
- **Config sidebar text is the size of the car's own settings menu.**
- **Car data goes through one hub** (CAN, OBD2, ABRP), so every reader sees
  the same values and the same source choice. (#33)

### Fixed
- **The buildings follow the cabin light in "follow drive mode".** With the
  cabin light set to follow the drive mode, the buildings stayed on the last
  colour picked by hand (often red). The car does not report the colour it
  shows in that mode, so the app now reads the light's mode and uses the
  drive mode's colour: Eco green, Comfort blue, Sport red. Home Assistant's
  light shows the same colour. (#17)
- **The clip-recovery process no longer starts a second copy of the app**
  (car reader, trip and charge tracking, ABRP and OBD2) in the background.
- **The no-OBD2 energy estimate runs again.** It read an unrounded battery
  value that nothing wrote.
- **Speed jitter no longer republishes** every tick.
- **Fewer flash writes.** Heartbeats write at most every 30 s (app) and
  15 s (ModeHelper). MQTT skips unchanged repeats and still sends every
  5 min.
- **Card buttons in the right third of the home screen work again.** The
  hidden theme pad took their taps.

## [v0.4.10] — 2026-11-09

### Fixed
- **Cooling no longer reads as heating on a cool evening.** The comfort
  slider decided its side by comparing the setpoint to the outside air, so
  at 18 °C or less outside, the two strongest cooling steps (setpoint 17–18 °C)
  were re-read as "heating · level 1" the next time the car was polled — often
  right after a fan change on the car's own panel. The side is now decided
  by the car's own heat/cool reversal point, which does not move with the
  weather. (#6)

## [v0.4.9] — 2026-10-08

### Fixed
- **The hidden Noturno switch works again.** Its tap area had no width, so
  the eight taps never registered.
- **AVAS no longer turns itself back on.** The car re-arms the pedestrian
  sound on wake, and the helper then saved the car's "on" over your "off".
  Your choice is now kept and written to the car again whenever it differs.
  A sound type picked in the car's own Settings is left alone while AVAS is on.

## [v0.4.8] — 2026-10-02

### Fixed
- **Turning AVAS off now works.** The switch saved your choice but the
  helper copied the car's old value back over it, so the sound never
  changed. The choice is now written to the car within a few seconds.
- **A charge left plugged in after full no longer adds energy.** At 100%
  the car keeps reporting the last current, so a night charge counted
  kWh that never flowed. Counting stops once the battery stays full.
  Past charges are corrected.
- **Week and Month speed chart now covers the whole period**, not one day.

## [v0.4.7] — 2026-09-30

### Fixed
- **A day no longer shows the whole odometer as its distance.** While the
  car wakes up, the odometer can read 0 for a moment. That 0 was saved as
  the day's first reading, so the day showed thousands of km driven and an
  impossible average speed. A 0 odometer is now ignored. On update, stored
  zeros are removed and the days already saved with them are repaired.

## [v0.4.6] — 2026-09-28

### Fixed
- **MQTT no longer flaps online/offline.** Since v0.4.2, each connection
  loss left the dropped MQTT client reconnecting on its own (Paho's
  automatic reconnect), under the same client id. The hidden clients kicked
  each other off the broker ("session taken over") several times a second.
  Paho's automatic reconnect is now off; the app reconnects with a fresh
  client itself.

## [v0.4.5] — 2026-09-28

### Fixed
- **A drive no longer vanishes after Valet is turned off while driving.**
  The rest of that drive started at the exact second Valet ended, and the
  day list counted that second as still in Valet, so the drive disappeared
  once the car parked. The trips were always stored; they show again.

## [v0.4.4] — 2026-09-28

### Fixed
- **OBD2 battery temperature is correct.** It is now read from the BMS
  average pack temperature (DID `4B48`, byte − 40). The DID used before,
  `4B3C`, is not a temperature: it read 67 °C on a 20 °C morning. ABRP,
  the database and the charge chart get the real value again, and the
  false values stored since 2026-09-13 are cleared.

### Changed
- **In Park with Park monitoring on, the dashcam records only when
  something moves.** Nothing is written while all is still; the last 6 s
  wait in memory, so each clip starts a few seconds before the motion and
  ends when it has been quiet for a while. The clips are labelled "parked:
  movement" and age out like any other; nothing is held automatically
  (holding every clip with motion kept every parked clip when plants were in
  view, 600 MB each, never deleted).
- Parked motion ignores spots that move all the time, such as leaves in
  the wind.

## [v0.4.3] — 2026-09-27

### Fixed
- **Config > Appearance no longer crashes the app.** The skyline seed field
  was added to the screen twice, which crashed it whenever the skyline was
  on (the default). Broken since v0.4.0.
- Dashcam: a clip with under two seconds of video, left by turning the car
  off right after a new clip started, is dropped instead of kept.


## [v0.4.2] — 2026-09-27

### Changed
- **Dashcam videos are written crash-safe.** Each video is now a fragmented
  MP4: one piece per second, each saved to storage at once. A crash or power
  cut loses at most about a second, a cut-off video repairs itself into a
  normal clip with its thumbnail, and every frame is written once instead of
  twice (about 7 GB less flash wear per hour of driving). Seeking works in
  the app's player. Older `.h264` leftovers can still be recovered.

### Added
- **Parked motion detection (experimental, off by default).** With "Park
  monitoring" on and the car awake in Park for 30 s, motion in the cameras
  keeps the video (and the one before it, if the motion starts in its first
  10 s) from being deleted. It reads the dashcam's own recording and never
  opens a camera itself, so the factory reverse camera is not affected.

### Fixed
- **Dashcam: the open video now closes when the car goes off**, at the head
  unit's own shutdown signal, instead of hours later when the car wakes.
- **Dashcam: a recorder that stopped on its own restarts** by itself, with
  a growing pause if it keeps failing. Turning the dashcam off is respected.
- **Dashcam: the video being recorded can no longer be "recovered"** and
  damaged by the Recover button; the recorder publishes which one is live.
- Dashcam: never two videos started in the same second; very short clips
  get a thumbnail; stray subtitle and thumbnail files are cleaned up; no
  dropped frames at each 5-minute video change.
- **MQTT fails over to the remote address promptly** after the connection
  drops (for example when leaving home), instead of retrying the home
  address until the next recovery window. The settings screen's connection
  test no longer knocks the running connection off the broker.

### Internal
- Shared SQL definitions for driving, measured and estimated rows, with a
  real-SQLite test.
- Voice assistant phase-zero probe tools and findings (`voiceprobe/`,
  `owwprobe/`), not part of the app.


## [v0.4.1] — 2026-09-26

### Added
- **Recover orphaned dashcam clips in-app.** A clip whose recording never
  closed (crash, power loss) used to sit labeled "unclosed — recoverable"
  with no actual way to recover it. A "Recuperar" button now remuxes the
  raw footage back into a normal playable clip, with its telemetry and
  thumbnail, no external tools needed. A 5-minute clip takes seconds.

### Changed
- **Both apps are now fully compiled after every install.** This head unit
  runs with the Java JIT off, so Android's default install mode compiled
  nothing and all of Drive Assist and ModeHelper ran in the interpreter.
  ModeHelper now asks for a full compile of both apps after each install
  (adb, OTA or installer). Measured: clip recovery ~50x faster.

### Fixed
- **Dashcam recovery aborted on every clip**, and once that was fixed, the
  recovered clip would not decode. Android 9's MP4 writer needs four-byte
  start codes in both the frames and the SPS/PPS header.
- **A failed segment close deleted the only recoverable copy**, and listed
  the broken file as a playable clip. It now stays an orphan you can recover.
- **Clips saved by a parked-monitoring event were evicted** by the ring
  buffer before they ever reached the protected `keep/` folder. The
  recorder now moves them there as the segment closes.
- **Crash leftovers filled the dashcam budget forever**, pushing real clips
  out sooner. They now age out with the clips; the worthless `.mp4.tmp`
  half is removed at once.
- **An interrupted clip kept only its first ~90 seconds of telemetry.** The
  subtitle track is now written every second, and recovery keeps it.
- **EX2 battery temperature could be reported as an impossible sub-zero
  value.** The BMS temperature byte is now kept in its observed Celsius
  form, and unexpected values are logged for diagnosis.
- ABRP could drop a data point entirely instead of sending it: an
  unknown charging reading (a brief sensor hiccup, not just cold boot)
  was being treated as a flat "not charging," which could silently skip
  the whole sample if the car happened to be stationary at that moment.
  Now sent as unknown, never guessed as false.
- ABRP could merge two drives separated by a stop into one continuous
  drive, when the "parked" point was sent late from a garage with no
  signal. A live point now waits out ABRP's bulk-processing window.

### Docs
- `tools/recover-dashcam.sh` recovers orphaned clips on a PC with FFmpeg.
- `docs/DASHCAM.md` now matches the recorder's real behavior.

## [v0.4.0] — 2026-09-24

### Added
- Energy figures now carry a real measured/estimated/mixed data-quality
  flag end to end, surfaced in Home Assistant and marked in the UI.

### Fixed
- Gate button could show "Connected" and do nothing when pressed.
- A charge session could truncate early on a brief signal glitch.
  Charging now self-corrects continuously instead of trusting one edge,
  and survives a crash or OTA install mid-charge.
- An OTA install could interrupt an active DC fast charge — installs are
  now blocked for the whole charge session, not just a `is_charging` blip.
- **A charging reading could stay stuck "on" through an entire drive
  afterward** — confirmed on a real trip: is_charging held true for
  1h14min at highway speed after a real charge ended, which also fed
  ABRP a nonsense 2-hour "charging" entry that had swallowed the whole
  drive. `CarActor` is now the single source for this reading everywhere
  in the app, cross-checked against the plug each poll instead of
  latching on stale current.
- Update checks could keep offering a build you already installed.
- A short trip could show "estimated" from its first minute even though
  OBD2 was connected the whole time.
- A day of real, fully measured driving could still show "(estimate)"
  from idle telemetry with no actual driving in it. Already-affected
  recent days repaired in place.
- ABRP could misreport a normal AC charge as a DC fast charge.
- Several polish issues on the large Spotify card added in v0.3.1
  (toggle, art sizing, caption, spacing).

### Internal
- `TelemetryActivity` split from 2,863 lines into one file per Config
  section; unit test suite grew from 194 to 325 tests.

## [v0.3.2] — 2026-09-22

### Fixed
- A drive that started under Valet, briefly paused, then continued after
  Valet was turned off could merge into one trip and vanish from trip
  history entirely — not just get grouped under Valet.
- Recurrence of the "OBD2 connected, shown as estimated" bug, this time
  on data young enough for the battery_temp_c cross-check to apply.
  Repaired in place via a v22 migration (raw flag, then affected
  daily_stat rows).

### Changed
- Valet can now be turned off while driving, not only while parked.

## [v0.3.1] — 2026-09-22

### Added
- **New large Spotify Now Playing card, picked in Config.** Full-bleed
  album art with a Turbo-card-styled Play/Skip band across the bottom,
  as an alternative to the existing small card. Art is shown uncropped
  (letterboxed, not cut off) and capped in height so a tall promo-style
  cover can't blow the card up; a blurred, dimmed copy of the same art
  fills the letterbox margins instead of leaving them plain white.
- **Each window can now open to its own amount when "crack all windows"
  is used**, instead of every pane opening to the same fixed position.
  Each pane's regulator maps position differently, so the four panes
  didn't visibly match at one shared value. New per-window fields in
  Config > Doors, 0-100, defaulting to the old shared value.

### Fixed
- **A single missed OBD2 reading could mark real driving data as
  "estimated" for far longer than the miss itself.** Power was only
  computed when voltage and current both came back in the exact same
  poll round; if one dropped a packet while the other kept succeeding,
  power stayed stuck unset until they happened to land together again
  -- even though OBD2 was genuinely connected the whole time. Power is
  now computed from each reading's own latest known value instead of
  requiring both in lockstep, so a single dropped packet recovers on
  the very next successful reading of either one.

### Changed
- The state-of-charge battery indicator now fills as a shadow behind
  the outline instead of a flat block, matching the rest of the UI's
  visual treatment.

## [v0.3.0] — 2026-09-21

### Fixed
- **A stuck charging-current sensor could hide most of a real fast charge.**
  `car.is_charging` is derived from the current sensor, which can latch at
  its last non-zero reading and never return to 0 on its own — so once a
  session had already been open, a genuinely new charge could start
  without producing the edge the app was waiting for. A real 30-minute,
  16.5 kWh DC fast charge was recorded as 2 minutes and 0.6 kWh this way.
  Fixed at the source: `is_charging` now cross-checks the car's own
  connector-engagement signal in the same poll tick, so every consumer —
  charging history, the MQTT/Home Assistant status, anything else — gets
  the corrected signal, not just charging tracking.
- **The main thread could spin at ~100% CPU indefinitely**, badly enough to
  get Spotify killed by the system (`Input dispatching timed out`). Six
  places waited for a view's real layout size by reposting themselves
  until `getWidth()` was nonzero — which never happens for a view inside a
  `View.GONE` container, since a `GONE` view is never measured. Each
  affected site now waits on a real layout pass instead of reposting
  blindly. Measured on-device: main thread CPU went from 93.5%, stuck
  Running, to ~0.4% average, Sleeping. (Reported as GitHub issue #5, with
  exceptionally clear thread-dump evidence — thank you.)
- **The update-available prompt could appear twice in a row.** Drive
  Assist and ModeHelper are always built and shipped together with
  matching versions, but the app checked each one for updates separately
  and only installed whichever one you accepted — leaving the other to
  prompt again right after. Accepting either prompt now installs both.
- **Weekly reports no longer split a weekend across two different weeks.**
  The week view started on Sunday, so a normal Saturday/Sunday always
  landed in two separate report cards instead of one. Weeks now start
  Monday and end Sunday, keeping a weekend joined to the workdays right
  before it.
- **A week's worth of driving (Sept 10–17) was mislabeled as
  "estimated," despite OBD2 being connected the whole time** — a data
  migration bug set the wrong flag on real, OBD2-measured samples. The
  underlying energy numbers were always correct; only the label was
  wrong. Historical data repaired in place.
- The Home screen's Turbo/Regen card could lose its spacing from the card
  above it if the car went from parked to driving while Config was open,
  then you came back to Home — a missed "did this actually change"
  check meant the screen never repacked to account for it.

### Changed
- The Config screen's Driving mode / Doors / Elements sections now show
  the OEM's own day/night vehicle render as their background instead of a
  plain gradient; every other section keeps a flat fill of the current
  theme's own color. The Default theme's light background color was also
  recalibrated to the exact tone measured from that render.
- The driving-mode cards (Eco/Comfort/Sport) now use real vector icons
  instead of emoji, laid out inline with their label instead of stacked,
  and the Turbo card's toggle and duration field now sit on one line
  instead of the duration field being a full-width box underneath.
- **Bluetooth OBD2 PIN fix is no longer part of installation.** `install.sh`
  used to automatically flip the head unit's Bluetooth pairing PIN from
  `0000` to `1234` on every install. It's now a separate, optional step you
  run yourself only if you're pairing an OBD2 dongle
  (`bt-pin-fix/apply-pin-1234.sh`). The docs now also point out that the PIN
  only needs to be changed for the pairing itself — once a dongle is paired
  the car remembers it by a stored bond key, not the PIN — so
  `bt-pin-fix/revert-pin-0000.sh` should be run right after pairing instead
  of leaving the PIN changed indefinitely.

### Docs
- Added an Open-source Head-unit Software Review
  (`docs/OPEN-SOURCE-HEAD-UNIT-REVIEW.md`), linked from the README, covering
  maintainability, architecture, performance, safety, and community
  recommendations for rooted sideloaded deployment.
- Called out clearly, in `docs/WELCOME.md` and `docs/INSTALL-GUIDE.md`, that
  the Bluetooth PIN change is the one change in the project that survives an
  uninstall or factory reset, since it lives under `/system` rather than
  `/data`.

## [v0.2.0] — 2026-09-15

### ⚠️ Upgrade note for existing installs
This release changes how ModeHelper accepts its own updates. If your
ModeHelper was installed by an **older** release, it cannot update itself
through the new automatic path — it doesn't yet recognize its own package
as a valid update target. Drive Assist detects this up front and tells you
so directly (instead of offering an update that would silently do nothing
once confirmed). One-time fix: re-download and re-run
`drive_assist_installer.apk` from this release. After that, both apps
update themselves automatically from then on. Brand-new installs from this
release are unaffected. Nothing else about ModeHelper — camera safety, the
ADB toggle, drive modes, Drive Assist's own updates — depends on this and
all keep working normally on an older ModeHelper in the meantime.

### Added
- **Dashcam recording limit**: a new "Recording limit (GB)" field in the
  Recordings panel lets you set how much storage the dashcam's ring buffer
  is allowed to use, instead of a fixed 10 GB.
- **OTA updates now cover ModeHelper too**, not just Drive Assist itself.
  The privileged helper used to require a physical `adb install` for every
  fix — including the camera-safety fix below. It now gets its own real,
  build-to-build version number, its own update channel, and the same
  Park-gated confirmation dialog Drive Assist's own updates already use.
  Updating it delivers the standalone installer rather than trying to have
  it narrowly "self-update" — the installer already bundles fresh copies
  of both apps and installs them together, which is simpler and more
  robust than tracking per-package version state through a restricted
  self-check. Verified live on-device, twice: once end to end, and once
  again after finding and fixing a real race condition where ModeHelper's
  own cleanup logic could kill the installer mid-run.
- **Automatic update checks**: Drive Assist now checks for new versions of
  itself and ModeHelper once a day on its own, against your configured
  update server or — if you never set one — GitHub Releases directly.
  Previously this only ever ran when someone pressed "Check Update" or an
  MQTT command told it to, so an install with no private server behind it
  had no way to find out about a new release without being told to look.
  Still fully silent unless something is actually newer, and still
  Park-gated before ever showing a prompt.
- **"Skip this version"**: the update dialog can now dismiss one specific
  version for good, not just "ask again later" — for anyone who's decided
  to pass on a particular build. A newer release still prompts normally.
- **Battery-range chart context**: session bars in Charging Statistics now
  sit on a faint full 0–100% track instead of floating on blank space —
  light blue for the charge already held before the session, light grey
  for the headroom left after it.

### Fixed
- **Cold-weather heating (W1)**: The gentlest heat setting no longer recirculates cabin air on cold days — it now uses outside air, like every other heat setting. Recirculated air was blowing straight at the windshield, which risked fogging it instead of clearing it.
- **Trip energy**: idle power draw after you've actually parked no longer counts toward that trip's consumption, so a short trip's efficiency no longer gets worse just because it took a while to close out.
- **Dashcam recording toggle**: turning recording off in the Recordings panel now actually stays off across a restart. Before, the "Record" control was a momentary button — the car always started recording again on its own at the next boot regardless of what you'd chosen.
- **Home screen card spacing**: a hidden card (like Portão when the gate isn't available) no longer leaves an extra gap behind it — one card-to-card spacing no longer looks wider than the others depending on which card happens to be hidden.
- **"Estacionado" (parked) timer stuck for hours**: opening the app's main screen was silently unregistering the listeners that reset the park timer, record park sessions, and track charging — a `setListener` call was replacing the whole list instead of adding to it, so simply looking at the screen after the first time broke tracking for the rest of the drive. Verified against real trip data: the timer had been stuck on the same 10+ hour-old timestamp across five separate drives in one day before this fix. Fixed by adding to the list instead of replacing it.
- **Parked-monitoring camera safety**: disabled the parked-monitoring probe — it was opening its own independent connection to the same camera the dashcam already uses. On its first real use this froze the factory reverse-camera display on a stale image after a Park-then-Reverse transition, a real safety issue while backing up. Nothing in the app now opens that camera except the dashcam recorder itself.
- **Weekly/Monthly stats hour-of-day chart**: was left blank on Week and Month views ("doesn't apply across a week" per the old logic) even though every other card on the same screen already shows real totals for the period. Now sums each day into one chart, same as those other cards already do.
- **Config screen selected-item style**: now matches this car's own OEM settings menu — a thin accent bar and tinted label — instead of a solid filled pill.
- **Dashcam settings page layout**: recording settings and the clip list below them read as one undifferentiated column; now separated by a clear divider. The recording-limit field and its Save button no longer stretch to the full row width. Each clip row is narrower instead of spanning the whole screen. The clip count/storage line now sits with the clip list it describes instead of up with the settings.

## [v0.1.6] — 2026-09-14

### Added
- **Overlay shortcut**: User can now enable a shortcut that stays on top of every other app, including Carplay or Android Auto. It shows Climate Control, Turbo Mode/Regen and a shortcut to the app.
- **New App Icon**: The app is now identified by the mdi:view-dashboard-varient icon.

### Fixed
- **AVAS (pedestrian warning sound)**: Drive Assist no longer fights a sound picked in the car's own Settings — it applies its saved choice once when the car starts, then leaves whatever is chosen in OEM Settings alone until the next restart. The Config toggle also now reads the car's real state every time the screen opens, instead of showing a value that could be out of date.
- **Gate card**: now shows a real open/closed garage icon that reflects the actual gate state, instead of a plain colored dot.

## [v0.1.5] — 2026-09-14

### Fixed
- A charging session that reached 100% could stay marked "in progress" indefinitely, even after driving away — the car's own charging signal can stay latched at its last reading instead of dropping to zero once the battery is full. The app now closes any open charging session the moment a real trip starts, instead of relying only on that signal.

## [v0.1.4] — 2026-09-13

### Added
- **ADAS override**: Config → Sistema can now turn off AEB (automatic emergency braking) and mute AVAS (the pedestrian warning sound), independent of the car's own menus. AEB asks for confirmation first, since it's the more consequential of the two; both settings persist across restarts until changed back here, and neither requires being parked to change.
- **Valet mode**: a new "Ativar modo manobrista" button on the home screen, for handing the car to a valet or attendant. While active it tracks distance, top speed, and duration separately from your normal trips, shown live on the same card; tap "Encerrar modo manobrista" to end it.
- **Charging power curve**: tap into a past charging session to see its power (and outside/battery temperature, where available) plotted over the whole session, instead of only the session's summary numbers.
- Daily Statistics has a new Day/Week/Month dropdown. Week and Month show the recent weeks or months side by side — by week number or month name — so you can compare periods at a glance instead of only drilling into one day's own hours. Loads quickly even over months of history, and stays on whichever period you pick.
- Dashcam subtitles now include the date and time alongside speed, gear, and temperature, so a clip is timestamped without cross-referencing its filename.
- Config → Sistema now shows the car's Wi-Fi IP address next to the Device ID, so it can be read directly off the screen instead of guessed or hardcoded.

### Fixed
- Recharge session cards: better font-size balance — larger overall text with the added-energy figure de-emphasized relative to the battery-percentage change so the two don't compete for attention on the same line; proper padding on both sides so numbers no longer crowd the card edge; the charge duration now sits next to the start/end time instead of on its own line below.
- The Recharge Stats page's energy-balance chart now sits directly under the battery-range chart at the same width, instead of spanning the full page width disconnected from it.
- Regenerated energy is now shown in purple in the energy-balance chart, distinct from AC charging's blue.
- Charging Statistics: consistent AC/DC colors and icons throughout, in-bar durations on the session list, and de-emphasized units next to the numbers that matter.
- Smaller text throughout Daily Statistics — session rows, chart legends, axis labels, chip labels — was hard to read at a glance from the driver's seat; increased across the board.
- The home screen's third card could get its bottom edge clipped off intermittently, if its content grew after the screen had already laid out the cards. The layout now double-checks itself after settling and re-flows automatically if anything still doesn't fit.

## [v0.1.3] — 2026-09-11

### Added
- New "Show skyline art" toggle in Settings → Appearance, for anyone who prefers a plain background.
- New skyline seed controls: set a fixed seed by hand, cycle to a random one, or turn on "Random every drive" for a fresh skyline each time you shift into Drive.
- Charging Statistics now includes a rolling 30-day energy balance: driving use below zero, with regeneration, AC charging, and DC charging stacked above it for each day. Overnight charging is split across the days it spans.
- Daily Statistics now includes a 24-hour distance chart, split into speed buckets, alongside the day’s drive and recharge event timeline.
- Completed and historical recharge sessions can be given a price, including an explicit R$ 0,00 price.

### Fixed
- Average speed on the Daily Stats screen was averaging in every parked/idle moment of the day, making it look far lower than the car was actually driven. It now reflects real driving speed (distance over driving time).
- Drive and regen mode tiles, the turbo controls, and the appearance row on the config screen all stretched across the whole panel width. They now share one consistent, capped width.
- Turning off "Show skyline art" while the app was already running didn't actually hide it until a full restart.
- Ascent/descent totals could spike wildly: the location reader could pick a fresher but far less accurate network-based position over a real GPS fix, and a bad altitude reading from it would read as a huge fake climb or drop.
- Daily driving consumption and speed-bucket efficiency now exclude energy recorded while the car is in Park, such as parked HVAC use. Zero-speed samples in a driving gear still count, preserving stop-and-go traffic.
- The daily event timeline and hourly speed chart use separate, compact cards so a long event list does not stretch the chart.

### Security
- Hardened several app components against common Android exposure issues (component isolation, query handling).
