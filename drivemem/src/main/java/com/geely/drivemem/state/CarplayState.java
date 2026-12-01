package com.geely.drivemem.state;

import com.geely.drivemem.car.CarAccess;
import com.geely.drivemem.car.CarActor;
import com.geely.drivemem.car.EntityBus;
import com.geely.drivemem.sensors.Obd2Reader;

import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbAccessory;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Handler;
import android.util.Log;

import java.util.Map;

/** Detects CarPlay connection state and re-enables Bluetooth if needed.
 *
 * The OEM CarPlay app disables the entire Bluetooth radio when connecting,
 * breaking OBD2 and other Bluetooth devices. Safe to re-enable after CarPlay
 * reports CONNECTED (safe from both CarPlay setup and OBD2 reconnection).
 *
 * Tracks state via:
 *  1. OEM CarPlay broadcast ({@code com.njda.carplay.broadcast}),
 *  2. Live USB inspection ({@link UsbManager} for Apple vendor ID 0x05AC / USB
 *     accessories) so wired cable CarPlay is detected immediately even after an
 *     app restart or OTA update when no fresh broadcast was fired, and
 *  3. The last broadcast, kept on disk, for an app restart in the middle of
 *     a session (an install kills the process and no broadcast comes after).
 *
 * The CarPlay media session is NOT a sign of a connection: the car's CarPlay
 * app keeps it linked, active and "playing" with no phone at all (seen on the
 * car, 2026-11-28, cable pulled). */
public final class CarplayState {
    private static final String TAG = CarAccess.TAG;
    private static final String ACTION = "com.njda.carplay.broadcast";
    /** Hub key: 1 while CarPlay or Android Auto is connected, else 0. */
    public static final String HUB_KEY = "car.phone_projection";
    /** Android Auto: the same OEM app (com.njda.adapter) announces it on its
     * own action, with the same "notification" extra (connected /
     * disconnected), and shows it on its own screen. Read from the adapter's
     * SX11InputManager (car, 2026-11-29). */
    private static final String ACTION_AA = "com.njda.aauto.broadcast";
    private static final String SCREEN_CLS_AA = "com.njda.adapter.view.AutoMainActivity";
    private static final String STORE_AA = "aa_connected";
    private static volatile boolean aaConnected = false;
    /** Where the last broadcast is kept across an app restart. */
    private static final String STORE = "carplay_state", STORE_CONNECTED = "connected";
    /** The cable session's iPhone, kept with the flag above: after an app
     * restart in the middle of a session nothing tells it again. */
    private static final String STORE_SESSION_SERIAL = "session_serial";
    /** The car's own CarPlay screen. */
    private static final String SCREEN_PKG = "com.njda.adapter";
    private static final String SCREEN_CLS = "com.njda.adapter.view.CarplayMainActivity";
    /** Apple Inc. USB Vendor ID (iPhone / iPad over cable CarPlay). */
    public static final int USB_VENDOR_APPLE = 0x05AC;
    // Time for CarPlay's A2DP/HFP teardown before re-enabling Bluetooth.
    private static final long REENABLE_DELAY_MS = 5000;
    // Time for Bluetooth radio to complete startup sequence after enable().
    // Prevents OBD2 reconnect attempts while radio is still powering up.
    private static final long RECONNECT_AFTER_ENABLE_MS = 2500;

    private static volatile boolean subscribed = false;
    private static volatile boolean connected = false;
    private static volatile Context appCtx = null;

    /** CarPlay must start this soon after the iPhone appeared on USB for
     * that iPhone to own the session. */
    static final long CABLE_TO_SESSION_MS = 15_000L;
    /** Serial of the Apple device seen last on USB, and when (elapsed ms). */
    private static volatile String lastCableSerial = null;
    private static volatile long lastCableAtMs = 0;
    /** The iPhone of the CarPlay session now running over the cable; null
     * when none (no session, or wireless CarPlay). Kept on disk, so an app
     * restart in the middle of the session still knows it. */
    private static volatile String sessionSerial = null;

    private CarplayState() {}

    public static boolean connected() { return isConnected(appCtx); }

    /** True when CarPlay is connected (broadcast, wired Apple USB device, or active session). */
    public static boolean isConnected(Context ctx) {
        if (connected) return true;
        Context c = ctx != null ? ctx.getApplicationContext() : appCtx;
        return hasWiredAppleUsb(c);
    }

