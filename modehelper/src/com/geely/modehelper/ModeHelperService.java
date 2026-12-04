package com.geely.modehelper;

import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.wifi.SupplicantState;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;

// System helper (uid system), no UI. Runs continuously, watching drive mode and
// WiFi state. Polls at 4-second intervals to:
// 1) Restore saved drive/regen mode in Park after each start (ModeRestore)
// 2) Keep WiFi on when charging/connected (to maintain telemetry/HA/adb)
// The preferred mode defaults are received from drivemem via SET_MODE broadcast.
public class ModeHelperService extends Service {
    static final String TAG = "ModeHelper";
    static final String SET_MODE = "com.geely.modehelper.SET_MODE";
    public static final String ACTION_DASHCAM = "com.geely.modehelper.svc.DASHCAM";
    // The head unit's own "car is going off" broadcast (vendor, not AOSP).
    static final String ACTION_SHUTDOWN_HU = "android.intent.action.ACTION_SHUTDOWN_HU";
    public static final String ACTION_PARKED_MONITORING = "com.geely.modehelper.svc.PARKED_MONITORING";
    public static final String ACTION_BT_PAIR = "com.geely.modehelper.svc.BT_PAIR";
    private boolean btRxRegistered = false;
    private final CarMode car = new CarMode();
    // Off unless asked. Recording is not something to start behind somebody's
    // back, and it is not free: ~6 Mbit/s of disk for as long as it runs.
    private DashRecorder dash;
    private volatile boolean running = false;
    private Thread poll;
    private BroadcastReceiver rx;
    private android.database.ContentObserver lockSoundWatch;
    private volatile int lastGear = -999;   // read by BT_PAIR on the main thread
    private long lastLog = 0;
    private final ParkedMonitorPolicy parkedMonitorPolicy = new ParkedMonitorPolicy();
    // Separate 30 s Park settle tracker (independent of parked_monitoring switch),
    // used to pause EVS/encoder in Events mode while parked with Park monitoring off.
    private final ParkedMonitorPolicy parkSettlePolicy = new ParkedMonitorPolicy();
    private volatile boolean parkSettled = false;
    private volatile boolean manualRequested = false;
    private volatile boolean dashWakeNow = false;
    // Saved settings are written only until this time (SystemClock.elapsedRealtime);
    // opened at service start and on every wake. See RestorePolicy.
    private static final long BEAT_WRITE_GAP_MS = 15_000L;
    private long lastBeatWriteMs = 0;
    private volatile long restoreUntil = android.os.SystemClock.elapsedRealtime() + RestorePolicy.WINDOW_MS;
    // When the last window opened, to log how long after a wake the car
    // changes AVAS on its own: the data that says whether WINDOW_MS is enough.
    private volatile long windowOpenedMs = android.os.SystemClock.elapsedRealtime();
    // A tap in Drive Assist's AEB/AVAS switch: write it once, now, whatever the window.
    private volatile boolean applyAebNow = false, applyAvasNow = false;
    // Drive Assist's home-screen AVAS button. Drive Assist cannot read AVAS
    // itself (CAR_CONTROL_AUDIO_VOLUME is a system permission), so the flip
    // is decided here and the state is reported back (AVAS_STATE).
    private volatile boolean toggleAvasNow = false, reportAvasNow = false;
    private Integer lastAvasReported = null;
    // Wakes the poll loop early for a tap, instead of waiting out the 4 s sleep.
    private final Object tickLock = new Object();
    static final String AVAS_STATE = "com.geely.drivemem.AVAS_STATE";
    // Deep-sleep time at the last tick (elapsedRealtime - uptimeMillis), for the
    // wake fallback when SUSPEND_EXIT is never delivered (review #3).
    private long lastSleepMs = sleepMs();

    private static long sleepMs() {
        return android.os.SystemClock.elapsedRealtime() - android.os.SystemClock.uptimeMillis();
    }

    // Drive mode and regen: remembered from the car and restored after each
    // start until they match, the driver picks another, or time runs out, and
    // only in Park (ModeRestore, issues #130, #201).
    private final ModeRestore driveRestore = new ModeRestore(), regenRestore = new ModeRestore();
    // Last RestorePolicy.VEHICLE_STATE_PROP reading, for its on/off edges.
    private Integer lastVehicleState;
    // ModeRestore is the poll thread's only. Power/shutdown/SET_MODE threads
    // signal arm/cancel/manual/hold state under tickLock; enforceModes() applies it.
    private boolean armModesNow = true;
    private boolean cancelModesNow = false;
    private boolean manualDriveSet = false, manualRegenSet = false;
    // Temporary boosts (TurboMode / Strong-regen toggle) pause learning so a
    // momentary Sport or High-regen burst does not overwrite the remembered mode.
    private static final long MAX_DRIVE_HOLD_MS = 180_000L;
    private long driveHoldUntil = 0L;
    private boolean regenHeld = false;
    private boolean regenHoldSawHigh = false;
    private long regenHoldSince = 0L;

    // The cluster's day/night after each start (ClusterDayNight).
    private final ClusterDayNight cluster = new ClusterDayNight();
    /** Drive Assist's car-events.log takes these lines (its HelperEvents). */
    static final String CAR_EVENT = "com.geely.drivemem.CAR_EVENT";
    private android.app.PendingIntent eventProof;

    private void openRestoreWindow(String why) {
        long now = android.os.SystemClock.elapsedRealtime();
        synchronized (cluster) { cluster.start(now); }
        windowOpenedMs = now;
        restoreUntil = now + RestorePolicy.WINDOW_MS;
        synchronized (tickLock) {
            cancelModesNow = false;
            armModesNow = true;
        }
        Log.i(TAG, "restore window open (" + why + ", " + RestorePolicy.WINDOW_MS / 1000 + " s)");
    }

    private void closeRestore(String why) {
        restoreUntil = 0L;
        synchronized (cluster) { cluster.cancel(); }
        synchronized (tickLock) {
            armModesNow = false;
            cancelModesNow = true;
            driveHoldUntil = 0L;
            regenHeld = false;
            regenHoldSawHigh = false;
        }
        Log.i(TAG, "modes: " + why + ", restore stopped");
    }

    // The cluster's day/night after a start: the head unit's mode, sent at
    // ClusterDayNight.SEND_AT_MS and logged. Not while the car is off (a
    // door opened): the car-on edge starts it again.
    private void syncCluster() {
        if (RestorePolicy.knownOff(lastVehicleState) || !car.isReady()) return;
        long now = android.os.SystemClock.elapsedRealtime();
        String line;
        synchronized (cluster) {
            if (!cluster.due(now)) return;
            cluster.sent();
            Integer mode = ClusterDayNight.modeFor(uiMode());
            boolean wrote = mode != null && car.writeIntProp(ClusterDayNight.PROP, 0, mode);
            line = cluster.line(mode, wrote, now);
        }
        carEvent(line);
    }

    private int uiMode() {
        try { return getResources().getConfiguration().uiMode; } catch (Throwable t) { return 0; }
    }

    // One line for Drive Assist's car-events.log, and logcat. The
    // PendingIntent proves the sender, as BrakeSignal does the other way.
    private void carEvent(String line) {
        Log.i(TAG, line);
        try {
            sendBroadcast(new Intent(CAR_EVENT).setPackage(CanReader.DRIVEMEM)
                .putExtra("line", line).putExtra(BrakeSignal.EXTRA_FROM, eventProof()));
        } catch (Throwable t) { Log.w(TAG, "car event: " + t); }
    }

