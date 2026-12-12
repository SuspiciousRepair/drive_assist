# Driver-facing release notes

Short, plain-language notes for the in-car "What's new" update dialog —
not the full technical history (that's `CHANGELOG.md`, for GitHub).

Add a new `## vX.Y.Z` section here at the same time you close out a
version in `CHANGELOG.md`. `build.sh` reads only the newest section here,
bundles it into the app, and refuses to build if the newest version here
doesn't match the newest version in `CHANGELOG.md` — so this can't go
stale the way the raw-copied changelog did.

Rules for entries: one line per bullet, plain words, no code names, no
issue numbers, no markdown emphasis (the update dialog is plain text).

## v0.13.9 — 2026-12-12

- Fixed: each toll now shows the right booth and direction, and a toll on a road beside yours is no longer counted.

## v0.13.8 — 2026-12-10

- Fixed: the speed limit on the cluster now shows when the song has no singer or album, or very long names.

## v0.13.7 — 2026-12-10

- Changed: a manual dashcam recording now starts 30 seconds before you tap Record.
- Changed: the dashcam Clip window can now be 30 seconds, as well as 6 or 10.

## v0.13.6 — 2026-12-07

- New: Events list in Car Diary and Dashcam. Review motion and braking events with a 3-second graph, tap to confirm or correct what happened so detection adapts to your roads, or save any event to Car Diary with its clip.
- Changed: Config, Dashcam is in a clearer order, and each option has an (i) button that explains what it does in large text.
- Changed: Park monitoring ignores reflections on the car body and watches the area right next to the car.
- Changed: better distinction between hard braking and real impacts, including braking over bumps or in turns.
- Fixed: Valet Mode now records continuously whenever the car moves in Events mode, instead of only saving small clips while parked.
- Fixed: a closed Home Assistant panel stays closed when its live picture refreshes.

## v0.13.5 — 2026-12-05

- New: a finger gesture can make the screen dark at once. A touch brings the light back. Pick Darkest mode in Config, Gestures.
- Fixed: the Stats page no longer blinks each 30 seconds, and the map keeps the trip you picked.
- Fixed: the Diary page changes only the cards that changed.
- Fixed: Stats and Diary pages start at the top, in line with the left bar.
- Fixed: the Diary dot goes away when you close a 12 V battery alert.
- Fixed: a low 12 V reading while the car wakes no longer causes a false Watch.

## v0.13.4 — 2026-12-04

- New: the road's speed limit on the cluster, where the song name shows. Turn it on in Config, Integrations, OpenStreetMap.
- New: a swipe can set the screen brightness. Pick it in Config, Gestures.
- Fixed: AVAS comes back with the sound you had, not the car's first sound.

## v0.13.3 — 2026-12-03

- Fixed: the dashcam on Continuous records again with Sun and cameras picked.
- Fixed: short pop-up messages are big enough to read.
- Fixed: Valet Mode hides the Climate card buttons you picked.
- Fixed: hard braking is not saved as an impact in three more cases.
- Fixed: with Sun and cameras, the car no longer stays dark by day, and nothing is set at night.
- Fixed: the window button and the window gesture no longer leave a window open.
- Fixed: the Record button's timer counts when a gesture starts the recording.
- Fixed: Climate card buttons for Regen, AVAS and Turbo show their state.
- Fixed: a Home Assistant button says when nothing was sent.
- Changed: Car Diary clips are never deleted by the dashcam. They still count in the storage limit.
- Changed: Car Diary clips are in the clip list, under a Diary chip.
- Changed: an old battery value from the OBD2 dongle is no longer shown as live.

## v0.13.2 — 2026-12-02

- New: pick what each finger gesture and each Climate card button does. Set them in Config, Gestures.
- New: gestures and buttons can send an action to Home Assistant.
- New: day and night can follow the sun and the 360 cameras. The car goes dark in a garage or a tunnel. Pick it in Config, Appearance.
- New: the Music card has a Previous button, and the lyrics glide from line to line.
- New: colour a trip's route by road score. Touch the colour key under the height chart.
- New: battery health comes from the car itself, with no dongle.
- New: more battery values from the OBD2 dongle.
- Changed: the Record button left the left bar. Pick Dashcam clip for a Climate card button or a gesture.
- Changed: the camera icon on the left bar is pale while armed and full colour while it records.
- Changed: a copy of the database is kept before each upgrade.
- Fixed: hard braking is no longer saved as an impact.
- Fixed: daily charge totals count every charge again.
- Fixed: Car Diary clips no longer fill the storage.
- Fixed: lyrics for YouTube Music over Bluetooth.
- Fixed: an old CarPlay title no longer stays on the Music card after the phone leaves.

## v0.13.1 — 2026-11-30

- New: CarPlay night fix. The car's lamps no longer make CarPlay go dark under a bridge or in a garage. Turn it on in Config, Integrations.
- New: dashcam clips show on the trip map. Touch a mark to play the clip.
- New: the dashcam subtitle shows the battery power in kW.
- New: day and night can follow the sun where the car is. Pick it in Config, Appearance.
- Changed: straighter pictures in the clip player.
- Changed: less work for the head unit while the car is off.
- Fixed: the motion sensor is woken after the car sleeps, so trips get their scores again.
- Fixed: the PIN for Config is a page of its own.
- Fixed: a trusted Wi-Fi with more than one router is known again.
- Fixed: the trusted Bluetooth phone counts when it is near, not only when it is connected.
- Fixed: the trusted iPhone on the cable stays known after the app restarts.

## v0.13.0 — 2026-11-29

- New: finger gestures. Swipe three fingers to change the car's temperature and fan. Set them in Config, Gestures.
- New: a four or five finger tap runs an action you pick, such as the rear defroster.
- New: dashcam modes Off, Events and Continuous. Events saves a clip only on an impact, hard braking or the camera button.
- New: the camera button starts a long recording. The clip loop does not overwrite it.
- New: a phone button on the left bar while CarPlay or Android Auto is connected.
- New: optional sync with your own server (DriveSync). It is off until you set it up.
- Changed: a trip shows as soon as you shift to P, and you can edit it at once.
- Changed: a wider left bar and tighter cards.
- Changed: car data from CAN is always on. The switch is gone.
- Changed: the comfort ruler shows a hotter or colder setting on the right mark.
- Changed: Valet Mode turns finger gestures off, and the floating panel shows only the climate.
- Fixed: a downhill trip that charged the battery shows its real efficiency, below zero.
- Fixed: a charge left plugged in ends when the battery is full.
- Fixed: the screen behind the wheel follows day and night after each start.
- Fixed: CarPlay no longer shows as connected with no phone.

## v0.12.1 — 2026-11-28

- New: a rear defroster button on the Climate card. Turn it on in Config, Elements.
- Fixed: an update is checked once more before it installs. It does not start out of Park or during a charge.
- Fixed: the update window opened from Config closes when the car leaves Park.

## v0.12.0 — 2026-11-27

- New: Car diary. Keep maintenance, costs and tickets on one page. The car tells you what is due next.
- New: trip scores. Each trip gets a score for your driving and a score for the road.
- New: tolls and parking. Type what a stop cost. With OpenStreetMap on, the car finds the tolls by itself.
- New: join two trips into one, or split a long trip.
- New: a PIN for Valet Mode and Config. It is optional, and your phone near the car takes its place.
- New: right-hand drive layout.
- Changed: the comfort ruler has 10 cooling marks and 5 heating marks. One tap is one small change.
- Changed: touch the ruler's bar to go to a mark at once.
- Changed: Valet Mode shows only the climate.
- Changed: tap Lyrics to bring the big lyrics card back when other cards made it small.
- Changed: the trip screen is tidier and shows the odometer.
- Fixed: old trips no longer show 0 km after 90 days.
- Fixed: drive mode and regeneration come back after a remote A/C start.
- Fixed: window targets go in steps of 10.

## v0.11.5 — 2026-11-27

- Fixed: the car's drive mode and regeneration level are remembered and put back in Park at each start, also when you changed them on the car's own screen.
- Fixed: AVAS mute and AEB set in Drive Assist come back after a start.
- Changed: the Restore at car start switches are gone from Config, Drive mode. The restore is always on.

## v0.11.4 — 2026-11-27

- Fixed: the window button now closes windows that are set to open only a little, such as 10 %.

## v0.11.3 — 2026-11-23

- New: fix lyrics that run early or late by tapping the lock icon on the lyrics card and tapping each line as it is sung.
- New: press and hold the album cover on the music card to reload it from the phone.
- Changed: Charging stats now uses the same charging event cards as the Stats page (battery, energy added, average power and cost), while the Home screen keeps its own charging card. Tapping a charge on the Stats page opens the full charge page.
- Changed: the music card uses an equalizer icon for sound settings and shows a small icon when a song's lyrics have no timing.
- Fixed: climb, day peak and height charts no longer count GPS height jumps or the first 90 seconds after trip start.
- Fixed: the music card updates the album name and cover when a player sends the album after the song title.

## v0.11.2 — 2026-11-23

- Changed: a finished charge's card on the home screen has a close button. It also closes when the car leaves Park, or when you add the charge's price.
- Changed: the charge page has three charts, each with its own scale: power (blue for AC, green for DC), temperature and battery level. The cost has a pencil to show you can change it.
- Fixed: updates over the air reach the car again.
- Fixed: on the Stats page, Energy by use keeps a trip when the app restarts during the drive.
- Fixed: the music card shows the song's own cover, not the cover of the song before.

## v0.11.1 — 2026-11-23

- Changed: the Stats page has a new Battery card showing the battery used in percent, lowest and highest level, charged energy and count, outside temperature, and battery temperature with an OBD2 dongle.
- Changed: on the Stats page, the Trip card is now Driving, with moving speed (excluding stops) and the number of trips with km per trip.
- Changed: on the Stats page, the top date and period row stays in place while the cards scroll under it.
- Fixed: on the trip page, the height chart no longer starts below 0 m near sea level, and its height labels use round 50 m steps.

## v0.11.0 — 2026-11-23

- New: a page for each charge. Tap the charging card to see the power, temperature and battery charts, the numbers and the map.
- New: the music card shows what your phone plays through the car (Bluetooth, CarPlay or Android Auto), with no sign-in. Turn it on in Config, Integrations, Music.
- New: song lyrics on the music card, in time with the song. Turn on Lyrics search in the same place.
- New: choose the currency for charge costs (Config, Elements, Localization).
- New: the dashcam subtitle shows when the brake pedal is pressed.
- Changed: a smaller charging card with more information. Charging stats uses the same card.
- Changed: Later on the update window waits for a newer version, or for a check you start in Config.
- Changed: the car keeps the lyrics of 1000 songs and the covers of 200 albums.
- Removed: the Spotify sign-in. The music card works with any music app.
- Fixed: the Stats page scrolls again, and a trip's map shows only its own charges.
- Fixed: the music card follows the player that really plays, and finds the phone again by itself.
- Fixed: park monitoring records the first seconds of a drive and no old video.

## v0.10.0 — 2026-11-20

- New: Darkest mode. At night, after a minute of driving with no touch, the screen goes to its lowest light. Darkness makes it darker, up to the screen off. It has its own hours, can cover every screen, and Try it shows it at once. A touch or a gear change brings the light back.
- New: better text for the car's own Energy, Wi-Fi and Settings apps (Config, Integrations, Car app translations).
- New: the energy chart shows where the energy came from: the battery and regeneration.
- Fixed: the drive mode and regeneration you saved come back even when you wait before you start the car. They are put back only in Park.
- Fixed: combustion mode and your own lock sound play when the car locks.
- Fixed: the charging map fills in the pieces that did not load.

## v0.9.1 — 2026-11-19

- New: tap a Valet card to see a map of the moves, a timeline, the dashcam clips and the numbers.
- New: trip maps are saved in the car while you drive, so a trip that ends in a garage still shows its map.
- New: on the charging page, battery health shows the hours below 10% and 20%, and the battery's health with the OBD2 dongle.
- Changed: trip maps show a green dot at the start and a checkered dot at the finish.
- Changed: on the trip screen, the height chart shows at least 200 m, so small hills look small.
- Changed: on the trip screen, speed is two big numbers. Tap them to see what they mean.
- Changed: tap the energy chart to show kWh, Wh/km or %.
- Changed: tap under the year of days to see what each colour means in km.
- Changed: the charging page shows kWh per charge, and the outside temperature when there is no OBD2 dongle.
- Fixed: a piece of trip map that did not load now loads again by itself.

## v0.9.0 — 2026-11-18

- New: trip routes are drawn on a map (OpenStreetMap). The map is kept in the car, so a place seen once shows again with no internet.
- New: the charging page shows a map of the places where you charged. Charges from before 16 Nov 2026 have no place, so they have no pin.
- New: the charging page has four cards (charges, cost, low battery, battery temperature) and a month or year picker.
- New: the stats page shows a year of days. Tap a day, a week or a month to see it.
- New: export trip routes as GPX files, to the USB stick and to the phone.
- New: open a trip to see where its energy went: drive, climate and other.
- New: the climate ruler learns the changes you keep by hand (Config, Climate).
- New: Cleanup also removes the helper app and the CAN reader, and asks what to do with ADB.
- Changed: consumption is shown in Wh/km everywhere.
- Changed: the climate ruler uses one set of settings for each outside temperature band.
- Changed: Config, Drive mode is calmer, and the regen buttons show the regen icon.
- Changed: Extra dark goes darker.
- Changed: C3 blows softer.
- Changed: Config, System, Trip routes can clear the saved map.
- Fixed: a charge now saves the place where it took place.
- Fixed: the floating button shows after a new install.
- Fixed: the AVAS switch no longer jumps from off to on.
- Fixed: CAN power read a little low.
- Fixed: many small fixes from a code review.

## v0.8.0 — 2026-11-17

- New: each trip saves its route. Tap a finished trip on the stats page to see it, with a height profile and the trip numbers.
- New: All routes shows every trip in one picture, and you can pick which trips.
- New: Extra dark. At night the Dashboard goes as dark as the screen allows while you drive (Config, Look, Dark mode).
- New: the front defogger button shows at once on the climate ruler and in Home Assistant.
- New: the car's low-tyre warning, per wheel, in Home Assistant.
- Fixed: a home charge is no longer shown as a DC fast charge.
- Fixed: the first Cooler or Warmer tap of a trip no longer makes the cabin warmer.
- Fixed: a change you make right after the car starts now stays (AVAS, regen, drive mode).
- Fixed: a charge no longer gains energy while the screen sleeps.
- Fixed: the dashcam Record switch stays on after a tap.
- Fixed: the USB export always copies the newest data.
- Changed: the Regen and AVAS buttons follow changes made on the car's own screen.

## v0.7.0 — 2026-11-15

- New: phone access. Pair your phone with a QR code (Settings, System, Phone access).
- New: from the phone, download trips, charges, backups and dashcam clips, and restore a backup.
- New: type the long settings, like the MQTT password, with the phone keyboard.
- New: the floating panel shows the same buttons as the Turbo card.
- New: a regen icon that fills one, two or three parts for Low, Medium and High.
- Changed: the backup now keeps every setting.
- Fixed: the Regen button on the floating panel steps through Low, Medium and High.
- Fixed: a button you switch off goes away from the floating panel at once.

## v0.6.1 — 2026-11-15

- Fixed: the AVAS button on the Turbo card now turns the pedestrian warning sound on and off.
- Changed: the AVAS button shows a sound icon when AVAS is on and a muted icon when it is off.
- Fixed: the AVAS switch in Settings now shows what the car really has.

## v0.6.0 — 2026-11-15

- New: pick the buttons on the Turbo card: Turbo, Regen and AVAS (Settings, Drive, Turbo).
- New: an AVAS button on the Turbo card turns the pedestrian warning sound on and off.
- New: the Regen button can step through Low, Medium and High.
- New: copy dashcam clips to a USB stick, with speed and time subtitles.
- New: each trip now saves its drive mode and regen level, for efficiency per mode later.

## v0.5.0 — 2026-11-14

- New: backup and restore inside the app, locked with your password, on the USB stick and the car.
- New: choose the sound the car plays when you lock it, or use your own sound.
- New: exact energy from the car itself, without an OBD2 dongle (on by default).
- New: export charges and trips as spreadsheet files to the USB stick.
- New: clearer parked and driving cards on the home screen.
- New: one Integrations page shows Home Assistant, OBD2, ABRP and Spotify at a glance.
- New: switches to keep Wi-Fi on, and to restore drive mode, regen, AEB and AVAS only when the car wakes.
- Changed: changes you make on the car's own screen now stay; the app no longer undoes them every few seconds.
- Changed: bigger text in the settings sidebar.
- Fixed: the buildings follow the cabin light in follow drive mode.
- Fixed: card buttons on the right side of the home screen work again.

## v0.4.10 — 2026-11-09

- Fixed: the comfort slider no longer jumps to the heating side while the
  car is still cooling on a cool evening.

## v0.4.9 — 2026-10-08

- Fixed: the pedestrian warning sound (AVAS) no longer turns itself back
  on after the car wakes up.
- Fixed: the hidden night theme switch works again.

## v0.4.8 — 2026-10-02

- Fixed: turning the pedestrian warning sound (AVAS) off now works.
- Fixed: a charge left plugged in after full no longer adds energy that
  never flowed. Past charges are corrected.
- Fixed: the Week and Month speed chart now shows the whole period.

## v0.4.7 — 2026-09-30

- Fixed: a day no longer shows the whole odometer as the distance
  driven. Days already shown wrong are repaired.

## v0.4.6 — 2026-09-28

- Fixed: the car no longer goes online and offline again and again in
  Home Assistant.

## v0.4.5 — 2026-09-28

- Fixed: when you turn Valet off while driving, the rest of the drive
  now stays in the trip list after you park. Drives hidden by this bug
  show again.

## v0.4.4 — 2026-09-28

- Fixed: the OBD2 battery temperature shows the real value. It used to
  show numbers like 67 or 79 °C on a cool day.
- Improved: with Park monitoring on, the dashcam records in Park only
  when something moves. Each clip starts a few seconds before the
  movement. Leaves in the wind are ignored.

## v0.4.3 — 2026-09-27

- Fixed: opening Appearance in the settings no longer closes the app.
- Fixed: the dashcam no longer keeps a tiny clip each time you turn
  the car off.

## v0.4.2 — 2026-09-27

- Improved: dashcam videos survive a crash or power cut, losing at most
  about a second, and repair themselves. They also wear the car's storage
  much less.
- Fixed: the dashcam video now closes when you turn the car off.
- Fixed: the dashcam restarts itself if it stops unexpectedly.
- New (experimental, off by default): Park monitoring keeps the dashcam
  video when something moves near the car while it is on in Park.
- Fixed: Home Assistant connection switches to the remote address quickly
  when you leave home.

## v0.4.1 — 2026-09-26

- New: recover an unclosed dashcam recording directly in the app. It
  keeps the speed and driving data and takes only seconds.
- Improved: the app and the dashcam now run much faster and use less
  processor time on this head unit.
- Fixed: a dashcam recording that could not be closed was deleted instead
  of being kept for recovery.
- Fixed: recordings saved by a parked event could be deleted automatically.
- Fixed: unclosed recordings no longer fill up the dashcam storage.
- Fixed: the EX2's battery temperature no longer shows impossible
  sub-zero readings caused by a generic sensor offset.
- Fixed: ABRP no longer drops a reading when the charging sensor is
  briefly unavailable.
- Fixed: ABRP could show two drives with a stop between them as one drive.

## v0.4.0 — 2026-09-24

- Fixed: the gate button could look connected and do nothing when
  pressed.
- Fixed: a charge session could stop tracking early on a brief signal
  hiccup. Charging sessions now also survive a crash or an update
  installing mid-charge.
- Fixed: an update could start installing during an active fast charge.
- Fixed: the app could sometimes still think you were charging for a
  while after you'd actually driven away.
- Fixed: the app could keep offering an update you already installed.
- Fixed: a short trip, or a day of real driving, could show as
  "estimated" even though the car's sensor was connected the whole time.
- Fixed: an ordinary home charge could show up as a fast charge in ABRP.
- Fixed: several small issues with the large Spotify card added last
  release.

## v0.3.2 — 2026-09-22

- Fixed: a drive right after turning off Valet mode could disappear from
  your trip history instead of showing up.
- Fixed: another case of a driving trip mislabeled as "estimated" when
  it was really measured by the car.
- Changed: you can now turn off Valet mode while driving, not just while
  parked.

## v0.3.1 — 2026-09-22

- New: a large Spotify card, with full album art and big Play/Skip
  buttons. Pick it in Settings > Spotify.
- New: each window can now open to its own amount when you crack all
  four at once, instead of all four opening the same amount.
- Fixed: a rare case where a driving trip could get mislabeled as
  "estimated" even though it was measured by the car.

## v0.3.0 — 2026-09-21

- Fixed: a fast charge could show up in your history as barely any
  charge at all. Charging tracking now double-checks the car's real
  charging state instead of trusting one sensor.
- Fixed: the app could slow the whole system down, sometimes stopping
  your music.
- Fixed: the update popup no longer asks you to update twice in a row.
- Fixed: weekly driving reports now start on Monday, so a weekend stays
  together on one report instead of split across two.
- Fixed: a week of driving data (Sept 10-17) was wrongly labeled as
  estimated. It's now correctly shown as measured.
- New: the Driving Mode, Doors, and Elements screens now show real car
  artwork instead of a plain background.
- New: the Eco/Comfort/Sport cards have a cleaner look with real icons.
