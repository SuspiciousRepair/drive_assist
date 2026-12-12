# Drive Assist: a guide for drivers

**English** · [Português (Brasil)](DRIVER-GUIDE.pt-BR.md)

Drive Assist adds the dashboard Geely owners wish the car had shipped with. It
runs on the EX2 / Geometry E centre screen and brings climate shortcuts, a real
driving and charging history, trip maps, useful status, and optional connections
to services you already use — all in one place.

This guide is about using the app. Protocols, vehicle property IDs, and the
reverse-engineering evidence are in the
[technical library](README.md#technical-library).

## Your everyday dashboard

![Drive Assist comfort dashboard](screenshots/comfort-dashboard-live.png)

The home screen is made for quick use while you drive:

- The big number is the outside temperature.
- The comfort ruler asks for cooler or warmer air with one tap, instead of
  setting fan, temperature and A/C one by one. It has 10 cooling marks and 5
  heating marks. Each tap goes to the next mark and changes one small thing,
  so the fan never jumps. The first tap is always the gentlest mark, and a
  mark does the same thing in all weather. To go far in one move, touch the
  bar: touch a mark, or slide a finger along the bar and lift it. When the
  climate is off, the bar shows the 10 cooling marks.
- You can also swipe with three fingers to set the climate, without looking
  for a button. See [Finger gestures](#finger-gestures).
- Large buttons do cooling, heating, recirculation and a window clear.
- You pick what the buttons under cooling and heating do, up to three of
  them: see **Climate card buttons** in [Finger gestures](#finger-gestures).
- While CarPlay or Android Auto is connected, a phone button shows on the left
  bar. Touch it to go to the phone screen. It does not show in Valet Mode.
- While the car charges, a charging card takes the place of the Parked card. It
  shows the time charging, the time left to 100%, the battery level, the energy
  added and the charging power. Tap the card, during or after the charge, to
  open the charge's page: power, temperatures and battery % on one time line
  (move a finger on the charts to read every value), the numbers, the place on
  a map, AC or DC, and the time at 100%. Tap the cost (it has a pencil) to add
  the price.
  After the charge, the card stays until you add the price (zero too). Then it
  closes. **✕** closes it at once, and it also closes when the car leaves Park.
  You can still add the price in Charging stats.
  A charge left plugged in ends 10 minutes after the battery reaches 100%. Its
  end time is the time it reached 100%. Not car-tested.
- Optional cards can show your garage gate, a panel sent by Home Assistant, or
  what your phone plays through the car.

The buttons are large, and most of the screen stays calm, so the useful part is
easy to read at arm's length.

## The car remembers your settings

![Drive mode and regeneration](screenshots/settings-overview-live.png)

Drive Assist remembers the drive mode and regeneration level the car is set to
— whether you changed them in the car's own screen, in Drive Assist, or with
the Regen cycle button — and puts them back in Park when the car starts, so
they survive a shutdown and power-up cycle. Temporary boosts (Turbo and the
Strong-regen toggle) stay temporary. AVAS mute and AEB are controlled
explicitly from Drive Assist (turning AEB off in the car's own screen stays
temporary; turning it off in Drive Assist keeps it off across restarts).

Settings are grouped in **Config**: Doors, Climate, Driving mode, Elements (what
shows on the home screen), Appearance (themes, Auto day/night, and **Driver
side**: Left or Right, detected from the car on first start and changeable
anytime — moving sidebars, card columns, two-pane layouts, floating controls
and art to the driver's side for right-hand-drive cars while keeping card
contents left-to-right), Gestures, and System.

Vehicle settings are applied through the small **ModeHelper** companion that
installs with Drive Assist. The dashboard and the privileged helper stay
separate, for safety and reliability.

## Understand each day, not just the odometer

![Driving stats](screenshots/daily-statistics-live.png)

**Driving stats** turns the car's raw readings into a diary:

- distance, driving time, the speed while moving, and the number of trips;
- the battery in percent: how much you used, the lowest and highest level,
  what the charges put in, and the outside temperature (the battery's own
  too, with an OBD2 dongle);
- **Energy by use**: where a trip's energy went — drive, climate, and other —
  and how much regeneration brought back (measured by CAN). On a downhill
  trip that ended with more battery, it shows **To battery**, and the
  efficiency is below zero;
- efficiency by speed range, in Wh/km;
- climbing, descending and the day's height balance;
- a timeline of drives and charges, with parked time between them;
- a **year of days**: every day coloured by how far you drove, with a week,
  month and year view.

A trip shows in the stats as soon as you shift to P. If you drive off again
within 75 s, it is still the same trip. Not car-tested.

Tap a finished trip (in Park) to see its **route** on an OpenStreetMap map,
coloured by speed. The map needs the internet the first time a place is shown;
after that it is kept in the car, so a trip that ends in a garage still shows its
map. Under the route is the height along the trip, and the trip's numbers,
with the **odometer** at the start and the end.

**Trip scores.** With the trip's numbers are two scores from 0 to 100, measured
by the head unit's motion sensor. **Driver** is how smooth the drive was: hard
brakes, launches, sharp turns, and slowing with regeneration. **Road** is how
rough the surface was. A line under them counts the events, the map marks each
hard bump, and **(i)** explains the scores. Trips recorded before the scores
existed, and trips with less than 20 seconds of movement, have none.

**Colours of the route.** The route and the height chart are coloured by
speed. On a trip that has road data, touch the colour key under the height
chart to colour them by **road score**; touch it again for speed. With the road
score, each stretch has the colour of its own score, from green (smooth) to red
(rough, or a hard bump); grey is a stretch the motion sensor did not measure.
The choice stays for the next trips you open.

Tap the map next to the sessions to open **all routes in one picture**, for the
day, week, month or year you are looking at. Routes are recorded
from **Config → System** (on by default) and stay in the car. You can export
them as **GPX** (one file per day) and the trip list as **CSV**, to a USB stick
or to your phone. Each trip row, on screen and in the CSV, has the odometer at
the start and the end, ready for an expense app.

**Join and split trips.** A short stop cuts one drive into two trips. To see
the whole drive as one, tap the **link** icon on the Sessions card, then tap
the first and the last trip. Everything between them turns blue: the other
trips, the stops and any charge on the way. Tap **Join**. The joined card shows
"2 trips" (or more) and lists the stops and charges inside it. To cut a trip in
two, open it and tap **Split**. The first place where you shifted to P is
picked at once; **‹** and **›** step through the others (or drag on the height
chart). Check the two new trips on the right and tap **Split here**. A trip with no shift to P inside it has no Split.
**Undo join** and **Undo split** on the trip screen put the trips back as they
were recorded: nothing is ever deleted. The height chart marks each toll with a
line; in split mode it also marks each shift to P. The CSV and GPX exports keep the trips as
recorded.

**Dashcam clips of a trip.** The map of the trip screen marks each event clip, held clip and
hand-started recording with a ring, where the car was when the clip began. Touch a ring to play
it. With a continuous recording, touch the height chart at a place and tap **Play clip**: the
video opens at that moment.

If the car was lent out in **Valet** mode, tap its card for a detail screen: a
map of every move, a timeline, the dashcam clips from that time, and the numbers
(moves, time moving and parked, distance, top speed and power, battery and
temperature low to high). It has the driver and road scores too; tap a bump to
open the dashcam clip of that moment.

## Car diary: maintenance, costs and incidents

The **Car diary** (the third icon on the stats screen) keeps what you do to
the car and what it costs:

- **Entries**: tires, service and fluids, electrical parts, looks and body,
  fees and insurance, accessories, parking, tolls and tickets. Each entry
  takes a date, the odometer (filled in from the date), a cost and a note.
- **Next maintenance**: each scheduled item shows when it is due, by distance,
  by time, or both. The intervals are in **Config → Maintenance**: change one
  with the arrows, tap the value to type any figure, and add a schedule to an
  item that has none. A changed row shows a reset icon.
  Set the **pick-up date** under **My car** (and the odometer then, for a used
  car): the first service then counts its 12 months from that day.
- **Postponed**: when the shop looks at a part that is due and says to wait,
  add an entry for that item and pick **Postponed**, with the odometer (or the
  day) to wait for. The item is due again at that point; it is not counted as
  changed.
- **Cost of ownership**: what the car cost in the chosen period, split in four
  groups. Tap the card to see it as money, per km, or in percent.
- **Battery health**: the main battery (state of health comes from the car, no dongle needed)
  and a 60-day chart of the 12 V battery at rest. Readings taken while the car
  wakes or just after a recharge are shown in other colours and do not count
  against the battery.
- **Impacts**: the car's motion sensor notes a hard bump while driving and
  estimates which side it came from (Front, Rear, Left, Right, or Underbody).
  In Park the diary asks whether to keep it. A kept impact has the place on the
  map and, on a car with the dashcam, a trimmed clip with speed/time subtitles.
  Set the sensitivity, or turn it off, in **Config → Dashcam** (or
  **Config → Maintenance** on cars without 360 cameras).
- **Tickets**: type the hour from the notice and the diary finds the place on
  that day's saved route.
- **Export**: the diary as CSV, with its clips, to a USB stick or to your
  phone.

The diary stays in the car and is part of the backup.

## Charging and cost

![Charging stats](screenshots/charging-statistics-live.png)

**Charging stats** keeps every past charge — energy, time, battery change,
average power and the odometer at plug-in. Tap a charge (in Park) to add or fix its price; a free charge can
be saved as zero, and that stays different from a charge whose price you never
entered. To change the currency symbol (R$ by default), go to Config → Elements
→ Localization. There is a month and year view, a battery-temperature card, and a map
of the places where you charge.

A **battery health** card shows kWh per charge, the hours the battery spent below
10% and 20%, and the battery's state of health (from the car, no dongle
needed). Without a dongle, the charge screen still shows the outside temperature during the charge.

## Tolls and parking

Turn on **Detect tolls via OpenStreetMap** under **Config → Integrations →
OpenStreetMap** (off by default). The car then marks each toll plaza and Free Flow gantry it
drives through. It downloads the toll places for wide areas (about 55 km
across), never your route, with the roads they sit on. A toll counts only
in the direction of travel of its road, and only when the car is on that
road: a ramp booth beside the motorway is not charged to cars that stay
on the motorway. After this update, the car downloads each area again
once, the first time it is parked with internet.

The same switch also downloads the speed limits of the main roads in those
areas, from OpenStreetMap, and the car works out the limit where it is.

**Speed limit on the cluster** (same card, off by default, shown only
while the toll switch is on) shows that
limit behind the wheel, in the place where the cluster shows the song
name, for example **60 km/h**, with the road's name (or number) where
the cluster shows the singer, without the kind of road in front ("Rua da
Consolação" shows as "Consolação"). It shows only while you drive (not in P),
while music plays that the Music card knows (the cluster shows that place
only with music, and the app must know the song to give it back) and
while a limit is known. At each new song the car puts the song name back;
the limit returns within 5 seconds. With no limit, or in P, the song name
comes back. After 10 seconds with no GPS (a tunnel) the limit goes. If
Drive Assist is updated or stops while the limit shows, the limit stays
until the next song or until Drive Assist runs again.

- **On the trip screen**, each toll is a pin on the map and a mark on the
  height chart. Tap a toll to set its price. Keep **Remember price for this
  booth** on, and later trips through it take that price.
- **A toll it missed**: touch the height chart where the toll was, then tap
  **+ Add a missed toll**. Pick plaza or Free Flow, and type the price. Later
  trips in the same direction find it.
- **Parking**: on the stats page, tap a **Parked** line to type what that stop
  cost. Pick **Car park** or **Street**, and give the place a name if you
  like. The next time you park there, the name and the last prices are ready
  as one-tap buttons. Stops of 15 minutes or more show a quiet **+ R$**.
  When the car's place is known and OpenStreetMap maps are on, the dialog
  shows where the car was parked.
- **Parking filter**: next to Trips and Charges, **Parking** lists only the
  parked stops (15 minutes or more, or priced) and the Valet stays. Each
  filter button shows how many there are.
- **On the Parked card** at home, tap **+ R$** to type the price right after
  you pay at the kiosk.
- **Valet**: the Valet card and the Valet screen have a **Cost** to set. When
  you end Valet in Park at a place where you paid for Valet before, the price
  asks for one tap.
- The trip screen shows the **parking on arrival** and the trip's **tolls +
  parking**. The **cost of ownership** in the Car diary counts tolls and
  parking in its road group.

On your phone (**Phone access**), **Tolls and parking** lists the booths and
the parking costs to edit with a phone keyboard, and downloads both as CSV.

## Bring your own services

These are optional. Drive Assist works as an in-car dashboard without any of
them. Set them up in **Config → Integrations**, which shows each one's status
(connected, needs setup, or failing).

### Home Assistant

Connect your own Home Assistant server to see battery, range, location, charging,
climate and more at home. Home Assistant can also send a panel to the car — a
ferry wait, a doorbell image — and make a garage-gate button appear when the car
reaches home. Vehicle data goes only to the server you set. See the
[Home Assistant guide](HOME-ASSISTANT.md).

### A Better Routeplanner

Drive Assist can send live battery and position to ABRP, so long-trip planning
matches what the car is doing now. An optional Bluetooth OBD2 dongle gives finer
battery data. See the [ABRP guide](ABRP.md).

### DriveSync (build your own server)

Completely optional and off by default. Drive Assist can sync your trips, routes,
charges, car diary, maintenance costs, Valet stays, and trimmed Car Diary clips to
a server **you build or self-host** implementing the open [DriveSync v1 standard](DRIVESYNC-PROTOCOL.md)
(configured in **Config → Integrations → DriveCompanion**). Drive Assist does not
run a hosted server or include a backend in this repository; nothing leaves the car
unless you enable it and enter your own server URL. Your server can also send
edits back: costs, diary entries, trip joins and splits, and service intervals.
It syncs every 5 minutes and after trips and charges, on any network. Use an
`https://` address. While it is on, Phone access **Auto** does not start the
phone page on home Wi-Fi. Not car-tested.

### Music

Turn on **Config → Integrations → Music → Phone music** and the home screen
shows what your phone plays through the car (Bluetooth, Apple CarPlay or
Android Auto), from any app, with Previous, Play/Pause and Skip. There is no sign-in. Drive
Assist reads this from the car's own music apps; no permission is asked, and
nothing leaves the car. The small equalizer (three sliders) in the card's top-right corner opens the
car's own sound settings, with the equalizer. **Large card** on the same page
gives the card full album art and big Previous, Play/Pause and Skip buttons.

Turn on **Lyrics search** on the same page to see the words of the song. The
**Lyrics** button on the card grows it to two columns and the full height of
the screen. At the top are the art, the song, the artist and the album. Under them are the words of the song,
in time with it: the line sung now in large type, the line before it, and the
next two. The bar at the bottom has Previous, Play/Pause, Skip and **✕**, which closes the
lyrics. The card remembers your last choice, open or closed, from song to song
and after the car sleeps. The card goes back to its normal size when the
Home Assistant panel comes up, or when the other cards need more than one
column. Tap **Lyrics** again and it grows back over the second and third
columns, on top of the cards there. Close it with **✕** to see them again.
It gives way again when more cards come.

The lyrics come from [LRCLIB](https://lrclib.net), a free lyrics site. To find
them, the car sends the song, artist and album names there, once for each song.
The car keeps the lyrics of the last 1000 songs and the covers of the last 200 albums,
so a song heard again needs no internet.
A wrong cover? Press and hold it. The car forgets that album's cover and takes
the cover from the phone again.
Some songs have only untimed lyrics on LRCLIB. The card shows them too, but they
do not move by themselves, and a small struck-through clock shows at the top:
tap the lower half of the lyrics to go down one line, the upper half to go back one. For a song with no lyrics at all, the Lyrics
button is dim, and tapping it says "No lyrics found for this song".
Timed lyrics a little early or late? Tap the lock at the top. The card then
shows every line. Tap each line when it is sung: the other lines move with your
taps, and the car keeps the fix for that song. One tap moves all lines by the
same amount; more taps also fix lyrics that drift. The turning arrow undoes the
fix, and so does holding the cover. The lock closes by itself on the next song. Do this when parked.
With the switch off, the car sends nothing there.

### Dashcam

The optional dashcam uses the car's own 360 cameras and saves telemetry
subtitles (time, speed, gear, brake, speed limit, and event tags) beside every clip, including
trimmed Car Diary clips. Pick one of three modes in **Config → Dashcam** (tap
**(i)** for a quick summary):

- **Off**: cameras stay off.
- **Events**: keeps the last **30 s** in RAM with no flash wear, and
  writes a clip only when an event triggers. The clip covers your **Clip
  window** (6, 10 or 30 s) before and after the event — hard impact
  (tagged with Front, Rear, Left, Right, or Underbody direction), emergency
  braking, parked motion, or a manual recording. An impact counts above
  10 km/h. Emergency braking needs 15 km/h and active braking (pedal, strong
  regen, or CAN AEB deceleration). Strong braking — including short brake stabs,
  braking over a bump or in a turn, and hard-stop nose-dive rebound — is
  distinguished from impacts using CAN speed change, pulse width, and jerk,
  while high-G impacts always trigger. Parked motion needs Park monitoring.
  With Park monitoring off, Events pauses 30 s after you shift to P. While
  **Valet Mode** is on, Events records continuously whenever the car moves
  (and for 30 s after parking) so every valet maneuver is captured in full.
- **Events inbox & learning**: notable motion and braking events are saved in a
  reviewable **Events** list (accessible from **Car Diary** and **Config →
  Dashcam**) with tentative labels, telemetry, and a 3-second motion waveform.
  Tap once to confirm or correct what actually happened (after 6 labels, the
  car adapts on-device to your roads and braking feel), or import any event
  into Car Diary with a 5-second trimmed clip.
- **Continuous**: records 5-minute rolling clips all the time. An event only
  adds a tag to the subtitles.

Tap **Record** to start a **manual long recording** at any time — including after a
bump before stepping out of the car. It starts with the whole 30 s RAM buffer
(when the recorder was running before the tap), stays
recording in Park (up to 30 minutes), and holds every segment in **Held** so
the rolling quota cannot overwrite it; tap again to stop. It also stops when
the car goes off. **Record** is a button on the floating panel, and an action
you pick in **Config → Gestures** for a Climate card button or a finger gesture
("Dashcam clip"); the card button shows the time while it records. It does not
show in Valet Mode. A small camera status
icon in the top status area of the left sidebar shows when the dashcam is armed
(pale) or writing a clip (full colour); tap it to jump straight to **Config → Dashcam**.
**Park monitoring** records motion while parked, **only while the car is awake**
(cameras power off when the car sleeps).

Clips are tagged and filterable (**All**, **Events**, **Parked**, **Held**) and
copy to a USB stick or download to your phone. Read the
[dashcam guide](DASHCAM.md) first: storage and local recording rules vary by
region.

The dashcam works only on cars with the 360 cameras. Drive Assist asks the car.
If the car does not report them, the dashcam stays off and the Dashcam page
shows what the car reported. **Settings → System → Car equipment** shows the
same values on every car.

## Finger gestures

Three, four or five fingers on the screen do things without a button. One
finger works as always. Start a gesture away from the screen edges.

You pick what each gesture does. A swipe has two ways: up or right is more,
down or left is less. At first:

| Gesture | What it does |
|---|---|
| 3 fingers up / down | Temperature: the car's temperature 1 °C up / down |
| 3 fingers right / left | Fan: the car's fan one level up / down |
| 4 fingers sideways | Drive Assist and CarPlay or Android Auto swap places |
| All other gestures | Nothing |

Set them in **Config → Gestures**:

- **Multi-finger gestures** turns them all on or off. They are on at first.
- **Also on other apps' screens** makes them work over the map, the music,
  CarPlay and Android Auto too. That app also gets your fingers: a swipe on the map also
  moves the map. This needs a small reader that ModeHelper starts as root
  (see [ADB and root safety](ADB-ROOT-SAFETY.md)). After you turn it on, it
  can take a minute to start. It is off at first.
- **3 fingers**, **4 fingers** and **5 fingers** each have three settings:
  **Swipe up / down**, **Swipe left / right** and **Tap**. A tap is quick,
  with all fingers at once, without moving.
- A swipe setting is one of: **Temperature** (the car's temperature, 1 °C a
  swipe), **Comfort ruler** (one mark warmer or cooler), **Fan** (one level
  a swipe), **Volume**, **Screen brightness** (the car's own setting, one
  step a swipe), **Darkest mode** (the same both ways), **Next / previous
  song** (right or up is the next song), the swap with CarPlay or Android
  Auto (the same both ways), **Home Assistant 1** to **4**, or nothing.
- **Darkest mode** on a gesture makes the screen dark at once, on any
  screen, at any hour and in any gear. The Darkest mode switch does not
  need to be on. A touch or a gear change brings the light back. Make the
  gesture again to make it dark again. It uses the Darkness you set in
  **Config → Appearance**.
- **Home Assistant 1** to **4** do nothing in the car. The car tells Home
  Assistant, and an automation there does the work (lights, a door). A tap,
  a pinch and a Climate card button can use them too. They show only with
  MQTT on. See [MQTT guide](MQTT-GUIDE.md), "Gestures and buttons that
  start an automation".
- **2 fingers** has a tap, pinch in (the fingers come together) and pinch
  out. They work only on Drive Assist screens, because other apps use two
  fingers themselves. While one of them has an action, a touch with two
  fingers on a Drive Assist screen is a gesture and does not reach the
  buttons under it.
- A tap or a pinch runs one action: recirculation, the rear defroster, the window purge, climate off, Turbo,
  Regen, AVAS mute, a dashcam clip, play / pause, Darkest mode, swap with CarPlay or
  Android Auto, open CarPlay or Android Auto, open Drive Assist, Back, the
  garage gate, Home Assistant 1 to 4, or nothing. Back goes one screen back
  on Drive Assist screens, and does nothing on the main page. The garage
  gate works only while the gate button shows on the main page. Turbo shows only
  when Turbo is on in Config. Dashcam clip shows only on a car with cameras.
  Climate off only turns the climate off. The swap opens the phone screen
  from Drive Assist when a phone is connected, and brings Drive Assist back
  from another app's screen.
- **Climate card buttons** picks the buttons under cooling and heating on
  the Climate card: **Button 1** (recirculation at first), **Button 2** (the
  window purge at first) and **Button 3** (nothing at first). A button can
  be recirculation, the window purge, the rear defroster, climate off,
  Turbo, Regen, AVAS mute, a dashcam clip, open CarPlay or Android Auto, or
  Home Assistant 1 to 4, or nothing. A button set to nothing does not show.
  In Valet Mode only the climate buttons show.

## More you can do

- **Phone access**: scan a QR code on the car screen to get a page on your phone
  for backups, clips, trip files, and toll and parking prices. At the bottom,
  **App version** shows the installed Drive Assist and ModeHelper versions
  (or "ModeHelper: not installed"): tap the text to select it, then copy it. It runs only in Park, on the
  local network.
- **Valet Mode and the PIN**: while Valet Mode is on, the home screen shows
  only Climate and the Valet card, the music volume goes to zero, and Config
  is closed (with a PIN set, the PIN opens it). The floating panel shows only
  the climate, and finger gestures are off. Under **Config → Security** you can set a PIN of 4 to 6 digits
  and choose what it guards: ending Valet Mode, opening Config, or both. With
  no PIN set, nothing asks for one. The PIN page is a page of its own; Config
  opens after it. The PIN is not asked while the car sees
  something of yours: your iPhone on the USB cable, a trusted Wi-Fi (connected
  with its password, or one of its known routers heard near), or a
  trusted Bluetooth phone or beacon near the car (the phone need not be
  connected). **Forgot PIN?** works with a trusted
  device near, or when parked at the safe place you saved. The PIN stays on
  the car and is not in backups.
- **Backup and restore**: save your settings, trips and certificates to a USB
  stick and to the car, locked with a password you choose.
- **Day and night** (Config → Appearance), in two groups.
  **The car goes dark** rules every screen of the car. **Car's times**: the
  car changes between its light and dark look at its own two times (06:30
  and 18:00 as shipped). **Sun**: the two times follow sunrise and sunset
  where the car is. **Sun and cameras**, only on a car with 360 cameras: the
  sun's times, and the dark look too where the cameras see little light for
  a minute (a garage, a tunnel, a storm). The cameras then stay on while the
  car is on, also with the dashcam **Off**; nothing is recorded for it. Each
  tile shows its two times. The car's own choice still rules: a car set to always Light or always Dark stays there.
  **Drive Assist stays** rules only Drive Assist's own screens: **Light**,
  **Dark**, or **Same as the car**. A theme with one look only does not
  show this group.
- **Darkest mode**: at night, after a minute of driving with no touch, the
  screen goes to its lowest light and a dark layer covers the Dashboard. A
  touch or a gear change brings it back. It runs only in its own hours
  (21:00 to 06:00 by default; drag the handles on the 24-hour line).
  Darkness makes it even darker: 0 % is the lowest light only, 100 %
  turns the screen off (70 % by default). Turn on **On every screen** to
  darken every app, not only the Dashboard. Its Try button shows it at once.
  A finger gesture can also turn it on at once: see
  [Finger gestures](#finger-gestures).
- **Car app translations** (Config → Integrations): better text for the car's
  own Energy, Wi-Fi, Settings and Permissions apps. The car's files are not changed; Remove
  or Cleanup takes it away. Install and Remove wait for Park.
- **CarPlay night fix** (Config → Integrations): under a bridge, in a tunnel
  or in a garage the car's lamps come on, and CarPlay goes dark and then
  light again. With this on, CarPlay follows only the head unit's own
  day/night. The car's files are not changed; Turn off or Cleanup takes it
  away. Turn on and Turn off wait for Park, and a phone session that is open
  at that moment restarts. It works only on the service version it was made
  for; on any other, nothing is changed.
- **Lock sound**: change the sound the car plays when it locks, or import your
  own.
- **Cleanup**: a screen that removes Drive Assist, its helper and the CAN reader,
  and gives the car's own lock sound and day/night times back — useful before
  a workshop visit.

## What Drive Assist can control

Drive Assist mostly touches comfort and convenience: climate, drive mode,
regeneration, cabin lights, windows, charging, and the optional Home Assistant
gate.

It does not steer, brake, accelerate, unlock doors, or release the boot. Door and
body signals it shows are read-only.

Two switches affect safety systems, and both are your choice: one can turn off
AEB (automatic emergency braking), and one can mute AVAS (the pedestrian warning
sound). The [safety and privacy guide](WELCOME.md) lists everything the app can
read, change and send. On a car that reports no AEB, the AEB switch is not
shown.

## Getting it onto the car

The easiest way for most owners is the single USB installer — see the
[short installation guide](QUICK-INSTALL.md). The car must already be unlocked
for third-party app installation.

Owners who already use ADB have computer-assisted methods too. Start with the
choice guide in [Installation](INSTALL-GUIDE.md).

## Where to go next

- [Install Drive Assist](QUICK-INSTALL.md)
- [Understand root ADB access](ADB-ROOT-SAFETY.md)
- [Connect Home Assistant](HOME-ASSISTANT.md)
- [Connect ABRP](ABRP.md)
- [Read the safety and privacy explanation](WELCOME.md)
- [Browse the technical discoveries](README.md#technical-library)
