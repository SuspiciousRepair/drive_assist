package com.geely.drivemem.sensors;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothSocket;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.Context;
import android.util.Log;

import com.geely.drivemem.util.Prefs;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Reads real-time battery power (voltage × current) from an OBD2 dongle over Bluetooth.
 *
 * The VHAL does not provide an instant-power property, so this reader connects
 * via an ELM327-style dongle to read PIDs directly from the battery ECU. See
 * field-catalog.md for the complete PID table and verification.
 *
 * Supports both classic Bluetooth (tried first, if previously bonded) and BLE
 * (fallback). Connection handling is transport-agnostic and persists for the
 * lifetime of the process once enabled. Updates are published via a listener
 * interface rather than polled, and operate independently from the car's VHAL.
 *
 * The byte parser handles UDS responses with headers (ATH1) and spaces (ATS0).
 */
public final class Obd2Reader {
    static final String TAG = "DriveMem";
    // Specific enough to avoid false matches on unrelated devices (e.g. "Canon").
    private static final String[] NAME_HINTS = {
        "OBD", "ELM", "ENGIE", "V-LINK", "VLINK", "VEEPEAK", "OBDII", "ECU"
    };

    // ATSP6: Use ISO 15765-4 CAN 11bit/500kbps (avoids auto-detect overhead).
    // ATSH7E2: Battery/BMS ECU header for all subsequent PID reads.
    private static final String[] INIT_CMDS = {
        "ATZ", "ATE0", "ATSP6", "ATM0", "ATS0", "ATAL", "ATAT1", "ATH1", "ATST64", "ATSH7E2"
    };

    // 45s retry interval (not 15s): this Bluetooth stack's internal ~15s timeout per
    // connect strategy meant shorter intervals would overlap, poisoning the link.
    private static final long RETRY_MS = 45_000;
    private static final long POLL_MS = 2_000;
    private static final long CMD_TIMEOUT_MS = 4_000;
    private static final long BLE_SCAN_MS = 6_000;
    // Diagnostic guardrail only: retain every decoded reading, but make a
    // potentially unsafe or incorrectly scaled value visible in logcat.
    private static final double MIN_REASONABLE_BATT_TEMP_C = -30.0;
    private static final double MAX_REASONABLE_BATT_TEMP_C = 70.0;
    // Longer than a direct-connect would need: autoConnect=true (see
    // BleChannel.connect()) means Android manages the connection attempt
    // itself rather than failing fast, which trades a slower first
    // connect for one that actually completes on flaky stacks.
    private static final long BLE_CONNECT_TIMEOUT_MS = 20_000;

    private static volatile boolean enabledWanted = false;
    private static volatile boolean running = false;

    // Latest snapshot -- one writer (this class's own thread), many readers
    // (Telemetry.java, AbrpUploader), same volatile-fields discipline
    // ChargeSession's own static state already uses.
    private static volatile boolean connected = false;
    private static volatile Double soc;
    private static volatile Double voltage;
    private static volatile Double current;
    private static volatile Double battTempC;
    private static volatile Double powerKw;
    // State of health, DID 4B37 on the BMS (7E2), tenths of %. Moves over
    // months, so it is read once per connection and then every SOH_EVERY_MS,
    // not on the 2 s poll. Valid for as long as the link is up.
    private static volatile Double soh;
    private static final long SOH_EVERY_MS = 10 * 60_000L;
    private static volatile Integer reportedSpeedKmh;
    private static volatile long lastReadingAtMs = 0;

    // Test-only: these fields are static (one reader for the whole process,
    // see the comment above), which means they'd otherwise leak between
    // test methods in the same JVM run. Package-visible, not public.
    static void resetForTest() {
        soc = null; voltage = null; current = null; battTempC = null;
        soh = null;
        powerKw = null; reportedSpeedKmh = null; lastReadingAtMs = 0;
        silentSinceMs = 0; silentLoggedAtMs = 0;
    }

    // Listeners are notified on state change (edge events) rather than by polling
    // (level snapshots), which prevents stale "Connected" states on screen.
    // Notifications are synchronous on this reader thread, independent from
    // EntityBus/CarActor to avoid serialization overhead on a separate radio link.
    // The reader thread is the only writer; freshXxx() getters exist for backward
    // compatibility but onObd2Reading() callbacks should be used for new consumers.
    /** Listener for OBD2 connection state and reading events. */
    public interface Listener {
        /** Called when the OBD2 connection state changes. */
        void onObd2ConnectedChanged(boolean connected);
        /** Called when a new reading is available (optional). */
        default void onObd2Reading(Reading r) {}
    }

    /** A snapshot of OBD2 readings from the battery ECU. */
    public static final class Reading {
        public final Double soc;
        public final Double voltage;
        public final Double current;
        public final Double battTempC;
        public final Double powerKw;
        public final Integer speedKmh;
        public final long atMs;
        public Reading(Double soc, Double voltage, Double current, Double battTempC,
                Double powerKw, Integer speedKmh, long atMs) {
            this.soc = soc;
            this.voltage = voltage;
            this.current = current;
            this.battTempC = battTempC;
            this.powerKw = powerKw;
            this.speedKmh = speedKmh;
            this.atMs = atMs;
        }
    }

    private static final java.util.List<Listener> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** Subscribes a listener to OBD2 events. */
    public static void subscribe(Listener l) {
        listeners.add(l);
    }
    /** Unsubscribes a listener from OBD2 events. */
    public static void unsubscribe(Listener l) {
        listeners.remove(l);
    }

    private static void setConnected(boolean c) {
        if (connected == c) {
            return;
        }
        connected = c;
        for (Listener l : listeners) {
            l.onObd2ConnectedChanged(c);
        }
    }

    private static void notifyReading() {
        Reading r = new Reading(soc, voltage, current, battTempC, powerKw, reportedSpeedKmh, lastReadingAtMs);
        logReading(r);
        for (Listener l : listeners) {
            l.onObd2Reading(r);
        }
    }