    /** True when an Apple USB device (iPhone/iPad, VID 0x05AC) or CarPlay USB accessory is attached. */
    public static boolean hasWiredAppleUsb(Context ctx) {
        if (ctx == null) return false;
        try {
            UsbManager um = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
            if (um == null) return false;
            Map<String, UsbDevice> devs = um.getDeviceList();
            if (devs != null) {
                for (UsbDevice d : devs.values()) {
                    if (d != null && d.getVendorId() == USB_VENDOR_APPLE) return true;
                }
            }
            UsbAccessory[] accs = um.getAccessoryList();
            if (accs != null) {
                for (UsbAccessory a : accs) {
                    if (a == null) continue;
                    String m = a.getManufacturer();
                    String model = a.getModel();
                    if ((m != null && m.toLowerCase(java.util.Locale.ROOT).contains("apple"))
                            || (model != null && model.toLowerCase(java.util.Locale.ROOT).contains("carplay"))) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /** A USB serial as compared: letters, digits and '-' only, upper case.
     * The head unit reads the iPhone's serial with junk bytes after it. */
    public static String cleanSerial(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if ((ch >= '0' && ch <= '9') || (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || ch == '-') {
                sb.append(Character.toUpperCase(ch));
            }
        }
        return sb.toString();
    }

    /** The serial a CarPlay session that started at connectedAtMs belongs
     * to: the Apple device plugged in at most CABLE_TO_SESSION_MS before it,
     * else null. */
    static String sessionOwner(String cableSerial, long cableAtMs, long connectedAtMs) {
        if (cableSerial == null || cableSerial.isEmpty() || cableAtMs <= 0) return null;
        long d = connectedAtMs - cableAtMs;
        return d >= 0 && d <= CABLE_TO_SESSION_MS ? cableSerial : null;
    }

    /** The iPhones on the cable now: an Apple device still on the USB list,
     * plus the iPhone of the wired CarPlay session. On this head unit the
     * iPhone leaves the USB list 0.2 s after it is plugged in (it moves
     * behind the car's USB/CarPlay bridge chip), so the session is the one
     * that counts. Serials are cleaned (cleanSerial). */
    public static java.util.Set<String> cableIphones(Context ctx) {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (String s : appleUsbSerials(ctx)) out.add(cleanSerial(s));
        String sess = sessionSerial;
        if (connected && sess != null) out.add(sess);
        out.remove("");
        return out;
    }

    /** USB serial numbers of the attached Apple devices (an iPhone reports
     * its own unique id). The Security lock trusts only the owner's one. */
    public static java.util.Set<String> appleUsbSerials(Context ctx) {
        java.util.Set<String> out = new java.util.HashSet<>();
        if (ctx == null) return out;
        try {
            UsbManager um = (UsbManager) ctx.getApplicationContext().getSystemService(Context.USB_SERVICE);
            Map<String, UsbDevice> devs = um == null ? null : um.getDeviceList();
            if (devs == null) return out;
            for (UsbDevice d : devs.values()) {
                if (d == null || d.getVendorId() != USB_VENDOR_APPLE) continue;
                String sn = d.getSerialNumber();
                if (sn != null && !sn.trim().isEmpty()) out.add(sn.trim());
            }
        } catch (Throwable ignored) {}
        return out;
    }

    /** True while Android Auto is connected (its broadcast, kept across a restart). */
    public static boolean aaConnected() { return aaConnected; }

    /** True while a phone shows its screen on the car: CarPlay or Android Auto. */
    public static boolean phoneConnected() { return connected() || aaConnected; }

    /** The phone screen's name for the UI: the one that is connected, or
     * "CarPlay or Android Auto" when neither is (or, oddly, both). */
    public static String phoneName(Context ctx) {
        boolean cp = connected(), aa = aaConnected;
        if (cp && !aa) return ctx.getString(com.geely.drivemem.R.string.phone_carplay);
        if (aa && !cp) return ctx.getString(com.geely.drivemem.R.string.phone_android_auto);
        return ctx.getString(com.geely.drivemem.R.string.phone_either);
    }

    /** Brings the phone's screen to the front: Android Auto's when only it is
     * connected, else CarPlay's. False when it could not. */
    public static boolean openScreen(Context ctx) {
        String cls = aaConnected && !connected() ? SCREEN_CLS_AA : SCREEN_CLS;
        try {
            ctx.startActivity(new Intent()
                .setClassName(SCREEN_PKG, cls)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "carplay: open screen: " + t);
            return false;
        }
    }

    /** Subscribes to CarPlay events; idempotent. */
    public static synchronized void ensureSubscribed(Context ctx) {
        if (ctx != null) appCtx = ctx.getApplicationContext();
        if (subscribed || appCtx == null) return;
        subscribed = true;
        Context app = appCtx;
        try {
            connected = app.getSharedPreferences(STORE, Context.MODE_PRIVATE).getBoolean(STORE_CONNECTED, false);
            aaConnected = app.getSharedPreferences(STORE, Context.MODE_PRIVATE).getBoolean(STORE_AA, false);
            sessionSerial = restoredSession(connected,
                app.getSharedPreferences(STORE, Context.MODE_PRIVATE).getString(STORE_SESSION_SERIAL, null));
        } catch (Throwable ignored) {}
        try {
            app.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent intent) {
                    String n = intent.getStringExtra("notification");
                    if (!"connected".equals(n) && !"disconnected".equals(n)) return;
                    aaConnected = "connected".equals(n);
                    try {
                        app.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit().putBoolean(STORE_AA, aaConnected).apply();
                    } catch (Throwable ignored) {}
                    Log.i(TAG, "android auto: " + n);
                    com.geely.drivemem.util.CarMediaSessions.recheck();
                }
            }, new IntentFilter(ACTION_AA));
        } catch (Throwable t) { Log.w(TAG, "android auto: register: " + t); }
        Handler h = new Handler(app.getMainLooper());
        try {
            app.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent intent) {
                    String n = intent.getStringExtra("notification");
                    if ("connected".equals(n)) {
                        connected = true;
                        sessionSerial = sessionOwner(lastCableSerial, lastCableAtMs,
                            android.os.SystemClock.elapsedRealtime());
                        remember(app, true, sessionSerial);
                        Log.i(TAG, "carplay: connected" + (sessionSerial != null ? " (cable)" : ""));
                        com.geely.drivemem.util.CarMediaSessions.recheck();
                        h.postDelayed(() -> reenableBluetoothIfOff(h), REENABLE_DELAY_MS);
                    } else if ("disconnected".equals(n)) {
                        connected = false;
                        sessionSerial = null;
                        remember(app, false, null);
                        Log.i(TAG, "carplay: disconnected");
                        com.geely.drivemem.util.CarMediaSessions.recheck();
                    }
                }
            }, new IntentFilter(ACTION));
        } catch (Throwable t) { Log.w(TAG, "carplay: register: " + t); }
        try {
            // The only moment the iPhone's own serial is on the USB list.
            app.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent intent) {
                    UsbDevice d = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                    if (d == null || d.getVendorId() != USB_VENDOR_APPLE) return;
                    String sn;
                    try { sn = cleanSerial(d.getSerialNumber()); } catch (Throwable t) { sn = ""; }
                    if (sn.isEmpty()) return;
                    lastCableSerial = sn;
                    lastCableAtMs = android.os.SystemClock.elapsedRealtime();
                }
            }, new IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED));
        } catch (Throwable t) { Log.w(TAG, "carplay: usb register: " + t); }
    }

    private static void remember(Context app, boolean on, String serial) {
        try {
            android.content.SharedPreferences.Editor e =
                app.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit().putBoolean(STORE_CONNECTED, on);
            if (on && serial != null) e.putString(STORE_SESSION_SERIAL, serial);
            else e.remove(STORE_SESSION_SERIAL);
            e.apply();
        } catch (Throwable ignored) {}
    }

    /** The cable session's iPhone after an app restart: the stored one, but
     * only while the stored state says the session is still on. */
    static String restoredSession(boolean storedConnected, String storedSerial) {
        if (!storedConnected || storedSerial == null) return null;
        String s = cleanSerial(storedSerial);
        return s.isEmpty() ? null : s;
    }

    private static void reenableBluetoothIfOff(Handler h) {
        try {
            BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            if (a != null && !a.isEnabled()) {
                Log.i(TAG, "carplay: still connected, bluetooth still off -- turning it back on");
                a.enable();
                // Don't wait for Obd2Reader's own RETRY_MS (45s default).
                h.postDelayed(Obd2Reader::forceReconnectSoon, RECONNECT_AFTER_ENABLE_MS);
            }
        } catch (Throwable t) { Log.w(TAG, "carplay: re-enable bluetooth: " + t); }
    }
}
