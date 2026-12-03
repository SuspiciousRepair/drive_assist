# Safety and privacy

This page says what Drive Assist reads from the car, what it can change, and
where it sends data. Each statement here was checked against the source code.
If you find one that is wrong, please open an issue.

Drive Assist has no account, no sign-up and no analytics. The developer gets
no data from your car.

## What it reads

| Data | Where it comes from |
| --- | --- |
| Battery level, charging state, plug, charge current limit | The car's own Android interface (VHAL) |
| Speed, gear, odometer, range, drive mode, regen level | VHAL |
| Doors, windows, climate settings, outside temperature | VHAL |
| Low-tyre warning, one per wheel | VHAL. This car has no tyre pressure sensors, so there is a warning but no pressure value |
| Battery voltage, current and power, climate power, charger power, speed, brake pedal switch | The car's CAN bus, read-only |
| For the dashcam: the ESC emergency-stop hazard, the AEB status and warning, the airbag crash output | The car's CAN bus, read-only. Only the ESC hazard can start a dashcam clip (with the brake pressed, at 15 km/h or more). The others are only written to the app's log |
| Finer battery level, battery temperature, battery health | An OBD2 Bluetooth dongle, if you pair one |
| Position, altitude, heading | The head unit's GPS |
| Front and rear camera video | The car's camera service, for the dashcam |
| The song that your phone plays through the car | The car's own music apps (Bluetooth, CarPlay, Android Auto), if you turn on **Phone music** |
| Touches with three or more fingers on other apps' screens | The touchscreen, read as root by the gesture reader, only while **Multi-finger gestures** and **Also on other apps' screens** are both on (Config > Gestures). Drive Assist gets only the name of the gesture, not the touches |

### The CAN reader

Since v0.5.0 Drive Assist reads the CAN bus. This is always on and has no
switch; Config > System shows its status under **Car data (CAN)**. The reader is
[roadcast](../third_party/roadcast/README.md), a small program that runs as
root on the head unit. ModeHelper starts it through the car's local ADB. It
only listens: it never sends anything to the car. **Cleanup** (Config >
System) removes it.

## What it can change

- **Climate**: temperature, fan, A/C, recirculation and rear defrost.
- **Drive mode and regen level**, including putting your saved choice back
  when the car wakes.
- **AEB (automatic emergency braking)**: a switch can turn it off, after a
  confirmation. This is the only setting in the app that reduces a safety
  system. It is on unless you turn it off.
- **AVAS (pedestrian warning sound)**: can be muted.
- **Windows**: opens them a crack when a door opens (off by default), and a
  button opens them halfway to let hot air out.
- **Cabin ambient light**: colour, brightness and mode.
- **Charging**: start and stop AC charging, and set the current limit from
  5 A to 32 A.
- **Parking mode**: keeps the car's accessories on, with a timer.
- **Lock sound**: the sound the car plays when it locks.
- **The text of the car's own apps** (Energy, Wi-Fi, Settings, Permissions), only after
  you tap Install in **Car app translations**. A patched copy is put in
  front of each app; the car's own files are not changed. Remove (or a
  reboot with the integration off) gives the factory text back.
- **The car's phone projection service** (CarPlay), only after you tap
  Turn on in **CarPlay night fix**. A copy with one call removed is put in
  front of the service, so the car's lamps do not make CarPlay go dark. The
  car's own files are not changed. Turn off (or a reboot with it off) gives
  the factory service back.
- **Screen brightness**: Darkest mode dims the panel at night.
- **The two times of the car's day/night schedule**, only while **Sun**
  or **Sun and cameras** is picked: sunrise and sunset where the car is,
  worked out on the car. **Car's times**, or Cleanup, gives the car's own
  times back.
- **The cluster's day or night look** (the screen behind the wheel): after
  each car start, ModeHelper sends the head unit's day or night mode to the
  cluster twice, 15 s and 90 s after the start.
- **Edits from your DriveSync server**, only while **Sync with
  DriveCompanion** is on and only if the server offers them (`inbox.v1`):
  a charge's cost; parking costs (add, change, delete); Car Diary entries
  (add, change, delete, add an occurrence, mark resolved); a toll booth's
  price and on/off; a toll passage's cost; trip joins and splits (add,
  delete); maintenance intervals.
- **Wi-Fi and ADB** on the head unit (see below).
- **Its own updates**: it downloads and installs new versions, only in Park.

## What it cannot do

The app has no code for any of these:

- Locking or unlocking the doors, or opening the trunk.
- Steering, acceleration or motor torque.
- Applying or releasing the brakes. (It reads the brake pedal switch. It can
  turn AEB off, as said above.)
- Exterior lights, wipers or the horn.
- Airbags or any other restraint system.

## Where data goes

Nothing leaves the car unless one of the rows below applies.