    private Obd2Reader() {
    }

    // isConnected()/freshXxx() are package-private on purpose: only ObdHub
    // reads them. Everyone else reads the hub (ObdHub, EnergyHub), so a
    // search for a key finds every reader: CLAUDE.md rule 7.

    /** Returns whether an OBD2 connection is currently active. */
    static boolean isConnected() {
        return connected;
    }

    private static boolean fresh(long maxAgeMs) {
        return lastReadingAtMs > 0 && System.currentTimeMillis() - lastReadingAtMs <= maxAgeMs;
    }
    /** Returns the last measured power (kW) if within maxAgeMs, or null. */
    static Float freshPowerKw(long maxAgeMs) {
        return (fresh(maxAgeMs) && powerKw != null) ? powerKw.floatValue() : null;
    }
    /** Returns the last measured SOC (%) if within maxAgeMs, or null. */
    static Float freshSoc(long maxAgeMs) {
        return (fresh(maxAgeMs) && soc != null) ? soc.floatValue() : null;
    }
    /** Returns the last measured voltage (V) if within maxAgeMs, or null. */
    static Float freshVoltage(long maxAgeMs) {
        return (fresh(maxAgeMs) && voltage != null) ? voltage.floatValue() : null;
    }
    /** Returns the last measured current (A) if within maxAgeMs, or null. */
    static Float freshCurrent(long maxAgeMs) {
        return (fresh(maxAgeMs) && current != null) ? current.floatValue() : null;
    }
    /** Returns the last measured battery temperature (C) if within maxAgeMs, or null. */
    static Float freshBattTempC(long maxAgeMs) {
        return (fresh(maxAgeMs) && battTempC != null) ? battTempC.floatValue() : null;
    }

    static Double sohForTest() { return soh; }

    /** The last state of health read (%), while the dongle is connected; else null. */
    static Float connectedSoh() {
        return (connected && soh != null) ? soh.floatValue() : null;
    }

    private static volatile Thread readerThread;
    private static volatile Context appCtx;

    /** Starts the reader thread if enabled and not already running (idempotent). */
    public static synchronized void ensureStarted(Context ctx) {
        enabledWanted = Prefs.getObd2Enabled(ctx);
        // Hub first (CLAUDE.md rule 7): consumers read ObdHub's obd.* keys.
        if (enabledWanted) ObdHub.register(com.geely.drivemem.car.CarActor.get(ctx));
        if (enabledWanted && !running) {
            running = true;
            Context app = ctx.getApplicationContext();
            appCtx = app;
            Thread t = new Thread(() -> loop(app), "obd2-reader");
            t.setDaemon(true);
            readerThread = t;
            t.start();
        }
    }

