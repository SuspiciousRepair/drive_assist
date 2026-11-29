package com.geely.drivemem.sync;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.geely.drivemem.car.CarDb;
import com.geely.drivemem.car.EntityBus;
import com.geely.drivemem.net.MqttReporter;
import com.geely.drivemem.net.NetGate;
import com.geely.drivemem.state.CarDiary;
import com.geely.drivemem.state.CarState;
import com.geely.drivemem.state.TripSession;
import com.geely.drivemem.util.AppExecutors;
import com.geely.drivemem.util.Prefs;
import com.geely.drivemem.web.PhoneServer;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Coordinates automatic & manual DriveSync v1 runs against the user's configured
 * DriveCompanion server, executing strictly sequentially on {@link AppExecutors#net()}.
 */
public final class DriveSyncManager {
    private static final String TAG = "DriveSync";
    private static final long PERIODIC_INTERVAL_MS = 5 * 60_000L;
    private static final long MIN_EVENT_GAP_MS = 10_000L;
    private static final int MAX_LOG_LINES = 40;

    public interface Listener {
        void onSyncStateChanged();
    }

    public interface TestCallback {
        void onResult(boolean ok, String detail);
    }

    private static final Executor WORKER = AppExecutors.newSerialExecutor(AppExecutors.net());
    private static final NetGate GATE = new NetGate(15_000L, 15 * 60_000L);
    private static final DriveSyncTransport TRANSPORT = new HttpDriveSyncTransport();
    private static final CopyOnWriteArrayList<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static final Deque<String> LOG_LINES = new ArrayDeque<>();
    private static final Object LOG_LOCK = new Object();

    private static volatile boolean subscribed;
    private static volatile boolean syncing;
    private static volatile long lastAttemptAtMs;
    private static volatile long lastSyncOkMs;
    private static volatile boolean lastAttemptOk;
    private static volatile String lastErrorDetail;
    private static volatile String lastServerId;
    private static volatile long lastCommittedSeq;
    private static volatile int lastChangesSent;
    private static volatile int lastInboxApplied;
    private static ScheduledExecutorService ticker;

    private DriveSyncManager() {}

    /** Registers event triggers and periodic sync scheduler once on main-process startup. */
    public static synchronized void ensureSubscribed(Context ctx) {
        if (subscribed || ctx == null) {
            return;
        }
        subscribed = true;
        final Context app = ctx.getApplicationContext();

        EntityBus.Listener syncTrigger = (key, reading) -> triggerAsync(app, false, key);
        EntityBus.subscribe("trip.completed", syncTrigger);
        EntityBus.subscribe(TripSession.CHANGED, syncTrigger);
        EntityBus.subscribe("charge.completed", syncTrigger);
        EntityBus.subscribe("charge.cost_updated", syncTrigger);
        EntityBus.subscribe("charge.dismissed", syncTrigger);
        EntityBus.subscribe(CarDiary.EVENT_CHANGED, syncTrigger);
        CarState.addListener(parked -> {
            if (parked) {
                triggerAsync(app, false, "parked");
            }
        });

        ticker = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "drive-sync-timer");
            t.setDaemon(true);
            return t;
        });
        ticker.scheduleWithFixedDelay(
            () -> triggerAsync(app, false, "periodic"),
            15_000L, PERIODIC_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    /** Returns the configured or auto-derived vehicle ID (`[A-Za-z0-9._-]{1,64}`). */
    public static String resolvedVehicleId(Context ctx) {
        String custom = ctx != null ? Prefs.getSyncVehicleId(ctx) : "";
        if (custom != null && !custom.trim().isEmpty()) {
            return DriveSyncProtocol.sanitizeVehicleId(custom);
        }
        return DriveSyncProtocol.sanitizeVehicleId("ex2-" + MqttReporter.getClientSuffix());
    }

    /** Re-evaluates PhoneServer policy and starts an immediate sync if enabled. */
    public static void onConfigChanged(Context ctx) {
        if (ctx == null) {
            return;
        }
        Context app = ctx.getApplicationContext();
        GATE.reset();
        PhoneServer.ensure(app);
        if (Prefs.isDriveCompanionEnabled(app)) {
            syncNow(app);
        } else {
            notifyListeners();
        }
    }

    /** Resets backoff and schedules an immediate sync cycle. */
    public static void syncNow(Context ctx) {
        if (ctx == null) {
            return;
        }
        GATE.reset();
        triggerAsync(ctx.getApplicationContext(), true, "manual");
    }

    /** Tests connectivity via `GET /v1/vehicles/{id}/sync` and posts result to the main thread. */
    public static void testConnect(Context ctx, TestCallback cb) {
        if (ctx == null || cb == null) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        final String url = Prefs.getSyncServerUrl(app);
        final String token = Prefs.getSyncApiToken(app);
        final String vid = resolvedVehicleId(app);
        final Handler main = new Handler(Looper.getMainLooper());
        WORKER.execute(() -> {
            try {
                DriveSyncProtocol.HandshakeResponse hs = DriveSyncEngine.testHandshake(
                    url, vid, token, TRANSPORT);
                String server = (hs.serverId != null && !hs.serverId.isEmpty())
                    ? hs.serverId : "DriveCompanion";
                String detail = server + " (seq " + hs.committedSeq + ")";
                appendLog("TEST OK: " + detail);
                main.post(() -> cb.onResult(true, detail));
            } catch (Throwable t) {
                String msg = t.getMessage() != null ? t.getMessage() : t.toString();
                appendLog("TEST FAIL: " + msg);
                main.post(() -> cb.onResult(false, msg));
            }
        });
    }

    public static void subscribe(Listener l) {
        if (l != null) {
            LISTENERS.addIfAbsent(l);
        }
    }

    public static void unsubscribe(Listener l) {
        if (l != null) {
            LISTENERS.remove(l);
        }
    }

    public static boolean isSyncing() {
        return syncing;
    }

    public static long lastAttemptAtMs() {
        return lastAttemptAtMs;
    }

    public static long lastSyncOkMs() {
        return lastSyncOkMs;
    }

    public static boolean lastAttemptOk() {
        return lastAttemptOk;
    }

    public static String lastErrorDetail() {
        return lastErrorDetail;
    }

    public static String lastServerId() {
        return lastServerId;
    }

    public static long lastCommittedSeq() {
        return lastCommittedSeq;
    }

    public static int lastChangesSent() {
        return lastChangesSent;
    }

    public static int lastInboxApplied() {
        return lastInboxApplied;
    }

    public static List<String> recentLog() {
        synchronized (LOG_LOCK) {
            return new ArrayList<>(LOG_LINES);
        }
    }

    private static void triggerAsync(Context app, boolean force, String reason) {
        if (app == null || !Prefs.isDriveCompanionEnabled(app)) {
            return;
        }
        WORKER.execute(() -> runOnce(app, force, reason));
    }

    private static void runOnce(Context app, boolean force, String reason) {
        if (!Prefs.isDriveCompanionEnabled(app)) {
            return;
        }
        long now = System.currentTimeMillis();
        if (!force && lastAttemptOk && (now - lastAttemptAtMs) < MIN_EVENT_GAP_MS
                && !hasPendingChanges(app)) {
            return;
        }
        boolean netReady = isNetworkConnected(app);
        if (!force && !GATE.canAttempt(now, netReady)) {
            return;
        }
        if (force && !netReady) {
            lastAttemptAtMs = now;
            lastAttemptOk = false;
            lastErrorDetail = "No active network";
            appendLog("SYNC SKIP (" + reason + "): no network");
            notifyListeners();
            return;
        }

        syncing = true;
        notifyListeners();
        try {
            String url = Prefs.getSyncServerUrl(app);
            String token = Prefs.getSyncApiToken(app);
            String vid = resolvedVehicleId(app);
            DriveSyncStore store = new AndroidDriveSyncStore(app);
            DriveSyncEngine.SyncOutcome out = DriveSyncEngine.syncOnce(
                url, vid, token, store, TRANSPORT, now);

            lastAttemptAtMs = System.currentTimeMillis();
            lastAttemptOk = out.ok;
            lastCommittedSeq = out.committedSeq;
            if (out.serverId != null && !out.serverId.isEmpty()) {
                lastServerId = out.serverId;
            }
            if (out.ok) {
                GATE.recordSuccess(lastAttemptAtMs);
                lastSyncOkMs = lastAttemptAtMs;
                lastErrorDetail = null;
                lastChangesSent = out.changesSent;
                lastInboxApplied = out.inboxApplied;
                appendLog(String.format(Locale.US,
                    "SYNC OK (%s): seq=%d batches=%d changes=%d blobs=%d inbox=%d",
                    reason, out.committedSeq, out.batchesSent, out.changesSent,
                    out.blobsUploaded, out.inboxApplied));
            } else {
                GATE.recordFailure(lastAttemptAtMs);
                lastErrorDetail = out.errorDetail;
                appendLog("SYNC FAIL (" + reason + "): " + out.errorDetail);
                Log.w(TAG, "sync fail (" + reason + "): " + out.errorDetail);
            }
        } catch (Throwable t) {
            long errNow = System.currentTimeMillis();
            GATE.recordFailure(errNow);
            lastAttemptAtMs = errNow;
            lastAttemptOk = false;
            lastErrorDetail = t.getMessage() != null ? t.getMessage() : t.toString();
            appendLog("SYNC ERROR (" + reason + "): " + lastErrorDetail);
            Log.w(TAG, "sync error (" + reason + "): " + t);
        } finally {
            syncing = false;
            notifyListeners();
        }
    }

    private static boolean hasPendingChanges(Context app) {
        try {
            AndroidDriveSyncStore store = new AndroidDriveSyncStore(app);
            DriveSyncStore.SyncMeta meta = store.readSyncMeta();
            if (!meta.pendingAckIds.isEmpty()) {
                return true;
            }
            try (android.database.Cursor c = CarDb.get(app).db().rawQuery(
                    "SELECT 1 FROM sync_change WHERE seq > ? LIMIT 1",
                    new String[]{String.valueOf(meta.lastCommittedSeq)})) {
                return c.moveToFirst();
            }
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static boolean isNetworkConnected(Context ctx) {
        try {
            ConnectivityManager cm =
                (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return false;
            }
            NetworkInfo info = cm.getActiveNetworkInfo();
            return info != null && info.isConnected();
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static void appendLog(String msg) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        synchronized (LOG_LOCK) {
            LOG_LINES.addFirst(ts + " " + msg);
            while (LOG_LINES.size() > MAX_LOG_LINES) {
                LOG_LINES.removeLast();
            }
        }
    }

    private static void notifyListeners() {
        for (Listener l : LISTENERS) {
            try {
                l.onSyncStateChanged();
            } catch (Throwable ignored) {
                // ignore listener failure
            }
        }
    }
}
