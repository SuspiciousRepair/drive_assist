package com.geely.drivemem.sensors;

import android.content.Context;
import android.database.Cursor;
import android.net.ConnectivityManager;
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
 * Read by ClusterText (the limit and the road's name in the cluster's song
 * line). Kept in the hub so a screen, the dashcam subtitle or Home
 * Assistant can take it later from one place.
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
    /** Hub key: the name (or number) of that road (String); NOT_AVAILABLE
     * when no limit is known or the road has neither. */
    public static final String NAME = "road.name";

    /** A fix less accurate than this does not change the value. */
    static final double MAX_ACCURACY_M = 35.0;
    /** Below this the GPS heading is noise: the value stays (a red light). */
    static final double MIN_KMH = 8.0;
    /** With no road found (a GPS jump, a ramp with no limit) the last limit
     * stays for this far, while the car keeps going the same way. */
    static final double KEEP_M = 150.0;
    /** A turn of more than this since the last match drops the kept limit at
     * once: the car left that road (a turn at a T onto a street with no
     * limit kept the old street's limit and name for up to KEEP_M). */
    static final double KEEP_TURN_DEG = 45.0;
    /** The road is looked up where the car will be this many seconds on
     * (speed x time along the heading), not at the fix: a fix is up to ~4 s
     * old when it is read, so right after a turn at a T it still lay on the
     * other arm's side and the wrong street showed. */
    static final double LOOK_AHEAD_S = 2.0;
    static final long TILE_TTL_MS = Overpass.TILE_TTL_MS;
    /** A tile file not downloaded again for this long is deleted: the car
     * was not there any more. */
    static final long TILE_PRUNE_MS = 3 * TILE_TTL_MS;
    static final long RETRY_MS = 15 * 60_000L;
    static final int MAX_TILES_PER_PASS = 6;
    static final String DIR = "speed-limits";

    private static volatile boolean subscribed;
    private static final Executor WORKER = AppExecutors.newSerialExecutor(AppExecutors.net());
    /** Tile files are read here, not behind a download that can take minutes. */
    private static final Executor LOADER = AppExecutors.newSerialExecutor(AppExecutors.io());
    private static final Map<String, Long> lastTry = new ConcurrentHashMap<>();
    /** The tile the car is in, and its index once loaded. The index of the
     * tile before stays in use until then, and is kept: a road along a tile
     * line goes from one to the other and back. */
    private static volatile String indexTile;
    private static volatile SpeedLimitIndex index;
    private static String prevTile;            // guarded by SpeedLimitHub.class
    private static SpeedLimitIndex prevIndex;  // guarded by SpeedLimitHub.class
    // Car thread only (EntityBus listeners run there).
    private static final Tracker TRACKER = new Tracker();
    private static int published = -1;
    private static String publishedName = "";

    private SpeedLimitHub() {}

    /** Gives a limit for a place, or 0. */
    interface Lookup {
        int limitAt(double lat, double lon, double bearingDeg);
        /** The name of the road limitAt picks, or null. */
        default String nameAt(double lat, double lon, double bearingDeg) { return null; }
    }

    /** Turns fixes into one steady limit. Pure, so it is tested on the PC. */
    static final class Tracker {
        private int limit;
        private String name;
        private double lat, lon, bearing;
        // Another road that won one fix; it must win the next one too.
        private int nextLimit;
        private String nextName;

        /** The name of the road of the limit shown, or null. */
        String name() { return limit > 0 ? name : null; }

        /** The limit to show after this fix, or 0 for none. */
        int update(Lookup lookup, double fixLat, double fixLon, double kmh, double bearing, double accuracyM) {
            if (!(accuracyM <= MAX_ACCURACY_M)) {
                // A poor fix changes nothing, but it does not keep an old
                // limit for any distance either (a tunnel, tall buildings).
                if (limit > 0 && LocationHub.distanceM(lat, lon, fixLat, fixLon) > KEEP_M) reset();
                return limit;
            }
            if (!(kmh >= MIN_KMH)) return limit;
            // Ahead first; the fix itself when nothing is there (a road's end).
            double[] ahead = ahead(fixLat, fixLon, kmh, bearing);
            double atLat = ahead[0], atLon = ahead[1];
            int found = lookup == null ? 0 : lookup.limitAt(atLat, atLon, bearing);
            if (found == 0 && lookup != null) {
                atLat = fixLat;
                atLon = fixLon;
                found = lookup.limitAt(atLat, atLon, bearing);
            }
            if (found > 0) {
                String foundName = lookup.nameAt(atLat, atLon, bearing);
                boolean same = found == limit && java.util.Objects.equals(foundName, name);
                // Another road while one is shown: it must win two fixes in
                // a row. Two carriageways side by side, 20 m apart, each
                // win a fix now and then; that made the limit flap.
                if (limit > 0 && !same
                        && !(found == nextLimit && java.util.Objects.equals(foundName, nextName))) {
                    nextLimit = found;
                    nextName = foundName;
                    return limit;
                }
                nextLimit = 0;
                nextName = null;
                limit = found;
                name = foundName;
                lat = fixLat;
                lon = fixLon;
                this.bearing = bearing;
                return found;
            }
            nextLimit = 0;
            nextName = null;
            if (limit > 0 && LocationHub.distanceM(lat, lon, fixLat, fixLon) <= KEEP_M
                    && !turned(this.bearing, bearing)) return limit;
            limit = 0;
            return 0;
        }

        void reset() { limit = 0; name = null; nextLimit = 0; nextName = null; }

        /** The place LOOK_AHEAD_S on at this speed and heading; the fix
         * itself when the heading is not known. */
        static double[] ahead(double lat, double lon, double kmh, double bearing) {
            if (Double.isNaN(bearing) || Double.isNaN(kmh)) return new double[] {lat, lon};
            double m = kmh / 3.6 * LOOK_AHEAD_S;
            double b = Math.toRadians(bearing);
            double dLat = m * Math.cos(b) / 111_320.0;
            double dLon = m * Math.sin(b) / (111_320.0 * Math.cos(Math.toRadians(lat)));
            return new double[] {lat + dLat, lon + dLon};
        }

        /** True when the heading moved more than KEEP_TURN_DEG; unknown
         * headings count as no turn. */
        static boolean turned(double from, double to) {
            if (Double.isNaN(from) || Double.isNaN(to)) return false;
            double diff = Math.abs(((to - from) % 360 + 540) % 360 - 180);
            return diff > KEEP_TURN_DEG;
        }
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
            publish(0, null);
            return;
        }
        if (reading.status != CarActor.Reading.Status.OK || !(reading.value instanceof LocationHub.Fix)) {
            // No fix for 10 s (LocationHub): a tunnel, a garage. The limit
            // of the road before is not shown for the whole of it.
            TRACKER.reset();
            publish(0, null);
            return;
        }
        LocationHub.Fix fix = (LocationHub.Fix) reading.value;
        String tk = TollMatcher.tileKey(fix.lat, fix.lon);
        if (!tk.equals(indexTile)) {
            synchronized (SpeedLimitHub.class) {
                String wasTile = indexTile;
                SpeedLimitIndex wasIndex = index;
                indexTile = tk;
                if (tk.equals(prevTile) && prevIndex != null) index = prevIndex;   // back over the line
                else LOADER.execute(() -> load(app, tk));                          // the old one serves until it is read
                if (wasIndex != null) { prevTile = wasTile; prevIndex = wasIndex; }
            }
        }
        final SpeedLimitIndex idx = index;
        Lookup lookup = idx == null ? null : new Lookup() {
            // limitAt then nameAt for the same place: one search, not two.
            private double mLat = Double.NaN, mLon, mBearing;
            private long m;
            private long match(double la, double lo, double b) {
                if (la != mLat || lo != mLon || Double.compare(b, mBearing) != 0) {
                    m = idx.matchAt(la, lo, b);
                    mLat = la; mLon = lo; mBearing = b;
                }
                return m;
            }
            @Override public int limitAt(double la, double lo, double b) { return SpeedLimitIndex.limitOf(match(la, lo, b)); }
            @Override public String nameAt(double la, double lo, double b) { return idx.nameOf(match(la, lo, b)); }
        };
        int limit = TRACKER.update(lookup, fix.lat, fix.lon, fix.speedKmh, fix.bearing, fix.accuracyM);
        publish(limit, TRACKER.name());
    }

    private static void publish(int limit, String name) {
        CarActor a = CarActor.get();
        // The name first: a reader of the limit then finds its road's name.
        if (!java.util.Objects.equals(name, publishedName)) {
            publishedName = name;
            if (a != null) a.injectReading(NAME, name != null ? CarActor.Reading.ok(name) : CarActor.Reading.NOT_AVAILABLE);
        }
        if (limit != published) {
            published = limit;
            if (a != null) a.injectReading(LIMIT, limit > 0 ? CarActor.Reading.ok(limit) : CarActor.Reading.NOT_AVAILABLE);
        }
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
            // A broken file (or one of an older format): get it again at
            // once, not at the next stop. Downloads still wait for Park.
            scheduleDownload(app);
        }
    }

    /** Downloads missing or old tiles, in Park with internet, when allowed.
     * Also for Config, when the switch goes on. */
    public static void scheduleDownload(Context ctx) {
        final Context app = ctx.getApplicationContext();
        WORKER.execute(() -> {
            try {
                downloadDue(app);
            } catch (Throwable t) {
                Log.w(TAG, "speed limit: download: " + t);
            }
        });
    }

    private static boolean mayDownload(Context app) {
        return Prefs.getTollsEnabled(app) && CarState.isParked() && Overpass.hasNetwork(app);
    }

    private static void downloadDue(Context app) {
        if (!mayDownload(app)) return;
        prune(app);
        Set<String> tiles = new LinkedHashSet<>();
        LocationHub.Fix here = LocationHub.get(app);
        if (here != null) tiles.add(TollMatcher.tileKey(here.lat, here.lon));
        try (Cursor c = CarDb.get(app).db().rawQuery(
                // The trip just driven has no id until it is saved, after the Park grace.
                "SELECT lat, lon FROM trip_point WHERE trip_id IS NULL"
                    + " OR trip_id = (SELECT MAX(trip_id) FROM trip_point)", null)) {
            while (c.moveToNext()) tiles.add(TollMatcher.tileKey(c.getDouble(0), c.getDouble(1)));
        } catch (Throwable t) {
            Log.w(TAG, "speed limit: last trip tiles: " + t);
        }
        long now = System.currentTimeMillis();
        int asked = 0;
        for (String tk : tiles) {
            // Each tile can take minutes: the car may have left Park since the last one.
            if (asked >= MAX_TILES_PER_PASS || !mayDownload(app)) break;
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

    /** Deletes tile files that were not downloaded again for TILE_PRUNE_MS. */
    private static void prune(Context app) {
        File[] fs = new File(app.getFilesDir(), DIR).listFiles();
        if (fs == null) return;
        long now = System.currentTimeMillis();
        for (File f : fs) {
            //noinspection ResultOfMethodCallIgnored
            if (f.isFile() && now - f.lastModified() > TILE_PRUNE_MS) f.delete();
        }
    }
}