    /** Drive Assist's CameraLight takes the cameras' light level here. */
    static final String CAR_LIGHT = "com.geely.drivemem.CAR_LIGHT";
    /** SET_MODE extra: "Sun and cameras" is picked, light levels are wanted. */
    static final String EXTRA_NIGHT_CAMERA = "night_camera";
    /** SET_MODE extra: the brightness gesture, +1 brighter or -1 dimmer. */
    static final String EXTRA_BRIGHTNESS_STEP = "screen_brightness_step";
    /** Saved, so a helper that starts again reads the light at once and
     * does not wait for Drive Assist's next message (up to 10 minutes). */
    static final String PREF_LIGHT_WANTED = "light_wanted";
    private volatile boolean lightWanted;

    // One light level (LightMeter, 0..255) for Drive Assist, with the same
    // proof of the sender as a car event. Decoder thread.
    private void carLight(int level) {
        try {
            sendBroadcast(new Intent(CAR_LIGHT).setPackage(CanReader.DRIVEMEM)
                .putExtra("level", level).putExtra(BrakeSignal.EXTRA_FROM, eventProof()));
        } catch (Throwable t) { Log.w(TAG, "car light: " + t); }
    }

    // The recorder may not exist yet, or be a new one after a restart.
    private void syncLightWatch() {
        DashRecorder d = dash;
        if (d != null) d.setLightWatch(lightWanted ? this::carLight : null);
    }

    private synchronized android.app.PendingIntent eventProof() {
        if (eventProof == null) {
            eventProof = android.app.PendingIntent.getBroadcast(this, 7,
                new Intent(CAR_EVENT + ".FROM").setPackage(getPackageName()),
                android.app.PendingIntent.FLAG_IMMUTABLE);
        }
        return eventProof;
    }

    // The car's on/off signal (#130, #201). The screen can wake long before
    // the driver presses the brake, or the car can switch off and back on
    // without suspending; re-opening the restore window here covers drive
    // mode, regen, AEB and AVAS alike.
    private void watchVehicleState() {
        Integer vs = car.readIntProp(RestorePolicy.VEHICLE_STATE_PROP, 0);
        if (vs == null) return;
        if (!vs.equals(lastVehicleState)) Log.i(TAG, "vehicle state " + lastVehicleState + " -> " + vs);
        if (RestorePolicy.turnedOn(lastVehicleState, vs)) {
            openRestoreWindow("car on");
        } else if (RestorePolicy.turnedOff(lastVehicleState, vs)) {
            closeRestore("car off");
        }
        lastVehicleState = vs;
    }

    // Last screen state, for its off-to-on edge (RestorePolicy.screenTurnedOn).
    private Boolean lastScreenOn;

