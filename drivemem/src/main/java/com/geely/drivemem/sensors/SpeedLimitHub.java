package com.geely.drivemem.sensors;

import android.content.Context;
import android.database.Cursor;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.util.Log;

import com.geely.drivemem.car.CarActor;
import com.geely.drivemem.car.CarDb;
import com.geely.drivemem.car.EntityBus;
import com.geely.drivemem.net.Overpass;
import com.geely.drivemem.state.CarState;
import com.geely.drivemem.util.AppExecutors;
import com.geely.drivemem.util.Prefs;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

/** The speed limit of the road the car is on, from OpenStreetMap, as a hub
 * key (CLAUDE.md rule 7). The car itself gives none: its sign camera value
 * and both navigation values are empty on the owner's car.
 *
 * Nothing reads {@link #LIMIT} yet. It is here so a screen, the dashcam
 * subtitle or Home Assistant can take it later from one place.
 *
 * Privacy, the same contract as tolls, and behind the same switch
 * ({@link Prefs#getTollsEnabled}, off by default): only whole 0.5 deg
 * (~55 km) tiles are asked for, never the route. The tile is saved on the car
 * ({@link #DIR}) and the lookup runs on the car, also with no signal.
 *
 * Downloads only in Park (like tolls): the tile where the car is, and the
 * tiles of the last trip. A new area has no limit until the next stop with
 * internet. */
public final class SpeedLimitHub {
    private static final String TAG = "DriveMem";

    /** Hub key: the limit in km/h (Integer); NOT_AVAILABLE when not known. */
    public static final String LIMIT = "road.speed_limit";

    /** A fix less accurate than this does not change the value. */
    static final double MAX_ACCURACY_M = 35.0;
    /** Below this the GPS heading is noise: the value stays (a red light). */
    static final double MIN_KMH = 8.0;
    /** With no road found (a GPS jump, a ramp with no limit) the last limit
     * stays for this far. */
    static final double KEEP_M = 150.0;
    static final long TILE_TTL_MS = 30L * 24 * 60 * 60_000L;
    static final long RETRY_MS = 15 * 60_000L;
    static final int MAX_TILES_PER_PASS = 6;
    static final String DIR = "speed-limits";

    private static volatile boolean subscribed;
    private static final Executor WORKER = AppExecutors.newSerialExecutor(AppExecutors.net());
    private static final Map<String, Long> lastTry = new ConcurrentHashMap<>();
    /** The tile the car is in, and its index once loaded (null while none). */
    private static volatile String indexTile;
    private static volatile SpeedLimitIndex index;
    // Car thread only (EntityBus listeners run there).
    private static final Tracker TRACKER = new Tracker();
    private static int published = -1;

    private SpeedLimitHub() {}

    /** Gives a limit for a place, or 0. */
    interface Lookup { int limitAt(double lat, double lon, double bearingDeg); }

    /** Turns fixes into one steady limit. Pure, so it is tested on the PC. */
    static final class Tracker {
        private int limit;
        private double lat, lon;

        /** The limit to show after this fix, or 0 for none. */
        int update(Lookup lookup, double fixLat, double fixLon, double kmh, double bearing, double accuracyM) {
            if (!(accuracyM <= MAX_ACCURACY_M)) return limit;
            if (!(kmh >= MIN_KMH)) return limit;
            int found = lookup == null ? 0 : lookup.limitAt(fixLat, fixLon, bearing);
            if (found > 0) {
                limit = found;
                lat = fixLat;
                lon = fixLon;
                return found;
            }
            if (limit > 0 && LocationHub.distanceM(lat, lon, fixLat, fixLon) <= KEEP_M) return limit;
            limit = 0;
            return 0;
        }

        void reset() { limit = 0; }
    }

