package com.geely.modehelper;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.util.Log;

import java.util.concurrent.atomic.AtomicBoolean;

/** BT_PAIR with a PIN other than the car's 0000: shows the car's Bluetooth
 * daemon that PIN, pairs, and puts the factory PIN back, all in one go, so
 * the owner runs one broadcast instead of bt-pin-fix/apply, pair, revert.
 *
 * Why the PIN file and not only setPin(): the car answers 0000 by itself
 * before any app is asked, and a device that wants 1234 rejects that
 * (2026-09-05). With the file saying 1234 it paired (2026-11-13).
 *
 * Steps, on a worker thread:
 *   1. a device that is already bonded is left alone;
 *   2. the local root shell mounts a copy of the PIN file with the new PIN
 *      ({@link BtPinPolicy#mountCommand}); nothing under /system is written;
 *   3. Bluetooth is restarted, as the scripts do: it is not known if the
 *      daemon reads the file at each pairing or only when it starts;
 *   4. the service's own createBond + setPin path runs, and we wait up to
 *      {@link #BOND_WAIT_MS} for BONDED, or NONE after BONDING;
 *   5. the mount comes off and Bluetooth is restarted again.
 * A flag is saved before the mount, so a helper that dies half-way takes
 * the mount off when it starts again ({@link #cleanStale}). A reboot also
 * removes it. The result goes to logcat (tag ModeHelper, "btpair:"). */
final class BtPinPair {
    private BtPinPair() {}

    static final String TAG = "ModeHelper";
    static final String PREFS = "modehelper";
    static final String K_MOUNTED = "bt_pin_mounted";
    static final long BOND_WAIT_MS = 60_000;
    static final long BT_STATE_WAIT_MS = 15_000;

    private static final AtomicBoolean BUSY = new AtomicBoolean();

    /** Starts the whole pairing on its own thread. {@code pair} is the
     * service's createBond + setPin call. */
    static void start(Context app, String addr, String pin, Runnable pair) {
        if (!BUSY.compareAndSet(false, true)) {
            Log.w(TAG, "btpair: a PIN pairing is already running");
            return;
        }
        new Thread(() -> {
            try { run(app, addr, pin, pair); }
            catch (Throwable t) { Log.w(TAG, "btpair: " + t); }
            finally { BUSY.set(false); }
        }, "bt-pin-pair").start();
    }

    private static void run(Context app, String addr, String pin, Runnable pair) throws Exception {
        BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
        if (ad == null) { Log.w(TAG, "btpair: no adapter"); return; }
        if (ad.isEnabled() && ad.getRemoteDevice(addr).getBondState() == BluetoothDevice.BOND_BONDED) {
            Log.i(TAG, "btpair: " + addr + " is already paired; PIN file not changed");
            return;
        }
        LocalAdbShell adb = OemText.openAdb(app);
        if (adb == null) { Log.w(TAG, "btpair: no root shell; PIN file not changed, not pairing"); return; }

        mark(app, true);
        boolean mounted = false;
        try {
            String out = adb.execute(BtPinPolicy.mountCommand(pin));
            if (!out.contains(BtPinPolicy.MOUNTED)) {
                Log.w(TAG, "btpair: PIN file not mounted, not pairing: " + out);
                return;
            }
            mounted = true;
            Log.i(TAG, "btpair: PIN " + pin + " mounted over " + BtPinPolicy.TARGET);
            restartBluetooth(ad);
            pair.run();
            Boolean ok = waitBond(ad, addr);
            Log.i(TAG, "btpair: " + addr + " result = "
                + (ok == null ? "no answer in " + BOND_WAIT_MS / 1000 + " s" : ok ? "BONDED" : "failed"));
        } finally {
            boolean removed = unmount(app);
            Log.i(TAG, "btpair: factory PIN back = " + removed);
            if (mounted) restartBluetooth(ad);
        }
    }

    /** Takes a mount off that a helper which died half-way left behind.
     * Bluetooth is not restarted here: this runs when the helper starts,
     * which can be while driving. */
    static void cleanStale(Context app) {
        if (!app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(K_MOUNTED, false)) return;
        if (!BUSY.compareAndSet(false, true)) return;
        new Thread(() -> {
            try { Log.i(TAG, "btpair: stale PIN mount removed = " + unmount(app)); }
            catch (Throwable t) { Log.w(TAG, "btpair: stale PIN mount: " + t); }
            finally { BUSY.set(false); }
        }, "bt-pin-clean").start();
    }

    /** The flag is cleared only when the mount is really gone. ADB may have
     * closed again while we paired, so the shell is opened anew. */
    private static boolean unmount(Context app) throws Exception {
        LocalAdbShell adb = OemText.openAdb(app);
        if (adb == null) { Log.w(TAG, "btpair: no root shell to remove the PIN mount"); return false; }
        boolean ok = adb.execute(BtPinPolicy.unmountCommand()).contains(BtPinPolicy.REMOVED);
        if (ok) mark(app, false);
        return ok;
    }

    private static void mark(Context app, boolean mounted) {
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(K_MOUNTED, mounted).commit();
    }

    private static void restartBluetooth(BluetoothAdapter ad) throws InterruptedException {
        Log.i(TAG, "btpair: restarting Bluetooth");
        if (ad.isEnabled()) {
            ad.disable();
            waitState(ad, BluetoothAdapter.STATE_OFF);
        }
        ad.enable();
        waitState(ad, BluetoothAdapter.STATE_ON);
        Thread.sleep(1000);   // let the stack settle before createBond
    }

    private static void waitState(BluetoothAdapter ad, int state) throws InterruptedException {
        long until = System.currentTimeMillis() + BT_STATE_WAIT_MS;
        while (ad.getState() != state && System.currentTimeMillis() < until) Thread.sleep(250);
        if (ad.getState() != state) Log.w(TAG, "btpair: Bluetooth state " + ad.getState() + ", wanted " + state);
    }

    private static Boolean waitBond(BluetoothAdapter ad, String addr) throws InterruptedException {
        BluetoothDevice dev = ad.getRemoteDevice(addr);
        boolean sawBonding = false;
        long until = System.currentTimeMillis() + BOND_WAIT_MS;
        while (System.currentTimeMillis() < until) {
            int state = dev.getBondState();
            if (state == BluetoothDevice.BOND_BONDING) sawBonding = true;
            Boolean r = BtPinPolicy.result(state, sawBonding);
            if (r != null) return r;
            Thread.sleep(500);
        }
        return null;
    }
}