    // Persistent append-only record of readings for post-drive analysis.
    // Logcat rotates and is lost within hours, so this file preserves data
    // for verification of charging/regen behavior and ABRP reliability.
    // Capped at LOG_CAP_BYTES and checked before each write to prevent unbounded growth.
    private static final long LOG_CAP_BYTES = 5L * 1024 * 1024;
    private static final ThreadLocal<java.text.SimpleDateFormat> LOG_FMT =
        ThreadLocal.withInitial(() -> new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US));

    private static void logReading(Reading r) {
        String line = LOG_FMT.get().format(new java.util.Date(r.atMs)) + '\t'
            + r.soc + '\t' + r.voltage + '\t' + r.current + '\t'
            + r.powerKw + '\t' + r.battTempC + '\t' + r.speedKmh;
        appendLine("obd2-reading.log", "wall\tsoc\tvoltage\tcurrent\tpowerKw\tbattTempC\tspeedKmh",
            line, LOG_CAP_BYTES);
    }

    // Why the dongle gave nothing. obd2-reading.log keeps only the rounds that
    // parsed something, so a stretch with no answers is just a gap in it: the
    // whole of a DC fast charge on 2026-11-19 (#144), and logcat had rotated
    // before anyone looked. This file keeps the reason: the link state and
    // the dongle's own raw answer ("NO DATA", a 7F negative response, ...).
    // A run of rounds with no answer is written once per EVENT_REPEAT_MS, and
    // the same connect failure once per SAME_EVENT_MS, not every retry.
    private static final long EVENT_CAP_BYTES = 1024L * 1024;
    static final long EVENT_REPEAT_MS = 60_000L;
    private static final long SAME_EVENT_MS = 10 * 60_000L;
    private static String lastEvent;
    private static long lastEventAtMs;
    // A run of rounds with no answer. Reader thread only.
    private static long silentSinceMs;
    private static long silentLoggedAtMs;

    private static void logEvent(String msg) {
        long now = System.currentTimeMillis();
        if (msg.equals(lastEvent) && now - lastEventAtMs < SAME_EVENT_MS) return;
        lastEvent = msg;
        lastEventAtMs = now;
        Log.i(TAG, "obd2: " + msg);
        appendLine("obd2-events.log", "wall\tevent",
            LOG_FMT.get().format(new java.util.Date(now)) + '\t' + msg, EVENT_CAP_BYTES);
    }

    /** The event line for one poll round, or null when there is nothing new
     * to say: the first round with no answer (with the raw answers), again
     * once per EVENT_REPEAT_MS while it lasts, and the round answers come
     * back. Package-visible for Obd2ReaderTest. */
    static String roundEvent(boolean answered, long now, String socResp, String tempResp) {
        if (answered) {
            if (silentSinceMs == 0) return null;
            String msg = "answers again after " + (now - silentSinceMs) / 1000 + " s";
            silentSinceMs = 0;
            return msg;
        }
        if (silentSinceMs == 0) {
            silentSinceMs = now;
        } else if (now - silentLoggedAtMs < EVENT_REPEAT_MS) {
            return null;
        }
        silentLoggedAtMs = now;
        return "no answer for " + (now - silentSinceMs) / 1000 + " s: soc=\""
            + oneLine(socResp) + "\" temp=\"" + oneLine(tempResp) + "\"";
    }

    private static String oneLine(String s) {
        if (s == null) return "(link error)";
        String t = s.replaceAll("[\\r\\n\\t]+", " ").trim();
        return t.length() > 80 ? t.substring(0, 80) + "..." : t;
    }

    private static void appendLine(String name, String header, String line, long cap) {
        Context app = appCtx;
        if (app == null) {
            return;
        }
        try {
            java.io.File dir = app.getExternalFilesDir(null);
            if (dir == null) {
                dir = app.getFilesDir();
            }
            java.io.File f = new java.io.File(dir, name);
            if (f.exists() && f.length() > cap && !f.delete()) {
                Log.w(TAG, "obd2: could not rotate " + name);
            }
            boolean fresh = !f.exists();
            try (java.io.Writer w = new java.io.OutputStreamWriter(
                    new java.io.FileOutputStream(f, true), java.nio.charset.StandardCharsets.UTF_8)) {
                if (fresh) {
                    w.write(header + "\n");
                }
                w.write(line + "\n");
            }
        } catch (Throwable t) {
            Log.w(TAG, "obd2: " + name + " write: " + t);
        }
    }

    /** Interrupts any current retry delay to attempt connection immediately. */
    public static void forceReconnectSoon() {
        Thread t = readerThread;
        if (t != null) {
            t.interrupt();
        }
    }

    /** Enables or disables OBD2 reading. Disabling does not interrupt an in-flight session. */
    public static void setEnabled(Context ctx, boolean on) {
        Prefs.setObd2Enabled(ctx, on);
        if (on) {
            ensureStarted(ctx);
        } else {
            enabledWanted = false;
            ObdHub.unregister(com.geely.drivemem.car.CarActor.get());
        }
    }

    /** Transport-agnostic interface for OBD2 command execution. */
    private interface Channel {
        String command(String cmd);
        boolean isConnected();
        void close();
    }

    // Maintains a persistent connection rather than connect-read-disconnect cycles.
    // The Bluetooth stack on this hardware requires 8-10+ seconds just to page the
    // dongle, making frequent reconnections prohibitively slow. See field-catalog.md.
    private static void loop(Context ctx) {
        Log.i(TAG, "obd2: reader thread started");
        while (enabledWanted) {
            Channel ch = null;
            try {
                Log.i(TAG, "obd2: attempt — trying classic bonded devices first");
                ch = openClassic();
                // A bonded classic match existing but failing to CONNECT this
                // round is not the same as no classic match at all -- falling
                // back to a BLE scan in that case can pick up the SAME
                // physical dongle's other identity (this device advertises
                // both "vLinker MC-Android" over classic and "vLinker MC-IOS"
                // over BLE simultaneously, per its own manual), which has its
                // own separate, still-unresolved pairing problems. Once a
                // classic device is bonded, keep retrying classic only.
                if (ch == null && !hasBondedClassicCandidate()) {
                    Log.i(TAG, "obd2: no classic match, trying BLE scan");
                    ch = openBle(ctx);
                }
                if (ch == null) {
                    logEvent("not connected: " + whyNotConnected());
                    sleep(RETRY_MS);
                    continue;
                }
                logEvent("connected (" + ch.getClass().getSimpleName() + ")");
                runSession(ch);
                logEvent(enabledWanted ? "link lost" : "turned off");
            } catch (Throwable t) {
                logEvent("error: " + t);
            } finally {
                setConnected(false);
                if (ch != null) {
                    ch.close();
                }
            }
            if (enabledWanted) {
                sleep(RETRY_MS);
            }
        }
        running = false;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    // Init runs once per NEW connection (a fresh session after a real
    // disconnect gets a fresh ATZ), not once per app-process lifetime --
    // that per-process version assumed the physical dongle never loses
    // power for the life of the app, which doesn't hold: it got unplugged
    // mid-session during tonight's testing.
    private static void runSession(Channel ch) {
        for (String cmd : INIT_CMDS) {
            ch.command(cmd);
        }
        setConnected(true);
        silentSinceMs = 0;
        long sohAt = 0;
        int slowAt = 0;
        slowValues.clear();   // a new session starts with no old values
        slowMisses.clear();
        while (enabledWanted && ch.isConnected()) {
            long now = System.currentTimeMillis();
            if (sohAt == 0 || now - sohAt >= SOH_EVERY_MS) {
                if (applySoh(ch.command("224B37"))) sohAt = now;
                else if (sohAt == 0) sohAt = now - SOH_EVERY_MS + 60_000L;  // no answer: again in a minute
            }
            String socResp   = ch.command("224B36");
            String voltResp  = ch.command("224B21");
            String currResp  = ch.command("224B22");
            String tempResp  = ch.command("224B48");
            String speedResp = ch.command("22DF01");
            Slow slow = SLOW[slowAt++ % SLOW.length];
            applySlow(slow, ch.command("22" + slow.did));
            boolean answered = applyReading(socResp, voltResp, currResp, tempResp, speedResp);
            String event = roundEvent(answered, System.currentTimeMillis(), socResp, tempResp);
            if (event != null) logEvent(event);
            sleep(POLL_MS);
        }
    }

    // =====================================================================
    // Classic Bluetooth (RFCOMM/SPP) -- tried first, only ever looks at
    // devices already bonded (no discovery, no pairing UI of our own).
    // =====================================================================

    // BLUETOOTH/BLUETOOTH_ADMIN are normal (install-time) permissions at
    // this app's targetSdkVersion (28) -- the runtime BLUETOOTH_CONNECT
    // dance only applies from targetSdk 31 on, so there is no permission
    // prompt to handle here, unlike a modern-targeted app.
    @SuppressLint("MissingPermission")
    private static Channel openClassic() {
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null || !a.isEnabled()) {
            Log.i(TAG, "obd2: classic skipped — adapter off/missing");
            return null;
        }
        Set<BluetoothDevice> bonded = a.getBondedDevices();
        if (bonded == null) {
            bonded = java.util.Collections.emptySet();
        }
        Log.i(TAG, "obd2: " + bonded.size() + " bonded device(s): "
            + bonded.stream().map(BluetoothDevice::getName).collect(java.util.stream.Collectors.joining(", ")));
        BluetoothDevice dev = null;
        for (BluetoothDevice d : bonded) {
            if (matchesHint(d.getName())) {
                dev = d;
                break;
            }
        }
        if (dev == null) {
            return null;
        }

        Log.i(TAG, "obd2: classic connecting to " + dev.getName());
        a.cancelDiscovery();
        BluetoothSocket sock = classicConnect(dev);
        if (sock == null) {
            Log.w(TAG, "obd2: classic connect failed (all 3 strategies)");
            return null;
        }
        try {
            return new ClassicChannel(sock);
        } catch (IOException e) {
            try {
                sock.close();
            } catch (Throwable ignored) {
            }
            return null;
        }
    }

    @SuppressLint("MissingPermission")
    private static String whyNotConnected() {
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null || !a.isEnabled()) return "Bluetooth off";
        return hasBondedClassicCandidate() ? "dongle paired but did not connect" : "no dongle found";
    }

    // Distinguishes "no classic device bonded" from "one is bonded but this
    // round's connect attempt failed" -- loop() uses this to decide whether
    // falling back to a BLE scan is safe (see loop()'s own comment for why
    // it isn't, once a classic match already exists).
    @SuppressLint("MissingPermission")
    private static boolean hasBondedClassicCandidate() {
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null || !a.isEnabled()) return false;
        Set<BluetoothDevice> bonded = a.getBondedDevices();
        if (bonded == null) return false;
        for (BluetoothDevice d : bonded) {
            if (matchesHint(d.getName())) return true;
        }
        return false;
    }

    // Only reflection-based fixed-channel strategies succeed on this hardware.
    // The Bluetooth stack uses a vendor JNI shim that cannot match SDP-based
    // connections, and those attempts leave orphaned RFCOMM channels blocking
    // subsequent retries. Failed sockets must be closed before the next attempt.
    @SuppressLint("MissingPermission")
    private static BluetoothSocket classicConnect(BluetoothDevice dev) {
        BluetoothSocket s;

        s = tryStrategy(() -> {
            java.lang.reflect.Method m = dev.getClass().getMethod("createRfcommSocket", int.class);
            return (BluetoothSocket) m.invoke(dev, 1);
        });
        if (s != null) return s;
        sleep(1500);

        s = tryStrategy(() -> {
            java.lang.reflect.Method m = dev.getClass().getMethod("createInsecureRfcommSocket", int.class);
            return (BluetoothSocket) m.invoke(dev, 1);
        });
        return s;   // null here means neither strategy worked -- caller falls back to BLE
    }

    private interface SocketFactory {
        BluetoothSocket make() throws Exception;
    }

    private static BluetoothSocket tryStrategy(SocketFactory f) {
        BluetoothSocket s = null;
        try {
            s = f.make();
            s.connect();
            return s;
        } catch (Throwable t) {
            Log.w(TAG, "obd2: classic strategy failed: " + t);
            if (s != null) {
                try {
                    s.close();
                } catch (Throwable ignored) {
                }
            }
            return null;
        }
    }

    private static boolean matchesHint(String name) {
        if (name == null) {
            return false;
        }
        String upper = name.toUpperCase(Locale.US);
        for (String hint : NAME_HINTS) {
            if (upper.contains(hint)) {
                return true;
            }
        }
        return false;
    }

    private static final class ClassicChannel implements Channel {
        private final BluetoothSocket sock;
        private final InputStream in;
        private final OutputStream out;
        // sock.isConnected() remains true even after the remote disconnects, so we
        // track actual connectivity via this flag, flipping to false on command failure.
        private volatile boolean alive = true;
        ClassicChannel(BluetoothSocket s) throws IOException {
            sock = s;
            in = s.getInputStream();
            out = s.getOutputStream();
        }
        @Override public boolean isConnected() {
            return alive && sock.isConnected();
        }
        @Override public void close() {
            try {
                sock.close();
            } catch (Throwable ignored) {
            }
        }

        // Writes cmd + CR, reads until the ELM327 '>' prompt or
        // CMD_TIMEOUT_MS elapses -- matches the ELM327's own plain-text
        // protocol, same idiom AAExCarro's own decompiled code uses
        // (busy-poll available(), no line framing beyond the prompt).
        @Override public String command(String cmd) {
            try {
                out.write((cmd + "\r").getBytes("US-ASCII"));
                out.flush();
                StringBuilder sb = new StringBuilder();
                long deadline = System.currentTimeMillis() + CMD_TIMEOUT_MS;
                while (System.currentTimeMillis() < deadline) {
                    if (in.available() > 0) {
                        int b = in.read();
                        if (b < 0) {
                            alive = false;
                            break;
                        }
                        char c = (char) b;
                        if (c == '>') {
                            break;
                        }
                        sb.append(c);
                    } else {
                        sleep(12);
                    }
                }
                return sb.toString();
            } catch (Throwable t) {
                alive = false;
                logEvent("command " + cmd + " failed: " + t);
                return null;
            }
        }
    }

    // BLE transport fallback (used when classic Bluetooth is unavailable).
    // Scans by name, connects via GATT, and picks write+notify characteristics
    // using a three-tier strategy: vLinker service UUIDs, HM10 service, or
    // the first writable+notifiable pair on any service.
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    // The real one: confirmed live via a BLE scanner app against the actual
    // dongle (Service UUIDs: 18F0) AND found by name in fr3ts0n/AndrOBD's
    // own BleCommService.java (LE_VLINK_SVC/RX/TX) -- a mature, widely-used
    // open-source OBD2 app that has a dedicated vLinker entry in its own
    // service table. Checked FIRST, ahead of the generic fallbacks below.
    private static final UUID VLINK_SERVICE = UUID.fromString("000018f0-0000-1000-8000-00805f9b34fb");
    private static final UUID VLINK_RX = UUID.fromString("00002af0-0000-1000-8000-00805f9b34fb");
    private static final UUID VLINK_TX = UUID.fromString("00002af1-0000-1000-8000-00805f9b34fb");
    private static final UUID HM10_SERVICE = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb");
    private static final UUID HM10_CHAR = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb");
    private static final UUID NUS_SERVICE = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e");
    private static final UUID NUS_TX = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e");
    private static final UUID NUS_RX = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e");

    @SuppressLint("MissingPermission")
    private static Channel openBle(Context ctx) {
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null || !a.isEnabled()) { Log.i(TAG, "obd2: ble skipped — adapter off/missing"); return null; }
        BluetoothLeScanner scanner = a.getBluetoothLeScanner();
        if (scanner == null) { Log.w(TAG, "obd2: ble skipped — no BLE scanner on this radio"); return null; }

        BluetoothDevice[] holder = new BluetoothDevice[1];
        String matchedName = scanForCandidate(scanner, holder);
        if (holder[0] == null) { Log.i(TAG, "obd2: ble scan found no name match (see obd2: ble saw ... lines above)"); return null; }

        // AAExCarro's own connect() re-fetches the device via
        // getRemoteDevice(mac) rather than reusing the BluetoothDevice
        // object a ScanResult handed it -- a fresh handle, well after the
        // scan (and its callback) has fully torn down, not one still tied
        // to that scan session's lifecycle. Matched here rather than
        // assumed harmless, since the object straight from ScanResult is
        // exactly what was hanging with zero connection callback at all.
        BluetoothDevice dev = a.getRemoteDevice(holder[0].getAddress());

        Log.i(TAG, "obd2: ble connecting to " + matchedName + " " + dev.getAddress());
        try {
            return BleChannel.connect(ctx, dev);
        } catch (IOException e) {
            Log.w(TAG, "obd2: ble connect: " + e.getMessage());
            return null;
        }
    }

    // ACCESS_FINE_LOCATION (already held, for GpsReader) is what BLE scan
    // has required since Android 6 regardless of target/compile SDK -- no
    // separate BLUETOOTH_SCAN dance needed at this app's targetSdkVersion.
    @SuppressLint("MissingPermission")
    private static String scanForCandidate(BluetoothLeScanner scanner, BluetoothDevice[] outDevice) {
        final BluetoothDevice[] found = outDevice;
        final String[] foundName = new String[1];
        final Set<String> seen = new HashSet<>();
        ScanCallback cb = new ScanCallback() {
            @Override public void onScanResult(int callbackType, ScanResult result) {
                if (found[0] != null) return;
                BluetoothDevice d = result.getDevice();
                if (d == null || !seen.add(d.getAddress())) return;
                // BluetoothDevice.getName() is very often null pre-connect for a
                // device that has never been bonded -- it's only populated from
                // a cache the OS fills in AFTER a GATT connection (or classic
                // bonding) has happened once. The name a still-unknown BLE
                // peripheral is actually advertising RIGHT NOW lives in the scan
                // record instead, so that's checked first, with getName() only
                // as a fallback for a device Android already knows about.
                String advertised = scanRecordName(result);
                String cached = safeName(d);
                String name = (advertised != null) ? advertised : cached;
                Log.i(TAG, "obd2: ble saw \"" + name + "\" (adv=" + advertised + " cached=" + cached + ") " + d.getAddress());
                if (matchesHint(name)) { found[0] = d; foundName[0] = name; }
            }
            @Override public void onScanFailed(int errorCode) {
                Log.w(TAG, "obd2: ble scan failed, error " + errorCode);
            }
        };
        try {
            scanner.startScan(cb);
            long deadline = System.currentTimeMillis() + BLE_SCAN_MS;
            while (found[0] == null && System.currentTimeMillis() < deadline) sleep(200);
            scanner.stopScan(cb);
        } catch (Throwable t) {
            Log.w(TAG, "obd2: ble scan: " + t);
        }
        return foundName[0];
    }

    @SuppressLint("MissingPermission")
    private static String safeName(BluetoothDevice d) {
        try { return d.getName(); } catch (Throwable t) { return null; }
    }

    private static String scanRecordName(ScanResult result) {
        try {
            android.bluetooth.le.ScanRecord rec = result.getScanRecord();
            return (rec != null) ? rec.getDeviceName() : null;
        } catch (Throwable t) { return null; }
    }

    // Synchronous command()/connect() over an inherently async GATT API,
    // via CountDownLatch -- same shape AAExCarro's own BleTransport uses,
    // so the rest of this class (runSession) never has to know it's
    // talking to a callback-driven transport underneath.
    private static final class BleChannel implements Channel {
        private final BluetoothGatt gatt;
        private final BluetoothGattCharacteristic writeChar;
        private final BluetoothGattCharacteristic notifyChar;
        private final StringBuilder rxBuf = new StringBuilder();
        private volatile CountDownLatch cmdLatch;
        private volatile boolean connectedFlag = true;

        private BleChannel(BluetoothGatt g, BluetoothGattCharacteristic w, BluetoothGattCharacteristic n) {
            gatt = g; writeChar = w; notifyChar = n;
        }

        @SuppressLint("MissingPermission")
        static BleChannel connect(Context ctx, BluetoothDevice dev) throws IOException {
            final CountDownLatch ready = new CountDownLatch(1);
            final BluetoothGattCharacteristic[] picked = new BluetoothGattCharacteristic[2];   // [write, notify]
            final String[] error = new String[1];
            final BleChannel[] self = new BleChannel[1];

            BluetoothGattCallback callback = new BluetoothGattCallback() {
                @Override public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
                    Log.i(TAG, "obd2: ble onConnectionStateChange status=" + status + " newState=" + newState);
                    if (newState == BluetoothGatt.STATE_CONNECTED) {
                        boolean started;
                        try { started = g.discoverServices(); }
                        catch (SecurityException e) { started = false; error[0] = "discoverServices: " + e; ready.countDown(); return; }
                        Log.i(TAG, "obd2: ble discoverServices() started=" + started);
                        if (!started) { error[0] = "discoverServices() returned false"; ready.countDown(); }
                    } else if (newState == BluetoothGatt.STATE_DISCONNECTED) {
                        if (self[0] != null) self[0].connectedFlag = false;
                        error[0] = "disconnected (status " + status + ")";
                        ready.countDown();
                        CountDownLatch cl = (self[0] != null) ? self[0].cmdLatch : null;
                        if (cl != null) cl.countDown();
                    }
                }
                @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
                    Log.i(TAG, "obd2: ble onServicesDiscovered status=" + status
                        + " services=" + g.getServices().size());
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        error[0] = "discoverServices status " + status;
                        ready.countDown();
                        return;
                    }
                    for (BluetoothGattService svc : g.getServices())
                        Log.i(TAG, "obd2: ble service " + svc.getUuid() + " chars=" + svc.getCharacteristics().size());
                    pickCharacteristics(g, picked);
                    if (picked[0] == null || picked[1] == null) {
                        error[0] = "no UART-like service found (HM10/NUS/generic)";
                        ready.countDown();
                        return;
                    }
                    Log.i(TAG, "obd2: ble picked write=" + picked[0].getUuid() + " notify=" + picked[1].getUuid());
                    try {
                        g.setCharacteristicNotification(picked[1], true);
                        BluetoothGattDescriptor d = picked[1].getDescriptor(CCCD);
                        if (d != null) {
                            d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                            g.writeDescriptor(d);
                            return;   // ready.countDown() happens in onDescriptorWrite
                        }
                    } catch (SecurityException ignored) {}
                    ready.countDown();
                }
                @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
                    ready.countDown();
                }
                @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
                    byte[] value = c.getValue();
                    if (value == null || self[0] == null) return;
                    synchronized (self[0].rxBuf) {
                        self[0].rxBuf.append(new String(value, java.nio.charset.StandardCharsets.US_ASCII));
                        CountDownLatch cl = self[0].cmdLatch;
                        if (self[0].rxBuf.indexOf(">") >= 0 && cl != null) cl.countDown();
                    }
                }
            };

            // autoConnect=true lets Android's retry loop handle connection,
            // which is slower initially but more reliable than failing immediately.
            // Used instead of false (which can hang with no callback on some stacks).
            // Follows AndrOBD's proven approach with BLE_CONNECT_TIMEOUT_MS sized generously.
            BluetoothGatt gatt = dev.connectGatt(ctx, true, callback, BluetoothDevice.TRANSPORT_LE);
            boolean signalled;
            try { signalled = ready.await(BLE_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS); }
            catch (InterruptedException e) { signalled = false; }

            if (!signalled || picked[0] == null || picked[1] == null) {
                try { gatt.disconnect(); gatt.close(); } catch (Throwable ignored) {}
                throw new IOException(error[0] != null ? error[0] : "timeout waiting for BLE service");
            }
            BleChannel ch = new BleChannel(gatt, picked[0], picked[1]);
            self[0] = ch;
            return ch;
        }

        private static void pickCharacteristics(BluetoothGatt g, BluetoothGattCharacteristic[] out) {
            BluetoothGattService vlink = g.getService(VLINK_SERVICE);
            if (vlink != null) {
                // out[0]=write, out[1]=notify (this class's own convention) --
                // VLINK_TX is what the phone writes commands to, VLINK_RX is
                // what the dongle notifies responses on. Named the opposite
                // way in AndrOBD's own code (their "RX"/"TX" is from the
                // DONGLE's point of view), same characteristics either way.
                BluetoothGattCharacteristic tx = vlink.getCharacteristic(VLINK_TX);
                BluetoothGattCharacteristic rx = vlink.getCharacteristic(VLINK_RX);
                if (tx != null && rx != null) { out[0] = tx; out[1] = rx; return; }
            }
            BluetoothGattService hm10 = g.getService(HM10_SERVICE);
            if (hm10 != null) {
                BluetoothGattCharacteristic c = hm10.getCharacteristic(HM10_CHAR);
                if (c != null) { out[0] = c; out[1] = c; return; }
            }
            BluetoothGattService nus = g.getService(NUS_SERVICE);
            if (nus != null) {
                BluetoothGattCharacteristic tx = nus.getCharacteristic(NUS_TX);
                BluetoothGattCharacteristic rx = nus.getCharacteristic(NUS_RX);
                if (tx != null && rx != null) { out[0] = tx; out[1] = rx; return; }
            }
            // Generic fallback: first characteristic (on any service) with a
            // WRITE-shaped property, and the first with a NOTIFY/INDICATE
            // one -- covers a dongle whose vendor UUIDs aren't known here.
            for (BluetoothGattService svc : g.getServices()) {
                BluetoothGattCharacteristic w = null, n = null;
                for (BluetoothGattCharacteristic c : svc.getCharacteristics()) {
                    int props = c.getProperties();
                    if (w == null && (props & (BluetoothGattCharacteristic.PROPERTY_WRITE
                                              | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0) w = c;
                    if (n == null && (props & (BluetoothGattCharacteristic.PROPERTY_NOTIFY
                                              | BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0) n = c;
                }
                if (w != null && n != null) { out[0] = w; out[1] = n; return; }
            }
        }

        @Override public boolean isConnected() { return connectedFlag; }

        @SuppressLint("MissingPermission")
        @Override public void close() {
            try { gatt.disconnect(); gatt.close(); } catch (Throwable ignored) {}
            connectedFlag = false;
        }

        @SuppressLint("MissingPermission")
        @Override public String command(String cmd) {
            synchronized (rxBuf) { rxBuf.setLength(0); }
            CountDownLatch latch = new CountDownLatch(1);
            cmdLatch = latch;
            try {
                byte[] bytes = (cmd + "\r").getBytes("US-ASCII");
                writeChar.setWriteType((writeChar.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
                    ? BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    : BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
                writeChar.setValue(bytes);
                if (!gatt.writeCharacteristic(writeChar)) return null;
                try { latch.await(CMD_TIMEOUT_MS, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
                cmdLatch = null;
                if (!connectedFlag) return null;
                synchronized (rxBuf) { return rxBuf.toString().replace(">", "").trim(); }
            } catch (Throwable t) {
                Log.w(TAG, "obd2: ble command " + cmd + ": " + t);
                return null;
            }
        }
    }

    // =====================================================================
    // Shared: applying a poll's responses to the published snapshot.
    // =====================================================================
    // Returns whether any real field was actually parsed out of this round's
    // responses -- distinct from "the dongle answered something." Matters
    // now that a connect-read-disconnect cycle reports "connected" only when
    // this comes back true (see loop()) -- a cycle that reaches the dongle
    // but gets back only echoes/errors/"NO DATA" should not read as success.
    // Package-visible (not private), not public: lets Obd2ReaderTest drive
    // it directly with synthetic dongle responses to pin down the
    // split-round recovery behavior, without exposing it as real API.
    static boolean applyReading(String socResp, String voltResp, String currResp,
                                      String tempResp, String speedResp) {
        int[] socB  = parseDataBytes(socResp,  "4B36", 2);
        int[] voltB = parseDataBytes(voltResp, "4B21", 2);
        int[] currB = parseDataBytes(currResp, "4B22", 2);
        int[] tempB = parseDataBytes(tempResp, "4B48", 1);
        int[] spdB  = parseDataBytes(speedResp, "DF01", 1);

        Double newSoc = (socB != null) ? (socB[0] * 256 + socB[1]) / 10.0 : null;
        Double newVolt = (voltB != null) ? (voltB[0] * 256 + voltB[1]) / 10.0 : null;
        // -5000 raw-unit offset (500 in tenths) -- confirmed against
        // field-catalog.md's own table, positive = discharge, negative =
        // charge (matches ABRP's own sign convention for `power`).
        Double newCurr = (currB != null) ? (currB[0] * 256 + currB[1] - 5000) / 10.0 : null;
        // DID 4B48 is the BMS average pack temperature, A - 40 (0x3D = 21 C
        // on a 20 C morning). Found in a Car Scanner log on 2026-09-28: it
        // stays between the max/min cell temperatures (4B23/4B25). The DID
        // read before, 4B3C, was not a temperature at all -- see
        // field-catalog.md.
        Double newTemp = (tempB != null) ? tempB[0] - 40.0 : null;
        if (newTemp != null && (newTemp < MIN_REASONABLE_BATT_TEMP_C
                || newTemp > MAX_REASONABLE_BATT_TEMP_C)) {
            Log.w(TAG, "obd2: battery temperature outside reasonable range: "
                + newTemp + " C (raw=0x" + String.format(Locale.US, "%02X", tempB[0])
                + ", response=\"" + tempResp + "\")");
        }
        Integer newSpeed = (spdB != null) ? spdB[0] : null;

        if (newSoc != null) soc = newSoc;
        if (newVolt != null) voltage = newVolt;
        if (newCurr != null) current = newCurr;
        if (newTemp != null) battTempC = newTemp;
        if (newSpeed != null) reportedSpeedKmh = newSpeed;
        // Recompute from voltage/current's latest known values, not only
        // when both parse in this exact round. A round where only one of
        // the pair parses (a dropped BLE packet, one bad byte -- a real,
        // recoverable blip) used to leave powerKw stuck null until they
        // happened to land together again, which silently degraded
        // energy_measured to false for as long as that took -- reported
        // live: OBD2 genuinely connected the whole time, app still showed
        // "estimated". voltage/current above already hold "last known
        // good" independently of each other, so this is just using them.
        if (voltage != null && current != null) powerKw = (voltage * current) / 1000.0;
        // Reported once per bad round, not once per bad PID -- a session
        // that never gets one clean volt+curr round in a row logs one line
        // every ~2s, which is still legible (unlike a 5-line-per-round
        // dump). Not fatal to energy_measured any more (see above), but
        // still worth seeing: a round this incomplete this often means
        // the connection itself is flaky, even though power keeps recovering.
        if (newVolt == null || newCurr == null) {
            Log.w(TAG, "obd2: power PID incomplete this round -- volt="
                + (newVolt != null) + " (\"" + voltResp + "\") curr="
                + (newCurr != null) + " (\"" + currResp + "\")");
        }

        boolean any = newSoc != null || newVolt != null || newCurr != null;
        if (any) { lastReadingAtMs = System.currentTimeMillis(); notifyReading(); }
        return any;
    }

    /** One slow battery value: a BMS DID, its size and its formula
     * (raw x scale + offset), and the range a real value stays in. */
    static final class Slow {
        final String key, did; final int bytes; final double scale, offset, min, max;
        Slow(String key, String did, int bytes, double scale, double offset, double min, double max) {
            this.key = key; this.did = did; this.bytes = bytes;
            this.scale = scale; this.offset = offset; this.min = min; this.max = max;
        }
    }

    /** Battery details that change slowly. One of them is read in each
     * poll round, in turn, so the round gets one command longer and each
     * value is about half a minute old at most.
     *
     * DIDs and formulas are from the owner's Car Scanner log of 2026-12-02
     * (its new "Geely EX2" profile): each raw answer was matched with the
     * number on the app's screen. The cell temperatures are A - 40 like
     * 4B48 (the profile's own A/2 - 40 showed -8 C on a 23 C battery).
     * The DIDs for each cell's voltage (4B59...) answer 7F 22 31 on this
     * car: it does not have them. */
    static final Slow[] SLOW = {
        new Slow(ObdHub.SOC_REAL,           "4B35", 2, 0.1,   0,   0, 100),
        new Slow(ObdHub.CHARGE_LIMIT_KW,    "4B3C", 1, 1,     0,   0, 250),
        new Slow(ObdHub.DISCHARGE_LIMIT_KW, "4B3A", 1, 1,     0,   0, 250),
        new Slow(ObdHub.CELL_V_MAX,         "4B1D", 2, 0.001, 0,   2, 4.5),
        new Slow(ObdHub.CELL_V_MIN,         "4B1F", 2, 0.001, 0,   2, 4.5),
        new Slow(ObdHub.CELL_V_MAX_NO,      "4B1E", 1, 1,     0,   1, 250),
        new Slow(ObdHub.CELL_V_MIN_NO,      "4B20", 1, 1,     0,   1, 250),
        new Slow(ObdHub.CELL_TEMP_MAX_C,    "4B23", 1, 1,   -40, -40, 90),
        new Slow(ObdHub.CELL_TEMP_MIN_C,    "4B25", 1, 1,   -40, -40, 90),
        new Slow(ObdHub.SOCKET_TEMP_C,      "4BDA", 1, 1,   -40, -40, 150),
        new Slow(ObdHub.AH_CHARGED,         "4B0C", 4, 1,     0,   0, 10_000_000),
        new Slow(ObdHub.AH_DISCHARGED,      "4B0B", 4, 1,     0,   0, 10_000_000),
    };

    private static final java.util.Map<String, Double> slowValues =
        new java.util.concurrent.ConcurrentHashMap<>();

    /** Pure: the value in an answer, or null (no answer, or out of range). */
    static Double decodeSlow(Slow d, String resp) {
        int[] b = parseDataBytes(resp, d.did, d.bytes);
        if (b == null) return null;
        long raw = 0;
        for (int x : b) raw = raw * 256 + x;
        double v = raw * d.scale + d.offset;
        return (v < d.min || v > d.max) ? null : v;
    }

    /** Rounds in a row with no good answer after which a slow value is dropped. */
    static final int SLOW_MISSES = 3;
    private static final java.util.Map<String, Integer> slowMisses =
        new java.util.concurrent.ConcurrentHashMap<>();

    /** Keeps a slow value. An answer that does not decode leaves the last
     * one for {@link #SLOW_MISSES} rounds; then the value goes, so an old
     * number (the socket temperature after the plug is out) is not shown as
     * live for as long as the dongle stays connected. */
    static boolean applySlow(Slow d, String resp) {
        Double v = decodeSlow(d, resp);
        if (v == null) {
            int n = slowMisses.merge(d.key, 1, Integer::sum);
            if (n >= SLOW_MISSES) slowValues.remove(d.key);
            return false;
        }
        slowMisses.remove(d.key);
        slowValues.put(d.key, v);
        return true;
    }

    /** The slow value kept for a hub key, connected or not (tests). */
    static Double slowValue(String key) { return slowValues.get(key); }

    /** The last slow value read for a hub key, while the dongle is connected; else null. */
    static Float connectedSlow(String key) {
        Double v = connected ? slowValues.get(key) : null;
        return v != null ? v.floatValue() : null;
    }

    /** DID 4B37: state of health, two bytes, tenths of % (03E8 = 100.0).
     * Found in the owner's Car Scanner log on 2026-11-18: Car Scanner's
     * "[BMS] Battery pack State of health" read 100 %, and 4B37 answered
     * 03E8 in every session; its neighbours 4B03 (1060 = 106.0 Ah) and 4B04
     * (409 = 40.9 kWh) match the same screen's specified capacity and
     * energy, so the group and its x0.1 scale are right. A value outside
     * 50..100 % is not kept. Package-visible for Obd2ReaderTest. */
    static boolean applySoh(String resp) {
        int[] b = parseDataBytes(resp, "4B37", 2);
        if (b == null) return false;
        double v = (b[0] * 256 + b[1]) / 10.0;
        if (v < 50 || v > 100) {
            Log.w(TAG, "obd2: state of health out of range: " + v + " (\"" + resp + "\")");
            return false;
        }
        soh = v;
        return true;
    }

    // UDS ReadDataByIdentifier response = request service id + 0x40 (0x22 ->
    // 0x62) followed by the echoed PID, then nBytes of data. Headers-on
    // (ATH1) prefixes the CAN header itself, which this ignores by simply
    // searching for the response marker rather than assuming a fixed offset
    // -- robust to whichever header/length bytes precede it.
    private static int[] parseDataBytes(String resp, String pidHex, int nBytes) {
        if (resp == null) return null;
        String clean = resp.replaceAll("[^0-9A-Fa-f]", "").toUpperCase(Locale.US);
        String marker = "62" + pidHex;
        int idx = clean.indexOf(marker);
        if (idx < 0) return null;
        int dataStart = idx + marker.length();
        if (dataStart + nBytes * 2 > clean.length()) return null;
        int[] out = new int[nBytes];
        try {
            for (int i = 0; i < nBytes; i++)
                out[i] = Integer.parseInt(clean.substring(dataStart + i * 2, dataStart + i * 2 + 2), 16);
            return out;
        } catch (NumberFormatException e) { return null; }
    }
}