    public static synchronized void ensureSubscribed(Context ctx) {
        if (subscribed || ctx == null) return;
        subscribed = true;
        final Context app = ctx.getApplicationContext();

        EntityBus.subscribe(LocationHub.FIX, (key, reading) -> onFix(app, reading));
        CarState.addListener(parked -> { if (parked) scheduleDownload(app); });
        try {
            ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                cm.registerNetworkCallback(
                    new android.net.NetworkRequest.Builder()
                        .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build(),
                    new ConnectivityManager.NetworkCallback() {
                        @Override public void onAvailable(android.net.Network network) {
                            scheduleDownload(app);
                        }
                    });
            }
        } catch (Throwable ignored) {}
        if (CarState.isParked()) scheduleDownload(app);
    }

    private static void onFix(Context app, CarActor.Reading reading) {
        if (!Prefs.getTollsEnabled(app)) {
            TRACKER.reset();
            publish(0);
            return;
        }
        if (reading.status != CarActor.Reading.Status.OK || !(reading.value instanceof LocationHub.Fix)) return;
        LocationHub.Fix fix = (LocationHub.Fix) reading.value;
        String tk = TollMatcher.tileKey(fix.lat, fix.lon);
        if (!tk.equals(indexTile)) {
            indexTile = tk;
            index = null;
            WORKER.execute(() -> load(app, tk));
        }
        SpeedLimitIndex idx = index;
        publish(TRACKER.update(idx == null ? null : idx::limitAt,
            fix.lat, fix.lon, fix.speedKmh, fix.bearing, fix.accuracyM));
    }

    private static void publish(int limit) {
        if (limit == published) return;
        published = limit;
        CarActor a = CarActor.get();
        if (a == null) return;
        a.injectReading(LIMIT, limit > 0 ? CarActor.Reading.ok(limit) : CarActor.Reading.NOT_AVAILABLE);
    }

    static File tileFile(Context app, String tk) {
        return new File(new File(app.getFilesDir(), DIR), "tile_" + tk.replace(',', '_') + ".bin");
    }

    private static void load(Context app, String tk) {
        File f = tileFile(app, tk);
        if (!f.isFile()) return;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f), 64 * 1024))) {
            SpeedLimitIndex idx = SpeedLimitIndex.read(in);
            if (tk.equals(indexTile)) index = idx;
        } catch (Throwable t) {
            Log.w(TAG, "speed limit: bad tile file " + f.getName() + ": " + t);
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    /** Downloads missing or old tiles, in Park with internet, when allowed. */
    static void scheduleDownload(Context app) {
        WORKER.execute(() -> {
            try {
                downloadDue(app);
            } catch (Throwable t) {
                Log.w(TAG, "speed limit: download: " + t);
            }
        });
    }

    private static void downloadDue(Context app) {
        if (!Prefs.getTollsEnabled(app) || !CarState.isParked() || !hasNetwork(app)) return;
        Set<String> tiles = new LinkedHashSet<>();
        LocationHub.Fix here = LocationHub.get(app);
        if (here != null) tiles.add(TollMatcher.tileKey(here.lat, here.lon));
        try (Cursor c = CarDb.get(app).db().rawQuery(
                "SELECT lat, lon FROM trip_point WHERE trip_id = (SELECT MAX(trip_id) FROM trip_point)", null)) {
            while (c.moveToNext()) tiles.add(TollMatcher.tileKey(c.getDouble(0), c.getDouble(1)));
        } catch (Throwable t) {
            Log.w(TAG, "speed limit: last trip tiles: " + t);
        }
        long now = System.currentTimeMillis();
        int asked = 0;
        for (String tk : tiles) {
            if (asked >= MAX_TILES_PER_PASS) break;
            File f = tileFile(app, tk);
            if (f.isFile() && now - f.lastModified() < TILE_TTL_MS) continue;
            Long tried = lastTry.get(tk);
            if (tried != null && now - tried < RETRY_MS) continue;
            lastTry.put(tk, now);
            if (asked > 0) {
                try { Thread.sleep(1_000); } catch (InterruptedException e) { return; }
            }
            asked++;
            download(app, tk, f);
        }
    }

    private static void download(Context app, String tk, File f) {
        SpeedLimitIndex[] got = new SpeedLimitIndex[1];
        String err = Overpass.post(SpeedLimitIndex.overpassQuery(tk), 90_000, in -> {
            SpeedLimitIndex.Builder b = new SpeedLimitIndex.Builder();
            OverpassWays.read(new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8), 64 * 1024), b);
            got[0] = b.build();
        });
        if (err != null || got[0] == null) {
            Log.w(TAG, "speed limit: tile " + tk + " not downloaded: " + err);
            return;
        }
        File dir = f.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) return;
        File tmp = new File(f.getPath() + ".tmp");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp), 64 * 1024))) {
            got[0].write(out);
        } catch (Throwable t) {
            Log.w(TAG, "speed limit: save " + tk + ": " + t);
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return;
        }
        if (!tmp.renameTo(f)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return;
        }
        if (tk.equals(indexTile)) index = got[0];
        Log.i(TAG, "speed limit: tile " + tk + " ways=" + got[0].wayCount() + " points=" + got[0].pointCount());
    }

    private static boolean hasNetwork(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            NetworkInfo ni = cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Throwable t) { return false; }
    }
}