| Destination | What is sent | When | How to stop it |
| --- | --- | --- | --- |
| Your own DriveSync v1 server (optional; build or self-host your own) | Vehicle state, daily stats, trips, GPS routes, trip joins and splits, charges, Valet stays, tolls, parking, Car Diary entries, 12 V and battery health readings. Video: only the short clip saved with a Car Diary entry, and only when the server offers `blobs.v1` | Off by default. Only after you turn on **Sync with DriveCompanion** in Config > Integrations > DriveCompanion and enter your server URL. Then every 5 minutes, after a trip, a charge or a Car Diary change, at the shift to P, and when you tap **Sync now**, on any network the car has. Drive Assist includes no server or cloud account | Turn **Sync with DriveCompanion** off, or clear the Server URL |
| Your own MQTT broker (Home Assistant) | Car data, position, app version | Only after you enter a broker. Every 10 seconds by default | Remove the broker, or turn the integration off |
| A Better Routeplanner (`api.iternio.com`) | Battery level, power, speed, and position if you allow it | Only after you enter your ABRP token | Turn the integration off. Position has its own switch |
| OpenStreetMap (`tile.openstreetmap.org`) | Requests for map pictures. A request names the map squares, so the map server can see which area your trips cover. It gets no car data | When a trip map is shown, while driving (at most once a minute) and at the end of a trip. Pictures are kept on the car and not asked for again | There is no switch for this yet |
| OpenStreetMap toll and speed limit data (Overpass servers: `overpass.openstreetmap.fr`, `overpass-api.de`, `overpass.private.coffee`, `overpass.kumi.systems`, `maps.mail.ru`) | A request for the toll places of a wide area (about 55 km across), and a second one for the speed limits of its main roads. The server can see which areas the car drives in, not the route. It gets no car data | Only while **Detect tolls via OpenStreetMap** is on (Config > Integrations > OpenStreetMap). An area is asked for once, then kept on the car for 30 days. The speed limits are asked for only in Park. The next server in the list is used only when one does not answer | Turn **Detect tolls via OpenStreetMap** off (it is off by default) |
| GitHub (`github.com`) | A request for the newest version | About once a day, and when you tap update | Set your own update address in Config > System |
| LRCLIB (`lrclib.net`) | The song, artist and album names, and the song's length, to find its lyrics. It gets no car data | Once for each new song, only while **Lyrics search** is on (Config > Integrations > Music). Lyrics found are kept on the car | Turn **Lyrics search** off (it is off by default) |
| A link you paste for a lock sound | One download of that file | Only when you tap Download | Do not use it |
| GitHub (`api.github.com`, `raw.githubusercontent.com`) | A check for the newest car app translation text, and a download when it changed. It gets no car data | When you tap Install in **Car app translations**, and at each car start while it is on | Remove it in **Car app translations** |

### Phone access

The car can show a page to your phone (backups, clips, trip files). It is off
by default and then runs only while its QR code is on the car's screen. It
answers only in Park, only to addresses on the local network, and only to a
phone that scanned the QR code. In **Auto** mode it also runs while the car
is on your home Wi-Fi, but not while **Sync with DriveCompanion** is on.

## Commands from Home Assistant

**Accept commands from Home Assistant** (Config > Integrations > Home
Assistant) is on by default. When it is off, the app does not listen to any
command topic. When it is on, your broker can:

- set the charge current limit and start or stop charging;
- set the cabin ambient light;
- turn parking mode on or off and set its timer;
- move the climate ruler;
- start an app update;
- open ADB for a limited time, and only while the car is on your home Wi-Fi.

Anyone who can publish to your broker can send these. Protect the broker.

## ADB

On this head unit, network ADB is a root shell for anyone on the same
network. Drive Assist needs it to install itself, and ModeHelper controls it:

- It opens for 5 minutes after the head unit boots.
- It stays open while the car is on the network named in **Privileged Wi-Fi
  (SSID)** (Config > System). That name is `car` until you change it, so set
  it to your own network.
- The ADB switch in Config > System opens it for 15 minutes.
- The CAN reader and the gesture reader open it for a few seconds when they
  have to start, then close it again.
- **Keep ADB always on** is off by default. It exists for other apps that need
  ADB. While it is on, ADB never closes.

Read the [root ADB safety notice](ADB-ROOT-SAFETY.md) before you enable ADB.

## The Bluetooth PIN change

Pairing an OBD2 dongle can need a different Bluetooth PIN
(`bt-pin-fix/apply-pin-1234.sh`). It is optional and the installer never runs
it. It mounts a changed copy of a system file over the original; nothing in
`/system` changes, and a reboot removes it. An uninstall does not. Put it back
with `bt-pin-fix/revert-pin-0000.sh` as soon as the dongle is paired. The [ABRP guide](ABRP-GUIDE.md) has the steps.

ModeHelper's `BT_PAIR` command (sent over ADB only) does the same mount for
one pairing, when it is given a PIN other than `0000`: only in Park, and it
takes the mount off after the pairing, at most 60 s later.

## More

- [Root ADB safety notice](ADB-ROOT-SAFETY.md)
- [Security architecture](SECURITY-SAFETY.md)
- [Home Assistant and MQTT](MQTT-GUIDE.md)
- [A Better Routeplanner](ABRP-GUIDE.md)
- [Unlocking ADB on the head unit](GUIA-ADB-IHU629G.md)