    private void watchScreen() {
        boolean on;
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null) return;
            on = pm.isInteractive();
        } catch (Throwable t) { return; }
        if (RestorePolicy.screenTurnedOn(lastScreenOn, on)) {
            openRestoreWindow("screen on");
        }
        lastScreenOn = on;
    }

    private boolean lightLoaded;

    @Override public int onStartCommand(Intent i, int flags, int startId) {
        startAsForeground();
        if (!lightLoaded) {
            lightLoaded = true;
            try {
                lightWanted = getSharedPreferences("modehelper", MODE_PRIVATE).getBoolean(PREF_LIGHT_WANTED, false)
                    && cameras() == CarCaps.Cameras.YES;
                syncLightWatch();
            } catch (Throwable t) { Log.w(TAG, "light wanted: " + t); }
        }
        if (i != null && ACTION_DASHCAM.equals(i.getAction())) {
            int on = i.getIntExtra("on", -1);
            String mode = RecordPolicy.modeFromBroadcast(i.getStringExtra("mode"), on);
            // Persisted BEFORE acting, so superviseDash() never sees an
            // owner's stop as a recorder that died on its own.
            if (mode != null) {
                getSharedPreferences("modehelper", MODE_PRIVATE).edit()
                    .putString("dashcam_mode", mode)
                    .putBoolean("dashcam_on", !RecordPolicy.MODE_OFF.equals(mode))
                    .commit();
            } else {
                mode = dashcamMode();
            }
            boolean wantOn = !RecordPolicy.MODE_OFF.equals(mode);
            CarCaps.Cameras cam = wantOn ? cameras() : CarCaps.Cameras.YES;
            if (cam != CarCaps.Cameras.YES) {
                // No 360 cameras, no dashcam (CarCaps). The wish above is kept:
                // if the car's row was only not read yet, maybeAutoStart()
                // starts the recorder when it is.
                Log.i(TAG, "dashcam: not started, 360 cameras " + cam);
            } else {
                // Never block the system-uid main thread with stopAndWait(5_000):
                // wake the poll loop so superviseDash() applies the mode off-thread.
                dashAutoStarted = true;
                if (RecordPolicy.MODE_OFF.equals(mode)) manualRequested = false;
                dashWakeNow = true;
                synchronized (tickLock) { tickLock.notifyAll(); }
                Log.i(TAG, "dashcam: mode queued -> " + mode);
            }
        }
        if (i != null && ACTION_PARKED_MONITORING.equals(i.getAction())) {
            boolean enabled = i.getIntExtra("on", 0) == 1;
            getSharedPreferences("modehelper", MODE_PRIVATE).edit()
                .putBoolean("parked_monitoring", enabled).apply();
            Log.i(TAG, "parked runtime: enabled=" + enabled);
        }
        if (ACTION_BT_PAIR.equals(i != null ? i.getAction() : null)) {
            ensureBtListener();
            final String addr = i.getStringExtra("addr"), pin = i.getStringExtra("pin");
            if (addr != null && BtPinPolicy.needsMount(pin)) {
                // A PIN other than 0000 needs the PIN file mount, and that
                // restarts Bluetooth: only in Park.
                if (lastGear != CarMode.GEAR_PARK) Log.w(TAG, "btpair: not in Park (gear " + lastGear + "), not pairing");
                else BtPinPair.start(getApplicationContext(), addr, pin, () -> pairByAddress(addr, pin));
            } else {
                pairByAddress(addr, pin);
            }
        }
        if (rx == null) {
            rx = new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent it) {
                    if (SET_MODE.equals(it.getAction())) {
                        // Each preference is independent and optional — drivemem may
                        // send drive/regen together (its existing "Save" action) and
                        // aeb/avas from a different screen entirely, on its own. Only
                        // touch what's actually present, so one doesn't clobber another.
                        SharedPreferences.Editor e = getSharedPreferences("modehelper", MODE_PRIVATE).edit();
                        StringBuilder log = new StringBuilder("default from drivemem:");
                        boolean setDrive = false, setRegen = false;
                        if (it.hasExtra("drive")) {
                            int d = it.getIntExtra("drive", CarMode.DRIVE_ECO);
                            if (CarMode.validDrive(d)) {
                                e.putInt("drive", d); setDrive = true; log.append(" drive=").append(d);
                            }
                        }
                        if (it.hasExtra("regen")) {
                            int r = it.getIntExtra("regen", CarMode.REGEN_MID);
                            if (CarMode.validRegen(r)) {
                                e.putInt("regen", r); setRegen = true; log.append(" regen=").append(r);
                            }
                        }
                        if (it.hasExtra("aeb")) {
                            boolean aeb = it.getBooleanExtra("aeb", true);
                            e.putBoolean("aeb", aeb); log.append(" aeb=").append(aeb);
                        }
                        if (it.hasExtra("avas")) {
                            int avas = it.getIntExtra("avas", 1);
                            e.putInt("avas", avas); log.append(" avas=").append(avas);
                        }
                        if (it.hasExtra("parked_monitoring")) {
                            boolean enabled = it.getBooleanExtra("parked_monitoring", false);
                            e.putBoolean("parked_monitoring", enabled);
                            log.append(" parked_monitoring=").append(enabled);
                        }
                        if (it.hasExtra(CanReader.PREF_ENABLED)) {
                            boolean can = it.getBooleanExtra(CanReader.PREF_ENABLED, false);
                            CanReader.setEnabled(getApplicationContext(), can);
                            log.append(" can_energy=").append(can);
                        }
                        if (it.hasExtra(GestureReader.PREF_ENABLED)) {
                            boolean g = it.getBooleanExtra(GestureReader.PREF_ENABLED, false);
                            GestureReader.setEnabled(getApplicationContext(), g);
                            log.append(" gestures=").append(g);
                        }
                        // The brightness gesture: one step of the car's own
                        // screen brightness setting (a plain app cannot write it).
                        if (it.hasExtra(EXTRA_BRIGHTNESS_STEP)) {
                            try {
                                android.content.ContentResolver cr = getContentResolver();
                                int next = BacklightPolicy.stepSetting(
                                    android.provider.Settings.System.getInt(cr,
                                        android.provider.Settings.System.SCREEN_BRIGHTNESS, -1),
                                    it.getIntExtra(EXTRA_BRIGHTNESS_STEP, 0));
                                if (next >= 0) {
                                    android.provider.Settings.System.putInt(cr,
                                        android.provider.Settings.System.SCREEN_BRIGHTNESS, next);
                                    log.append(" screen_brightness=").append(next);
                                }
                            } catch (Throwable t) { Log.w(TAG, "screen brightness: " + t); }
                        }
                        // "Sun" / "Sun and cameras": the car's two schedule
                        // times, or its own times back (NightSchedule).
                        try {
                            String night = NightSchedule.onSetMode(getApplicationContext(), it);
                            if (night != null) carEvent(night);
                        } catch (Throwable t) { Log.w(TAG, "night schedule: " + t); }
                        // "Sun and cameras": the cameras' light level goes
                        // to Drive Assist while it is picked. Every message
                        // about the schedule says whether it is.
                        if (it.hasExtra(NightSchedule.EXTRA_LIGHT) || it.hasExtra(NightSchedule.EXTRA_CAR)
                                || it.hasExtra(EXTRA_NIGHT_CAMERA)) {
                            // Only on a car that says it has the cameras.
                            lightWanted = it.getBooleanExtra(EXTRA_NIGHT_CAMERA, false)
                                && cameras() == CarCaps.Cameras.YES;
                            e.putBoolean(PREF_LIGHT_WANTED, lightWanted);
                            syncLightWatch();
                        }
                        if (it.hasExtra("dashcam_limit_gb")) {
                            int gb = it.getIntExtra("dashcam_limit_gb", DashRecorder.DEFAULT_BUDGET_GB);
                            e.putInt("dashcam_limit_gb", gb);
                            log.append(" dashcam_limit_gb=").append(gb);
                        }
                        if (it.hasExtra("dashcam_buffer_s")) {
                            int bs = RecordPolicy.normalizeBufferSec(
                                it.getIntExtra("dashcam_buffer_s", RecordPolicy.DEFAULT_BUFFER_S));
                            e.putInt("dashcam_buffer_s", bs);
                            if (dash != null) dash.setBufferSec(bs);
                            log.append(" dashcam_buffer_s=").append(bs);
                        }
                        if (it.hasExtra("dashcam_mode")) {
                            String m = RecordPolicy.modeFromBroadcast(it.getStringExtra("dashcam_mode"), -1);
                            if (m != null) {
                                e.putString("dashcam_mode", m);
                                e.putBoolean("dashcam_on", !RecordPolicy.MODE_OFF.equals(m));
                                log.append(" dashcam_mode=").append(m);
                            }
                        }
                        e.apply();
                        // State signals raised only AFTER apply(), so the poll thread
                        // can never consume them and read the previous value (review #7).
                        synchronized (tickLock) {
                            if (setDrive) {
                                manualDriveSet = true;
                                driveHoldUntil = 0L;
                            }
                            if (setRegen) {
                                manualRegenSet = true;
                                regenHeld = false;
                                regenHoldSawHigh = false;
                            }
                            if (it.hasExtra("drive_hold_ms")) {
                                long ms = it.getLongExtra("drive_hold_ms", 0L);
                                driveHoldUntil = ms > 0L
                                    ? SystemClock.elapsedRealtime() + Math.min(ms, MAX_DRIVE_HOLD_MS)
                                    : 0L;
                                log.append(" drive_hold_ms=").append(ms);
                            }
                            if (it.hasExtra("regen_hold")) {
                                boolean hold = it.getBooleanExtra("regen_hold", false);
                                regenHeld = hold;
                                regenHoldSawHigh = false;
                                if (hold) regenHoldSince = SystemClock.elapsedRealtime();
                                log.append(" regen_hold=").append(hold);
                            }
                        }
                        if (it.getBooleanExtra("apply_now", false)) {
                            if (it.hasExtra("aeb"))  applyAebNow = true;
                            if (it.hasExtra("avas")) applyAvasNow = true;
                            log.append(" apply_now");
                        }
                        if (it.getBooleanExtra("avas_toggle", false)) {
                            toggleAvasNow = true; log.append(" avas_toggle");
                        }
                        if (it.getBooleanExtra("avas_query", false)) {
                            reportAvasNow = true; log.append(" avas_query");
                        }
                        Log.i(TAG, log.toString());
                        synchronized (tickLock) { tickLock.notifyAll(); }
                    }
                }
            };
            registerReceiver(rx, new IntentFilter(SET_MODE));
            // A new pick in the car's own lock sound Settings takes our
            // lock sound off (LockSoundReceiver.settingChanged).
            try {
                lockSoundWatch = new android.database.ContentObserver(new android.os.Handler(android.os.Looper.getMainLooper())) {
                    @Override public void onChange(boolean self) { LockSoundReceiver.settingChanged(ModeHelperService.this); }
                };
                getContentResolver().registerContentObserver(
                    android.provider.Settings.System.getUriFor(LockSoundPolicy.SETTING), false, lockSoundWatch);
            } catch (Throwable t) { Log.w(TAG, "lock sound watch: " + t); }
            // Car going off, earliest first: the head unit's own
            // ACTION_SHUTDOWN_HU (the cameras stop at that moment), then screen
            // off three seconds later, then the suspend. Close the segment at
            // the first of them. Seen on the car 2026-09-26 22:20:20/22:20:23.
            IntentFilter off = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            off.addAction(ACTION_SHUTDOWN_HU);
            registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent it) {
                    String why = ACTION_SHUTDOWN_HU.equals(it.getAction()) ? "head unit shutdown" : "screen off";
                    if (ACTION_SHUTDOWN_HU.equals(it.getAction())) closeRestore(why);
                    manualRequested = false;
                    if (dash != null && dash.isRunning()) {
                        dash.stopManual();
                        dash.closeSegmentNow(why);
                    }
                }
            }, off);
            // The brake pedal for the dashcam subtitle, from Drive Assist's
            // CAN reader: a few messages a minute, and one every 2 s while
            // the pedal is down. See BrakeSignal.
            registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent it) {
                    // Only Drive Assist: see BrakeSignal.
                    String from = null;
                    try {
                        android.app.PendingIntent pi = it.getParcelableExtra(BrakeSignal.EXTRA_FROM);
                        if (pi != null) from = pi.getCreatorPackage();
                    } catch (Throwable ignored) {}
                    if (!BrakeSignal.fromDriveAssist(from)) {
                        Log.w(TAG, "dash brake ignored: not from Drive Assist (" + from + ")");
                        return;
                    }
                    BrakeSignal.SHARED.report(it.getIntExtra(BrakeSignal.EXTRA, -1), SystemClock.elapsedRealtime());
                }
            }, new IntentFilter(BrakeSignal.ACTION));
            // The battery power for the dashcam subtitle, from Drive Assist's
            // hub: when the whole-kW value changes, and every 4 s out of
            // Park. See PowerSignal.
            registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent it) {
                    String from = null;
                    try {
                        android.app.PendingIntent pi = it.getParcelableExtra(BrakeSignal.EXTRA_FROM);
                        if (pi != null) from = pi.getCreatorPackage();
                    } catch (Throwable ignored) {}
                    if (!BrakeSignal.fromDriveAssist(from)) {
                        Log.w(TAG, "dash power ignored: not from Drive Assist (" + from + ")");
                        return;
                    }
                    PowerSignal.SHARED.report(it.getIntExtra(PowerSignal.EXTRA, PowerSignal.UNKNOWN),
                        SystemClock.elapsedRealtime());
                }
            }, new IntentFilter(PowerSignal.ACTION));
            // Authenticated dashcam event & manual long-recording control from Drive Assist.
            registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent it) {
                    String from = null;
                    try {
                        android.app.PendingIntent pi = it.getParcelableExtra(BrakeSignal.EXTRA_FROM);
                        if (pi != null) from = pi.getCreatorPackage();
                    } catch (Throwable ignored) {}
                    if (!BrakeSignal.fromDriveAssist(from)) {
                        Log.w(TAG, "dash event ignored: not from Drive Assist (" + from + ")");
                        return;
                    }
                    handleDashEvent(
                        it.getStringExtra(RecordPolicy.EXTRA_ACTION),
                        it.getStringExtra(RecordPolicy.EXTRA_TAG),
                        it.getStringExtra(RecordPolicy.EXTRA_CUE));
                }
            }, new IntentFilter(RecordPolicy.ACTION_EVENT));
            IntentFilter down = new IntentFilter(Intent.ACTION_SHUTDOWN);
            down.addAction(Intent.ACTION_REBOOT);
            registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent it) {
                    stopForShutdown(String.valueOf(it.getAction()));
                }
            }, down);
            // The car's own day/night message to the cluster: logged, so the
            // log shows whether it came after a start (ClusterDayNight).
            registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent it) {
                    synchronized (cluster) { cluster.themeMessage(android.os.SystemClock.elapsedRealtime()); }
                    carEvent("cluster: theme message from the car, head unit "
                        + ClusterDayNight.name(ClusterDayNight.modeFor(uiMode())));
                }
            }, new IntentFilter(ClusterDayNight.THEME_CHANGED));
            // OEM translations: a crash of a car app we patched takes its copy away.
            try { OemText.watchCrashes(this); } catch (Throwable t) { Log.w(TAG, "oem text watch: " + t); }
            try { CarplayFix.watchCrashes(this); } catch (Throwable t) { Log.w(TAG, "carplay fix watch: " + t); }
            // A BT_PAIR PIN mount left by a helper that died half-way comes off.
            try { BtPinPair.cleanStale(getApplicationContext()); } catch (Throwable t) { Log.w(TAG, "btpair clean: " + t); }
        }
        cleanupInstaller();
        if (!running) { running = true; poll = new Thread(this::pollLoop, "helper-poll"); poll.start(); }
        return START_STICKY;
    }

    // How long a just-launched installer gets before it's treated as a
    // stale leftover instead of still legitimately running. Observed a
    // full run (extract + install two APKs + launch drivemem + delete
    // itself) finish in well under a minute; this is a generous margin,
    // not a tight deadline.
    private static final long INSTALLER_GRACE_MS = 3 * 60_000L;

    /** Cleans up the temporary Drive Assist installer if it was left
     * installed from an old, abandoned run -- but NOT if InstallResultReceiver
     * just launched it as part of the installer-delivery OTA path (see its
     * own comment): this runs on every service start, including the one
     * caused by THIS install replacing modehelper itself, so without the
     * grace window it would race the installer it just launched and kill
     * it mid-flight, before it ever gets to install drivemem. */
    private void cleanupInstaller() {
        try {
            getPackageManager().getPackageInfo("com.geely.installer", 0);
            long launchedMs = getSharedPreferences("modehelper", MODE_PRIVATE)
                .getLong("installer_launched_ms", 0);
            long age = System.currentTimeMillis() - launchedMs;
            if (launchedMs > 0 && age < INSTALLER_GRACE_MS) {
                Log.i(TAG, "cleanupInstaller: com.geely.installer launched " + (age / 1000)
                    + "s ago, still within grace -- leaving it alone");
                return;
            }
            Log.i(TAG, "cleanupInstaller: found leftover com.geely.installer, uninstalling...");
            Installer.uninstall(getApplicationContext(), "com.geely.installer");
        } catch (PackageManager.NameNotFoundException ignored) {
            // Not installed, clean
        } catch (Throwable t) {
            Log.w(TAG, "cleanupInstaller: " + t);
        }
    }

    // Part of the install: the first start of a new version compiles the
    // helper and starts it again at once, before the dashcam or anything
    // else is running, so nothing is cut. See CompiledCode. A few seconds,
    // on the poll thread, once per version.
    private void compileAtStart() {
        try {
            Dexopt.ensureSelf(getApplicationContext());
            restartIfCompiled("at start");
        } catch (Throwable t) { Log.w(TAG, "dexopt at start: " + t); }
    }

    private void restartIfCompiled(String when) {
        if (Installer.busy() || shuttingDown) return;
        if (!Dexopt.restartWanted(getApplicationContext())
                || !Dexopt.markRestarted(getApplicationContext())) return;
        Log.i(TAG, "dexopt: restarting the helper to run its compiled code (" + when + ")");
        stopForShutdown("helper restart");
        android.os.Process.killProcess(android.os.Process.myPid());
    }

    private void pollLoop() {
        compileAtStart();
        // A fresh helper (after a boot or a crash) sends the cluster's mode too.
        synchronized (cluster) { cluster.start(android.os.SystemClock.elapsedRealtime()); }
        while (running) {
            try {
                if (!car.isReady()) car.connect(getApplicationContext());
                Integer g = car.readGear();
                boolean parked = (g != null && g == CarMode.GEAR_PARK);
                // Car app translations wait for Park to restart the car's apps.
                try { OemText.onGear(this, g); } catch (Throwable t) { Log.w(TAG, "oem text gear: " + t); }
                try { CarplayFix.onGear(this, g); } catch (Throwable t) { Log.w(TAG, "carplay fix gear: " + t); }
                maybeAutoStart();
                superviseDash();
                maybeWatchPower();
                updateParkedMonitoring(parked);
                // Home Wi-Fi wakelock follows the car's own Parking Mode schedule.
                WifiGuardReceiver.onParkMode(this, car.isReady() ? car.readIntProp(CarMode.PARK_MODE, 0) : null);
                if (g != null) {
                    if (g != lastGear) Log.i(TAG, "gear " + lastGear + " -> " + g);
                    lastGear = g;
                    // Saved settings are restored only in the window after a wake
                    // (RestorePolicy), and only those whose "Restore at start" switch
                    // is on. Outside it, a change made in the car or another app stays
                    // (issue #12). Drive/regen also need Park; AEB/AVAS do not, so the
                    // car re-arming AVAS just after wake is still beaten.
                    long slept = sleepMs();
                    if (RestorePolicy.sleptBetween(lastSleepMs, slept)) openRestoreWindow("slept");
                    lastSleepMs = slept;
                    watchVehicleState();
                    watchScreen();
                    syncCluster();
                    boolean window = RestorePolicy.inWindow(
                        android.os.SystemClock.elapsedRealtime(), restoreUntil);
                    enforceModes(parked);
                    boolean tapAeb = applyAebNow, tapAvas = applyAvasNow;
                    applyAebNow = false; applyAvasNow = false;
                    enforceAeb(window, tapAeb);
                    enforceAvasParked(window, tapAvas);
                    boolean toggle = toggleAvasNow, report = reportAvasNow || tapAvas;
                    toggleAvasNow = false; reportAvasNow = false;
                    syncAvas(toggle, report);
                }
                // AGGRESSIVE Wi-Fi while parked (~= at home, charging/paused): keep it
                // on, switching it back on if it drops. While driving we do not force
                // it -> let it drop naturally when out of range. (This also fixed the
                // "Wi-Fi never came back".)
                if (parked) ensureWifiOn();
                nudgeWifiScan();
                maybeDexopt();
                CanReader.tick(getApplicationContext());
                GestureReader.tick(getApplicationContext());
            } catch (Throwable t) { Log.w(TAG, "poll: " + t); }
            // Liveness heartbeat — a timestamp in SharedPreferences (survives process
            // death), so BootReceiver's watchdog can tell whether this loop is still
            // actually running instead of just assuming a START_STICKY restart happened.
            // Marked even if the try block above threw, so a stuck car connection
            // doesn't also look like a dead poll loop.
            // Written at most every BEAT_WRITE_GAP_MS, not every 4 s tick: each
            // write rewrites the prefs file on flash (performance review
            // finding 3). The watchdog's limit (STALE_POLL_MS) is 60 s.
            long beatNow = System.currentTimeMillis();
            if (lastBeatWriteMs == 0 || beatNow < lastBeatWriteMs
                    || beatNow - lastBeatWriteMs >= BEAT_WRITE_GAP_MS) {
                getSharedPreferences("modehelper", MODE_PRIVATE).edit()
                    .putLong("beat_poll", beatNow).apply();
                lastBeatWriteMs = beatNow;
            }
            try {
                synchronized (tickLock) {
                    if (!toggleAvasNow && !reportAvasNow && !applyAebNow && !applyAvasNow && !dashWakeNow)
                        tickLock.wait(4000);
                    dashWakeNow = false;
                }
            } catch (InterruptedException e) { break; }
        }
    }

    // A recorder that stopped on its own (EVS not ready at boot, a codec
    // error, a failed segment open) used to stay stopped until the process
    // restarted, and nothing said so. Restart it while recording is wanted,
    // backing off if it keeps failing; RecorderState tells Drive Assist.
    private final RestartBackoff dashBackoff = new RestartBackoff();
    private volatile boolean shuttingDown;

    private String dashcamMode() {
        SharedPreferences p = getSharedPreferences("modehelper", MODE_PRIVATE);
        return RecordPolicy.normalizeMode(p.getString("dashcam_mode", null), p.getBoolean("dashcam_on", true));
    }

    private int dashcamBufferSec() {
        int raw = getSharedPreferences("modehelper", MODE_PRIVATE)
            .getInt("dashcam_buffer_s", RecordPolicy.DEFAULT_BUFFER_S);
        return RecordPolicy.normalizeBufferSec(raw);
    }

    private boolean parkedMonitoringEnabled() {
        return getSharedPreferences("modehelper", MODE_PRIVATE).getBoolean("parked_monitoring", false);
    }

    private synchronized void applyDashcamMode(String mode) {
        if (RecordPolicy.MODE_OFF.equals(mode)) {
            manualRequested = false;
            if (dash != null) {
                dash.setRecordMode(mode);
                dash.stopManual();
            }
            // Off, but "Sun and cameras" needs the cameras: they stay on
            // below and nothing is written.
            if (!lightWanted) {
                if (dash != null) dash.stopAndWait(5_000, "stopped");
                else RecorderState.write(DashRecorder.dir(), "stopped", "", System.currentTimeMillis(), null, mode, 0L);
                Log.i(TAG, "dashcam: mode=off, stopped");
                return;
            }
        }
        boolean shouldRun = RecordPolicy.shouldRunRecorder(mode, manualRequested, parkSettled,
            parkedMonitoringEnabled(), lightWanted);
        if (!shouldRun) {
            if (dash != null) {
                dash.setRecordMode(mode);
                dash.setBufferSec(dashcamBufferSec());
                if (dash.isRunning()) dash.stopAndWait(5_000, "paused_park");
            }
            RecorderState.write(DashRecorder.dir(), "paused_park", "", System.currentTimeMillis(), null, mode, 0L);
            Log.i(TAG, "dashcam: mode=" + mode + " (paused in Park)");
            return;
        }
        if (dash == null) dash = new DashRecorder(getApplicationContext(), car);
        syncLightWatch();
        dash.setRecordMode(mode);
        dash.setBufferSec(dashcamBufferSec());
        dash.setMotionWatch(motionArmed);
        if (!dash.isRunning()) dash.start();
        Log.i(TAG, "dashcam: mode=" + mode + " -> " + (dash.isRunning() ? "RUNNING" : "stopped"));
    }

    private synchronized void handleDashEvent(String action, String tag, String cue) {
        if (RecordPolicy.EV_MANUAL_START.equals(action)) {
            if (cameras() != CarCaps.Cameras.YES) {
                Log.i(TAG, "dashcam: manual start ignored (no 360 cameras)");
                return;
            }
            manualRequested = true;
            if (dash == null) dash = new DashRecorder(getApplicationContext(), car);
            syncLightWatch();
            dash.setRecordMode(dashcamMode());
            dash.setBufferSec(dashcamBufferSec());
            dash.setMotionWatch(false);
            if (!dash.isRunning()) dash.start();
            dash.startManual();
            dashWakeNow = true;
            synchronized (tickLock) { tickLock.notifyAll(); }
        } else if (RecordPolicy.EV_MANUAL_STOP.equals(action)) {
            manualRequested = false;
            if (dash != null) dash.stopManual();
            dashWakeNow = true;
            synchronized (tickLock) { tickLock.notifyAll(); }
        } else if (RecordPolicy.EV_EVENT.equals(action)) {
            if (dash != null && dash.isRunning()) {
                dash.triggerEvent(tag, cue);
            }
        }
    }

    private void superviseDash() {
        if (!dashAutoStarted || shuttingDown) return;
        String mode = dashcamMode();
        boolean manual = manualRequested || (dash != null && dash.isManualActive());
        boolean wantRun = RecordPolicy.shouldRunRecorder(mode, manual, parkSettled,
            parkedMonitoringEnabled(), lightWanted);
        long now = SystemClock.uptimeMillis();
        if (dash != null) {
            dash.setRecordMode(mode);
            dash.setBufferSec(dashcamBufferSec());
        }
        if (!wantRun) {
            if (dash != null && dash.isRunning()) {
                String finalState = RecordPolicy.MODE_EVENTS.equals(mode) ? "paused_park" : "stopped";
                Log.i(TAG, "dashcam: pausing recorder (" + finalState + ")");
                dash.stopAndWait(5_000, finalState);
            } else if (RecordPolicy.MODE_EVENTS.equals(mode)) {
                // Keep beat fresh so Drive Assist knows Events mode is alive & paused in Park.
                RecorderState.write(DashRecorder.dir(), "paused_park", "", System.currentTimeMillis(), null, mode, 0L);
            }
            return;
        }
        if (dash != null && dash.isRunning()) {
            dashBackoff.running(dash.startedUptimeMs(), now);
            return;
        }
        if (cameras() != CarCaps.Cameras.YES) return;
        if (!dashBackoff.due(now)) return;
        Log.w(TAG, "dashcam: recorder not running (mode=" + mode + ") — starting");
        dash = new DashRecorder(getApplicationContext(), car);
        syncLightWatch();
        dash.setRecordMode(mode);
        dash.setBufferSec(dashcamBufferSec());
        dash.setMotionWatch(motionArmed);
        dash.start();
        if (manualRequested) dash.startManual();
    }

    // The car's own power states, once the car connection is up: a suspend
    // is announced here even when the screen was already off. One attempt
    // per process — a refusal will not change on retry.
    private boolean powerWatchTried;

    private void maybeWatchPower() {
        if (powerWatchTried || !car.isReady()) return;
        powerWatchTried = true;
        try {
            boolean ok = PowerWatch.register(car.powerManager(), state -> {
                Log.i(TAG, "power state " + state);
                if (state == PowerWatch.SUSPEND_ENTER) {
                    closeRestore("suspend");
                    manualRequested = false;
                    if (dash != null && dash.isRunning()) {
                        dash.stopManual();
                        dash.closeSegmentNow("suspend");
                    }
                } else if (state == PowerWatch.SHUTDOWN_ENTER) {
                    closeRestore("car shutdown");
                    stopForShutdown("car shutdown");
                } else if (state == PowerWatch.SHUTDOWN_CANCELLED) {
                    shuttingDown = false;
                } else if (state == PowerWatch.SUSPEND_EXIT) {
                    // The car woke: restore saved settings for one window (RestorePolicy).
                    openRestoreWindow("suspend exit");
                }
            });
            Log.i(TAG, "power watch: " + (ok ? "registered" : "no power manager"));
        } catch (Throwable t) { Log.w(TAG, "power watch: " + t); }
    }

    // Once a minute, on its own thread: a compile takes tens of seconds and
    // must not stall the poll loop's heartbeat. See Dexopt.
    private long lastDexoptCheck;
    private volatile boolean dexoptRunning;

    private void maybeDexopt() {
        long now = SystemClock.elapsedRealtime();
        if (dexoptRunning || now - lastDexoptCheck < 60_000) return;
        lastDexoptCheck = now;
        // The start-time restart could not happen (an install was in
        // progress): do it now. It cuts the open clip, which is closed first.
        restartIfCompiled("later");
        dexoptRunning = true;
        new Thread(() -> {
            try { Dexopt.ensure(getApplicationContext()); }
            finally { dexoptRunning = false; }
        }, "dexopt").start();
    }

    // The car's equipment row (CarCaps): the dashcam runs only on a car that
    // reports the 360 cameras, and no AEB setting is written on a car that
    // reports no AEB. Asked until the car answers, at most once every
    // ten seconds, then kept, because the factory fixed it. The answer goes to
    // car.caps beside the dashcam folder, where Drive Assist reads it.
    private CarCaps caps;
    private boolean capsTried;
    private long capsReadAt;

    private synchronized CarCaps caps() {
        long now = SystemClock.elapsedRealtime();
        if (caps == null && (!capsTried || now - capsReadAt >= 10_000)) {
            capsReadAt = now;
            caps = CarCaps.of(car.readBytesProp(CarCaps.PROP, 0), systemProperty(CarCaps.SYS_PROP));
            File dir = DashRecorder.dir().getParentFile();
            // "unknown" never replaces an answer an earlier run wrote down.
            if (caps != null || (!capsTried && !new File(dir, CarCaps.FILE).exists())) CarCaps.write(dir, caps);
            if (caps != null || !capsTried) {
                Log.i(TAG, "car equipment: " + CarCaps.body(caps).trim().replace('\n', ' '));
            }
            capsTried = true;
        }
        return caps;
    }

    private CarCaps.Cameras cameras() { return CarCaps.cameras(caps()); }

    // android.os.SystemProperties is a hidden class; null when it cannot be read.
    private static String systemProperty(String key) {
        try {
            return (String) Class.forName("android.os.SystemProperties")
                .getMethod("get", String.class).invoke(null, key);
        } catch (Throwable t) { return null; }
    }

    /** Dashcam auto-start flag: records from boot until shutdown, UNLESS the
     * owner has explicitly turned it off (ACTION_DASHCAM persists that choice
     * to "dashcam_on" — see its own comment). Checked once on first poll tick
     * when car is ready; thereafter controlled only by user action. Default
     * true keeps existing installs recording as before an explicit choice is
     * ever made. */
    private boolean dashAutoStarted = false;
    private boolean dashStartHeld;

    private void maybeAutoStart() {
        if (dashAutoStarted || !car.isReady()) return;
        CarCaps.Cameras cam = cameras();
        if (cam == CarCaps.Cameras.UNKNOWN) return;   // asked again on a later tick
        // Started while the car is off with the screen off (helper update or
        // crash at night): wait for the car or the screen. See StayAwakePolicy.
        boolean screenOn = true;
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) screenOn = pm.isInteractive();
        } catch (Throwable ignored) {}
        if (StayAwakePolicy.holdDashStart(car.readIntProp(RestorePolicy.VEHICLE_STATE_PROP, 0), screenOn)) {
            if (!dashStartHeld) Log.i(TAG, "dashcam: car off and screen off, start held");
            dashStartHeld = true;
            return;   // asked again on a later tick
        }
        dashStartHeld = false;
        dashAutoStarted = true;
        if (cam == CarCaps.Cameras.NO) { Log.i(TAG, "dashcam: this car reports no 360 cameras, not starting"); return; }
        String mode = dashcamMode();
        if (RecordPolicy.MODE_OFF.equals(mode) && !lightWanted) {
            Log.i(TAG, "dashcam: system up — recording turned off, not starting");
            RecorderState.write(DashRecorder.dir(), "stopped", "", System.currentTimeMillis(), null, mode, 0L);
            return;
        }
        Log.i(TAG, "dashcam: system up — applying mode=" + mode);
        applyDashcamMode(mode);
    }

    // Parked motion watch (the "Park monitoring" switch): on after thirty
    // uninterrupted seconds in Park, off the moment Park is left. The work is
    // DashRecorder's (KeyframeMotion, from its own key frames); nothing here
    // opens a camera.
    private boolean motionArmed;

    private void updateParkedMonitoring(boolean parked) {
        long now = SystemClock.elapsedRealtime();
        boolean readyParked = parked && car.isReady();
        parkSettled = parkSettlePolicy.update(now, readyParked) == ParkedMonitorPolicy.State.ARMED;
        boolean enabled = parkedMonitoringEnabled();
        ParkedMonitorPolicy.State state = parkedMonitorPolicy.update(now, enabled && readyParked);
        boolean armed = state == ParkedMonitorPolicy.State.ARMED;
        if (armed != motionArmed) {
            motionArmed = armed;
            Log.i(TAG, "parked motion: " + (armed ? "armed" : "disarmed " + state));
        }
        if (dash != null) dash.setMotionWatch(armed);
    }

    // Stop on the way down, so the last segment gets its index and its
    // thumbnail now rather than from the repair pass later. ACTION_SHUTDOWN is
    // a protected broadcast; this app is uid system, so it receives it.
    //
    // A suspend is not a shutdown: the head-unit-shutdown, screen-off and
    // power-state hooks close the open segment before it (closeSegmentNow).
    // `adb reboot` and a power cut send nothing at all; they leave an
    // unclosed .mp4.tmp, playable up to its last one-second fragment, which
    // SegmentFiles.repair finishes.
    private void stopForShutdown(String why) {
        shuttingDown = true;
        manualRequested = false;
        if (dash != null && dash.isRunning()) {
            Log.i(TAG, "dashcam: " + why + " — closing the segment");
            dash.stopManual();
            dash.stopAndWait(5_000, "stopped");
        }
    }

    // Drive mode and regen memory (issues #130, #201): restores the last
    // remembered choice in Park after start, and learns steady changes made
    // anywhere in the car once the car is on (excluding temporary Turbo and
    // Strong-regen toggle boosts).
    private void enforceModes(boolean parked) {
        SharedPreferences p = getSharedPreferences("modehelper", MODE_PRIVATE);
        long now = android.os.SystemClock.elapsedRealtime();
        boolean doCancel, doArm, doManualDrive, doManualRegen;
        long dHoldUntil;
        boolean rHeld, rSawHigh;
        long rHoldSince;
        synchronized (tickLock) {
            doCancel = cancelModesNow; cancelModesNow = false;
            doArm = armModesNow; armModesNow = false;
            doManualDrive = manualDriveSet; manualDriveSet = false;
            doManualRegen = manualRegenSet; manualRegenSet = false;
            dHoldUntil = driveHoldUntil;
            rHeld = regenHeld;
            rSawHigh = regenHoldSawHigh;
            rHoldSince = regenHoldSince;
        }
        if (doCancel) {
            driveRestore.cancel();
            regenRestore.cancel();
        }
        if (doArm) {
            driveRestore.arm(now);
            regenRestore.arm(now);
        }
        if (doManualDrive) driveRestore.onManualSave();
        if (doManualRegen) regenRestore.onManualSave();
        // Car off: nothing to write or learn. The car-on edge re-arms restore.
        if (RestorePolicy.knownOff(lastVehicleState)) return;

        Integer cdRaw = car.readDrive();
        Integer cd = CarMode.validDrive(cdRaw) ? cdRaw : null;
        Integer savedDrive = p.contains("drive") ? p.getInt("drive", 0) : null;
        if (!CarMode.validDrive(savedDrive)) savedDrive = null;
        boolean dHeld = dHoldUntil > now;
        ModeRestore.Action da = driveRestore.observe(cd, savedDrive, parked, dHeld, now);
        if (da.write != null) car.writeDrive(da.write);
        if (da.learn != null) p.edit().putInt("drive", da.learn).apply();
        String dNote = driveRestore.takeNote();
        if (dNote != null) Log.i(TAG, "modo: drive " + dNote + " (car " + cd + ", saved " + savedDrive + ")");

        Integer crRaw = car.readRegen();
        Integer cr = CarMode.validRegen(crRaw) ? crRaw : null;
        // Strong-regen toggle holds only while the car is in High; if the driver
        // picks another level in the car's own screen (or the write never took),
        // release the hold automatically so the new level is learned.
        if (rHeld && cr != null) {
            if (cr == CarMode.REGEN_HIGH) {
                if (!rSawHigh) synchronized (tickLock) { if (regenHeld) regenHoldSawHigh = true; }
            } else if (rSawHigh || now - rHoldSince >= ModeRestore.SETTLE_MS) {
                synchronized (tickLock) {
                    if (regenHeld && regenHoldSince == rHoldSince) {
                        regenHeld = false;
                        regenHoldSawHigh = false;
                    }
                }
                rHeld = false;
                Log.i(TAG, "modo: regen boost ended (car " + cr + ")");
            }
        }
        Integer savedRegen = p.contains("regen") ? p.getInt("regen", 0) : null;
        if (!CarMode.validRegen(savedRegen)) savedRegen = null;
        ModeRestore.Action ra = regenRestore.observe(cr, savedRegen, parked, rHeld, now);
        if (ra.write != null) car.writeRegen(ra.write);
        if (ra.learn != null) p.edit().putInt("regen", ra.learn).apply();
        String rNote = regenRestore.takeNote();
        if (rNote != null) Log.i(TAG, "modo: regen " + rNote + " (car " + cr + ", saved " + savedRegen + ")");
    }

    // Explicit Drive Assist override for AEB (not Park-gated, never learned
    // from OEM). Written in the post-start window (wake, car-on, screen-on) or
    // on a user tap. No preference yet (no "aeb" extra ever sent) means "don't
    // touch it", not "force it on".
    private void enforceAeb(boolean window, boolean tap) {
        SharedPreferences p = getSharedPreferences("modehelper", MODE_PRIVATE);
        if (!RestorePolicy.shouldWrite(p.contains("aeb"), window, tap)) return;
        if (!RestorePolicy.canRestoreNow(lastVehicleState, tap)) return;
        if (CarCaps.lacksAeb(caps())) return;   // the car says it has no AEB: nothing to set
        boolean want = p.getBoolean("aeb", true);
        Boolean have = car.readBoolProp(CarMode.AEB_PROP, CarMode.AEB_AREA);
        if (have != null && have != want) {
            car.writeBoolProp(CarMode.AEB_PROP, CarMode.AEB_AREA, want);
            Log.i(TAG, "modo: aeb " + have + " -> " + want);
        }
    }

    // Explicit Drive Assist override for AVAS mute. 0 = muted, >=1 = active
    // sound type (see plan/archive/implemented/AVAS-MUTE-ROADMAP.md). Same "no preference yet, don't
    // touch it" rule as enforceAeb().
    //
    // The car re-arms AVAS on wake/power-on, so the saved choice is held for
    // the post-start window (opened on SUSPEND_EXIT, car-on, and screen-on).
    // After the window a change made in the car stays (issue #12). Nothing is
    // learned back from OEM Settings. See AvasPolicy, RestorePolicy.
    private void enforceAvasParked(boolean window, boolean tap) {
        SharedPreferences p = getSharedPreferences("modehelper", MODE_PRIVATE);
        if (!RestorePolicy.shouldWrite(p.contains("avas"), window, tap)) return;
        if (!RestorePolicy.canRestoreNow(lastVehicleState, tap)) return;
        Object cur = car.audioCall("getAVASMode");
        if (!(cur instanceof Integer)) return;
        int want = p.getInt("avas", 1);
        int target = want == 0 ? 0 : Math.max(1, p.getInt("avas_type", want));
        Integer write = AvasPolicy.toWrite((Integer) cur, target);
        if (write != null) {
            car.audioCall("setAVASMode", write);
            Log.i(TAG, "modo: avas " + cur + " -> " + write);
        }
    }

    // Home-screen AVAS button and its display. A toggle flips what the car
    // has now and saves it as the AVAS choice ("avas"), the same as Config's
    // switch, so "Restore at start" keeps it. Every tick the car's mode is
    // read once and sent to Drive Assist when it changed (the car re-arms
    // AVAS on its own), or when Drive Assist asked.
    private void syncAvas(boolean toggle, boolean report) {
        Object cur = car.audioCall("getAVASMode");
        if (!(cur instanceof Integer)) return;
        int mode = (Integer) cur;
        SharedPreferences p = getSharedPreferences("modehelper", MODE_PRIVATE);
        if (AvasPolicy.learnsType(mode, p.getInt("avas", 1)) && p.getInt("avas_type", 0) != mode)
            p.edit().putInt("avas_type", mode).apply();
        if (toggle) {
            int write = AvasPolicy.toggled(mode, p.getInt("avas_type", 1));
            p.edit().putInt("avas", write).apply();
            car.audioCall("setAVASMode", write);
            Log.i(TAG, "modo: avas toggle " + mode + " -> " + write);
            Object after = car.audioCall("getAVASMode");
            if (after instanceof Integer) mode = (Integer) after;
            report = true;
        }
        if (lastAvasReported != null && lastAvasReported != mode && !toggle) {
            // Every change but our toggle (that one logs itself): the car,
            // its screen, another app, or our own restore ("modo: avas" just
            // above it). The time since the wake says if WINDOW_MS covers
            // the car's own wake default.
            Log.i(TAG, "avas: car now " + mode + " (was " + lastAvasReported + ")"
                + ", " + (android.os.SystemClock.elapsedRealtime() - windowOpenedMs) / 1000 + " s after wake");
        }
        if (report || lastAvasReported == null || lastAvasReported != mode) {
            lastAvasReported = mode;
            Intent i = new Intent(AVAS_STATE).setPackage(CanReader.DRIVEMEM).putExtra("mode", mode);
            try { sendBroadcast(i); } catch (Throwable ignored) {}
        }
    }

    // Command-line pairing: `adb shell am broadcast -a com.geely.modehelper.BT_PAIR
    // --es addr AA:BB:CC:DD:EE:FF -n com.geely.modehelper/.BtPairReceiver`.
    // Exists because the car's own Bluetooth screen was found to silently hide a
    // device the radio itself already discovered (via btsnoop HCI log, not
    // assumed) - this goes straight to BluetoothDevice.createBond(), skipping
    // that screen entirely. Being uid system means BLUETOOTH_PRIVILEGED answers
    // the pairing prompt programmatically instead of needing a tap.
    private void pairByAddress(String addr, String pin) {
        if (addr == null) { Log.w(TAG, "btpair: no address"); return; }
        try {
            BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
            if (ad == null) { Log.w(TAG, "btpair: no adapter"); return; }
            BluetoothDevice dev = ad.getRemoteDevice(addr);
            Log.i(TAG, "btpair: " + addr + " current bond state = " + bondName(dev.getBondState()));
            if (pin != null) pendingPin = pin.getBytes();
            boolean started = dev.createBond();
            Log.i(TAG, "btpair: createBond(" + addr + ") = " + started);
            // Race against the framework's own auto-guessed PIN (observed via
            // btsnoop: it silently tries "0000" before ever asking us or the
            // user, and this device rejects it). Calling setPin() right away,
            // before the native PIN_REQUEST event even arrives, is the only
            // shot at winning that race through public API.
            if (pin != null) {
                boolean setOk = dev.setPin(pin.getBytes());
                Log.i(TAG, "btpair: speculative setPin(" + pin + ") = " + setOk);
            }
        } catch (Throwable t) { Log.w(TAG, "btpair: " + t); }
    }

    private volatile byte[] pendingPin = null;

    private void ensureBtListener() {
        if (btRxRegistered) return;
        btRxRegistered = true;
        IntentFilter f = new IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        f.addAction(BluetoothDevice.ACTION_PAIRING_REQUEST);
        registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent it) {
                BluetoothDevice dev = it.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                String addr = dev != null ? dev.getAddress() : "?";
                if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(it.getAction())) {
                    int state = it.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1);
                    int prev = it.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, -1);
                    // EXTRA_REASON is @hide but the string key is stable across AOSP -
                    // read it directly rather than reflecting into the hidden field.
                    int reason = it.getIntExtra("android.bluetooth.device.extra.REASON", -1);
                    Log.i(TAG, "btpair: " + addr + " bond " + bondName(prev) + " -> " + bondName(state)
                        + (state == BluetoothDevice.BOND_NONE ? " reason=" + reason : ""));
                } else if (BluetoothDevice.ACTION_PAIRING_REQUEST.equals(it.getAction())) {
                    int variant = it.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, -1);
                    Log.i(TAG, "btpair: " + addr + " pairing request, variant=" + variant);
                    try {
                        if (variant == BluetoothDevice.PAIRING_VARIANT_PIN) {
                            byte[] p = pendingPin != null ? pendingPin : "1234".getBytes();
                            boolean ok = dev.setPin(p);
                            Log.i(TAG, "btpair: setPin(" + new String(p) + ") = " + ok);
                        } else {
                            boolean ok = dev.setPairingConfirmation(true);
                            Log.i(TAG, "btpair: setPairingConfirmation(true) = " + ok);
                        }
                    } catch (Throwable t) { Log.w(TAG, "btpair: pairing response: " + t); }
                }
            }
        }, f);
    }

    private static String bondName(int state) {
        switch (state) {
            case BluetoothDevice.BOND_NONE: return "NONE";
            case BluetoothDevice.BOND_BONDING: return "BONDING";
            case BluetoothDevice.BOND_BONDED: return "BONDED";
            default: return "?(" + state + ")";
        }
    }

    // Turns Wi-Fi on while the car is CHARGING (switch == CHARGE_ON). Logs the raw
    // value periodically to map the remaining states (plugged in / paused).
    // Aggressive Wi-Fi while parked: switches it back on if it drops.
    private void ensureWifiOn() {
        if (!WifiKeepOnReceiver.enabled(getApplicationContext())) return;   // issue #14
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wm != null && !wm.isWifiEnabled()) {
                boolean ok = wm.setWifiEnabled(true);
                Log.i(TAG, "parked -> turning Wi-Fi on = " + ok);
            }
        } catch (Throwable t) { Log.w(TAG, "wifi: " + t); }
    }

    // Request WiFi scans when not associated. Android 9's disconnected-scan backoff
    // (20s, 40s, 80s, 160s, 320s...) can cause long delays reconnecting to saved
    // networks. By requesting a scan every 30s, we ensure the framework checks for
    // available networks and avoids extended delays. This lives in modehelper (not
    // in Drive Assist/drivemem) because Android 9 throttles startScan() to once per 30
    // minutes for background apps, while system-uid apps are exempt from that limit.
    static final long SCAN_EVERY_MS = 30_000;
    private long lastScanMs = 0;

    private void nudgeWifiScan() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wm == null || !wm.isWifiEnabled()) return;
            WifiInfo info = wm.getConnectionInfo();
            boolean associated = info != null && info.getNetworkId() != -1
                              && info.getSupplicantState() == SupplicantState.COMPLETED;
            // Associated: nothing to look for, and clearing the stamp means the
            // first scan after a drop goes out immediately instead of waiting.
            if (associated) { lastScanMs = 0; return; }
            long now = SystemClock.elapsedRealtime();
            if (lastScanMs != 0 && now - lastScanMs < SCAN_EVERY_MS) return;
            lastScanMs = now;
            boolean ok = wm.startScan();
            Log.i(TAG, "wifi adrift -> startScan = " + ok);
        } catch (Throwable t) { Log.w(TAG, "wifi scan: " + t); }
    }

    private void startAsForeground() {
        try {
            String chn = "modehelper";
            android.app.NotificationManager nm =
                (android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            // Portuguese strings: the head unit's locale is pt, and this app builds
            // no resources (only manifest linked). Use hardcoded strings; for more
            // than a few, convert to proper string resources instead.
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new android.app.NotificationChannel(
                    chn, "Modo de condução", android.app.NotificationManager.IMPORTANCE_MIN));
            }
            android.app.Notification n = new android.app.Notification.Builder(this, chn)
                .setContentTitle("Modo de condução")
                .setContentText("Mantém seu modo e o Wi-Fi na carga")
                .setSmallIcon(android.R.drawable.ic_menu_preferences)
                .build();
            startForeground(51, n);
        } catch (Throwable t) { Log.e(TAG, "startForeground: " + t, t); }
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onDestroy() {
        stopForShutdown("service destroyed");
        running = false;
        if (rx != null) { try { unregisterReceiver(rx); } catch (Throwable ignored) {} rx = null; }
        if (lockSoundWatch != null) {
            try { getContentResolver().unregisterContentObserver(lockSoundWatch); } catch (Throwable ignored) {}
            lockSoundWatch = null;
        }
        car.disconnect();
        super.onDestroy();
    }
}
