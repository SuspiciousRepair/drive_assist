package com.geely.drivemem.state;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.ConnectivityManager;
import android.util.Log;

import com.geely.drivemem.car.CarActor;
import com.geely.drivemem.car.CarDb;
import com.geely.drivemem.car.EntityBus;
import com.geely.drivemem.car.SyncJournal;
import com.geely.drivemem.sensors.LocationHub;
import com.geely.drivemem.sensors.TollMatcher;
import com.geely.drivemem.util.AppExecutors;
import com.geely.drivemem.util.Prefs;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/** Privacy-first, offline-capable automatic toll tracker and historical trip
 * backfill engine.
 *
 * Privacy contract:
 * - Strictly opt-in ({@link Prefs#getTollsEnabled(Context)} defaults to false).
 * - Never sends exact routes, start/end points, or home location to OpenStreetMap;
 *   Overpass queries ONLY use snapped coarse 0.5 deg (~55 km) tiles.
 *
 * Offline resilience:
 * - While driving (even with zero cellular signal), matches GPS fixes live
 *   against the local SQLite {@code toll_booth} cache.
 * - When driving through a brand-new area with no cellular signal, GPS points
 *   are saved locally in {@code trip_point}; the next time the car is parked
 *   with Wi-Fi/cellular, the missing coarse tile(s) are fetched automatically
 *   and un-scanned trips are backfilled. */
public final class TollTracker {
    private static final String TAG = "DriveMem";
    private static final long TILE_TTL_MS = com.geely.drivemem.net.Overpass.TILE_TTL_MS;
    private static final long OVERPASS_GAP_MS = 1_000L;

    private static volatile boolean subscribed;
    private static final Executor WORKER = AppExecutors.newSerialExecutor(AppExecutors.io());
    private static final AtomicBoolean SCANNING = new AtomicBoolean(false);
    private static volatile int scanDone = 0;
    private static volatile int scanTotal = 0;
    private static volatile String lastError = "";
    private static final List<ProgressCallback> activeProgress = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static final List<ScanCallback> activeCallbacks = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static volatile TollMatcher.SpatialIndex liveIndex = new TollMatcher.SpatialIndex(Collections.emptyList());
    private static volatile TollMatcher.Runner liveRunner;
    // Live Free Flow hits buffered until trip end so consecutive corridor gantries
    // collapse cleanly into one drop-off passage (fallback when trip_point is empty).
    private static final List<TollMatcher.Hit> liveFreeFlowHits = new java.util.concurrent.CopyOnWriteArrayList<>();

    private TollTracker() {}

    /** One recorded toll passage row for UI display & editing. */
    public static final class Passage {
        public final long id;
        public final Long tripId;
        public final Long boothId;
        public final long tsMs;
        public final double lat;
        public final double lon;
        public final Double speedKmh;
        public final String boothName;
        public final String boothKind;
        public final Double cost;
        public final String source;

        public Passage(long id, Long tripId, Long boothId, long tsMs, double lat, double lon,
                       Double speedKmh, String boothName, String boothKind, Double cost, String source) {
            this.id = id; this.tripId = tripId; this.boothId = boothId;
            this.tsMs = tsMs; this.lat = lat; this.lon = lon; this.speedKmh = speedKmh;
            this.boothName = boothName; this.boothKind = boothKind; this.cost = cost; this.source = source;
        }
    }

    /** Per-trip aggregate for DailyStatsView's compact drive-card pill. */
    public static final class TripSummary {
        public int count;
        public double totalCost;
        public int unpricedCount;
    }

    /** Result of an install/historical backfill or offline catch-up scan. */
    public static final class ScanResult {
        public final boolean ran;
        public final boolean offline;
        public final int tilesFetched;
        public final int tilesFailed;
        public final int boothsCached;
        public final int tripsScanned;
        public final int passagesAdded;

        public ScanResult(boolean ran, boolean offline, int tilesFetched, int tilesFailed,
                          int boothsCached, int tripsScanned, int passagesAdded) {
            this.ran = ran; this.offline = offline;
            this.tilesFetched = tilesFetched; this.tilesFailed = tilesFailed;
            this.boothsCached = boothsCached; this.tripsScanned = tripsScanned;
            this.passagesAdded = passagesAdded;
        }
    }

    public interface ScanCallback { void onDone(ScanResult r); }
    public interface ProgressCallback { void onProgress(int done, int total); }

    public static synchronized void ensureSubscribed(Context ctx) {
        if (subscribed || ctx == null) return;
        subscribed = true;
        Context app = ctx.getApplicationContext();

        WORKER.execute(() -> reloadIndex(app));

        // Auto-retry offline/pending scans whenever any internet network comes up while parked.
        try {
            ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                cm.registerNetworkCallback(
                    new android.net.NetworkRequest.Builder()
                        .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build(),
                    new ConnectivityManager.NetworkCallback() {
                        @Override public void onAvailable(android.net.Network network) {
                            scheduleBackfillIfDue(app);
                        }
                    });
            }
        } catch (Throwable ignored) {}

        // Offline live matching on GPS fixes while driving (opt-in only).
        EntityBus.subscribe(LocationHub.FIX, (key, reading) -> {
            if (reading.status != CarActor.Reading.Status.OK || !(reading.value instanceof LocationHub.Fix)) return;
            if (!Prefs.getTollsEnabled(app) || CarState.isParked()) return;
            TollMatcher.Runner runner = liveRunner;
            if (runner == null || liveIndex.isEmpty()) return;
            LocationHub.Fix fix = (LocationHub.Fix) reading.value;
            if (fix.accuracyM > 35f) return;
            List<TollMatcher.Hit> hits = runner.onPoint(System.currentTimeMillis(), fix.lat, fix.lon, fix.speedKmh);
            if (hits.isEmpty()) return;
            boolean insertedLive = false;
            for (TollMatcher.Hit h : hits) {
                if (TollMatcher.KIND_FREE_FLOW.equals(h.booth.kind)) {
                    // Defer Free Flow until trip end so consecutive corridor sensors
                    // collapse cleanly into a single drop-off passage.
                    liveFreeFlowHits.add(h);
                } else {
                    insertedLive = true;
                    CarDb.get(app).write(() -> insertPassageIfNew(CarDb.get(app).db(), null, h, "auto_live"));
                }
            }
            if (insertedLive) {
                EntityBus.publish("toll.changed", CarActor.Reading.ok(System.currentTimeMillis()));
            }
        });

        // Entering Park: reset live runner and catch up any offline trips once network is up.
        CarState.addListener(parked -> {
            TollMatcher.Runner r = liveRunner;
            if (parked) {
                if (r != null) r.resetTrack();
                scheduleBackfillIfDue(app);
            }
        });

        if (CarState.isParked()) scheduleBackfillIfDue(app);
    }

    /** Called on CarDb's writer thread inside TripSession.finalizeTrip after claiming trip_points. */
    public static void onTripFinalized(Context ctx, long tripId, long startMs, long endMs) {
        if (ctx == null || tripId <= 0) return;
        Context app = ctx.getApplicationContext();
        List<TollMatcher.Hit> bufferedFf = new ArrayList<>(liveFreeFlowHits);
        liveFreeFlowHits.clear();
        try {
            SQLiteDatabase db = CarDb.get(app).db();
            db.execSQL(CarDb.CLAIM_TOLL_PASSAGES_SQL, new Object[]{tripId, startMs, endMs});
            if (Prefs.getTollsEnabled(app)) {
                int added = 0;
                // Authoritative offline pass using already-cached booths (collapses Free Flow corridors).
                TollMatcher.SpatialIndex idx = liveIndex;
                if (idx != null && !idx.isEmpty()) {
                    added += matchTripInDb(db, idx, tripId, "auto_live");
                }
                // Fallback for users with Trip routes disabled: collapse buffered live Free Flow hits.
                if (!bufferedFf.isEmpty()) {
                    List<TollMatcher.Hit> collapsed = TollMatcher.collapseFreeFlowCorridors(bufferedFf);
                    for (TollMatcher.Hit h : collapsed) {
                        if (h.tsMs >= startMs && h.tsMs <= endMs && insertPassageIfNew(db, tripId, h, "auto_live")) {
                            added++;
                        }
                    }
                }
                if (added > 0) EntityBus.publish("toll.changed", CarActor.Reading.ok(tripId));
            }
        } catch (Throwable t) {
            Log.w(TAG, "tolls: onTripFinalized: " + t);
        }
        // If this trip visited any un-fetched 0.5 deg tile (e.g. offline mountain highway),
        // catch up automatically once parked with Wi-Fi / cellular.
        scheduleBackfillIfDue(app);
    }

    /** Schedules an automatic background backfill if opted in, parked, and un-scanned trips exist. */
    public static void scheduleBackfillIfDue(Context ctx) {
        if (ctx == null || !Prefs.getTollsEnabled(ctx) || !CarState.isParked()) return;
        Context app = ctx.getApplicationContext();
        scanPastTripsAsync(app, false, null);
    }

    public static boolean isScanning() { return SCANNING.get(); }
    public static int currentScanDone() { return scanDone; }
    public static int currentScanTotal() { return scanTotal; }
    public static String lastError() { return lastError; }

    /** Attaches UI progress/completion listeners to an already-running scan, if any. */
    public static void attachIfScanning(ProgressCallback progress, ScanCallback cb) {
        if (!SCANNING.get()) return;
        if (progress != null) activeProgress.add(progress);
        if (cb != null) activeCallbacks.add(cb);
    }

    public static void scanPastTripsAsync(Context ctx, boolean forceAllTrips, ScanCallback cb) {
        scanPastTripsAsync(ctx, forceAllTrips, null, cb);
    }

    /** Runs the install / historical trip scan (or incremental catch-up for trips
     * completed offline). Only runs when opted in and network is available. */
    public static void scanPastTripsAsync(Context ctx, boolean forceAllTrips,
                                          ProgressCallback progress, ScanCallback cb) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext();
        if (!Prefs.getTollsEnabled(app)) {
            if (cb != null) cb.onDone(new ScanResult(false, false, 0, 0, 0, 0, 0));
            return;
        }
        if (progress != null) activeProgress.add(progress);
        if (cb != null) activeCallbacks.add(cb);
        if (!SCANNING.compareAndSet(false, true)) {
            if (progress != null && scanTotal > 0) progress.onProgress(scanDone, scanTotal);
            return;
        }
        scanDone = 0;
        scanTotal = 0;
        lastError = "";
        WORKER.execute(() -> {
            ScanResult res;
            try {
                res = runScanBlocking(app, forceAllTrips);
            } catch (Throwable t) {
                lastError = t.getClass().getSimpleName();
                Log.w(TAG, "tolls: scan failed: " + t);
                res = new ScanResult(true, false, 0, 1, countRows(CarDb.get(app).db(), "toll_booth"), 0, 0);
            } finally {
                SCANNING.set(false);
            }
            if (res.passagesAdded > 0 || res.tilesFetched > 0) {
                EntityBus.publish("toll.changed", CarActor.Reading.ok(System.currentTimeMillis()));
            }
            List<ScanCallback> cbs = new ArrayList<>(activeCallbacks);
            activeCallbacks.clear();
            activeProgress.clear();
            for (ScanCallback c : cbs) {
                try { c.onDone(res); } catch (Throwable ignored) {}
            }
        });
    }

    private static ScanResult runScanBlocking(Context app, boolean forceAllTrips) {
        SQLiteDatabase db = CarDb.get(app).db();
        long afterTripId = forceAllTrips ? 0L : Prefs.getTollLastScannedTrip(app);

        List<Long> tripIds = new ArrayList<>();
        try (Cursor c = db.rawQuery(
                "SELECT id FROM trip WHERE end_ms IS NOT NULL AND id > ? ORDER BY id ASC",
                new String[]{String.valueOf(afterTripId)})) {
            while (c.moveToNext()) tripIds.add(c.getLong(0));
        }
        // Tiles cached before the roads were kept (or whose road file is
        // gone): fetch them again, so the direction of travel and the road
        // check reach the booths already in the database.
        Set<String> noRoads = new LinkedHashSet<>();
        try (Cursor c = db.rawQuery("SELECT tile_key FROM toll_region", null)) {
            while (c.moveToNext()) {
                if (!roadsFile(app, c.getString(0)).isFile()) noRoads.add(c.getString(0));
            }
        }
        if (tripIds.isEmpty() && noRoads.isEmpty()) {
            int booths = countRows(db, "toll_booth");
            return new ScanResult(true, false, 0, 0, booths, 0, 0);
        }

        // Collect coarse 0.5 deg (~55 km) privacy tiles touched by these trips.
        Set<String> neededTiles = new LinkedHashSet<>(noRoads);
        for (long tid : tripIds) {
            try (Cursor c = db.rawQuery(
                    "SELECT lat, lon FROM trip_point WHERE trip_id = ?",
                    new String[]{String.valueOf(tid)})) {
                while (c.moveToNext()) {
                    neededTiles.add(TollMatcher.tileKey(c.getDouble(0), c.getDouble(1)));
                }
            }
        }

        long now = System.currentTimeMillis();
        Set<String> freshTiles = new HashSet<>();
        try (Cursor c = db.rawQuery(
                "SELECT tile_key FROM toll_region WHERE fetched_ms >= ?",
                new String[]{String.valueOf(now - TILE_TTL_MS)})) {
            while (c.moveToNext()) {
                if (!noRoads.contains(c.getString(0))) freshTiles.add(c.getString(0));
            }
        }

        List<String> missingTiles = new ArrayList<>();
        for (String tk : neededTiles) {
            if (!freshTiles.contains(tk)) missingTiles.add(tk);
        }

        int tilesFetched = 0, tilesFailed = 0;
        if (!missingTiles.isEmpty()) {
            if (!hasNetwork(app)) {
                // Offline: still run local match against whatever booths are cached,
                // but do NOT advance toll_last_scanned_trip so we retry once Wi-Fi returns!
                reloadIndex(app);
                int localAdded = 0;
                if (!liveIndex.isEmpty()) {
                    for (long tid : tripIds) localAdded += matchTripInDb(db, liveIndex, tid, "auto_backfill");
                }
                return new ScanResult(false, true, 0, 0, countRows(db, "toll_booth"), tripIds.size(), localAdded);
            }
            scanTotal = missingTiles.size();
            for (int i = 0; i < missingTiles.size(); i++) {
                scanDone = i + 1;
                for (ProgressCallback p : activeProgress) {
                    try { p.onProgress(scanDone, scanTotal); } catch (Throwable ignored) {}
                }
                if (i > 0) {
                    try { Thread.sleep(OVERPASS_GAP_MS); } catch (InterruptedException ignored) { break; }
                }
                String tk = missingTiles.get(i);
                String json = fetchOverpassTile(tk);
                if (json == null) {
                    tilesFailed++;
                    continue;
                }
                List<TollMatcher.Booth> booths = TollMatcher.parseOverpassJson(json);
                // Roads first: the region row says "fetched", and a tile marked
                // fetched without its road file would only be fetched again.
                writeRoads(app, tk, TollMatcher.parseOverpassRoads(json));
                upsertBoothsAndRegion(app, tk, booths, System.currentTimeMillis());
                tilesFetched++;
            }
        }

        reloadIndex(app);
        int passagesAdded = 0;
        for (long tid : tripIds) {
            passagesAdded += matchTripInDb(db, liveIndex, tid, "auto_backfill");
        }

        // Advance watermark only if every needed tile succeeded (otherwise offline/retry catches missed tiles).
        if (tilesFailed == 0 && !tripIds.isEmpty()) {
            Prefs.setTollLastScannedTrip(app, tripIds.get(tripIds.size() - 1));
        }
        int totalBooths = countRows(db, "toll_booth");
        Log.i(TAG, "tolls: scan done tilesFetched=" + tilesFetched + " failed=" + tilesFailed
            + " booths=" + totalBooths + " trips=" + tripIds.size() + " added=" + passagesAdded);
        return new ScanResult(true, false, tilesFetched, tilesFailed, totalBooths, tripIds.size(), passagesAdded);
    }

    /** The roads near one tile's booths (TollMatcher.Road), a cache next to
     * the toll_booth rows: no sync, no backup value, fetched again if missing. */
    static java.io.File roadsFile(Context app, String tileKey) {
        return new java.io.File(new java.io.File(app.getFilesDir(), "toll-roads"), tileKey + ".json");
    }

    private static void writeRoads(Context app, String tileKey, List<TollMatcher.Road> roads) {
        java.io.File f = roadsFile(app, tileKey);
        java.io.File tmp = new java.io.File(f.getPath() + ".tmp");
        try {
            java.io.File dir = f.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) return;
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                out.write(TollMatcher.roadsToJson(roads).getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(f)) com.geely.drivemem.util.FileOps.deleteQuietly(tmp);
        } catch (Throwable t) {
            com.geely.drivemem.util.FileOps.deleteQuietly(tmp);
            Log.w(TAG, "tolls: roads tile=" + tileKey + ": " + t);
        }
    }

    private static List<TollMatcher.Road> readAllRoads(Context app) {
        List<TollMatcher.Road> all = new ArrayList<>();
        java.io.File[] files = new java.io.File(app.getFilesDir(), "toll-roads").listFiles();
        if (files == null) return all;
        for (java.io.File f : files) {
            if (!f.getName().endsWith(".json")) continue;
            try {
                byte[] b = java.nio.file.Files.readAllBytes(f.toPath());
                all.addAll(TollMatcher.roadsFromJson(new String(b, StandardCharsets.UTF_8)));
            } catch (Throwable t) {
                Log.w(TAG, "tolls: read " + f.getName() + ": " + t);
            }
        }
        return all;
    }

    private static String fetchOverpassTile(String tileKey) {
        final StringBuilder sb = new StringBuilder();
        String err = com.geely.drivemem.net.Overpass.post(TollMatcher.overpassQueryForTile(tileKey), 45_000, in -> {
            sb.setLength(0);   // a server that failed half-way left a part
            try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
            // A busy server can answer 200 with an error page, or with a
            // "remark" that the query timed out and only part of the data.
            // Taken as a reply, it marked the tile fetched with no booths for
            // 30 days. Throwing makes Overpass.post ask the next server.
            if (!TollMatcher.isCompleteReply(sb.toString())) {
                throw new java.io.IOException("overpass: incomplete reply");
            }
        });
        if (err != null) {
            lastError = err;
            Log.w(TAG, "tolls: overpass tile=" + tileKey + ": " + err);
            return null;
        }
        lastError = "";
        return sb.toString();
    }

    private static void upsertBoothsAndRegion(Context app, String tileKey,
                                              List<TollMatcher.Booth> booths, long nowMs) {
        SQLiteDatabase db = CarDb.get(app).db();
        db.beginTransaction();
        try {
            for (TollMatcher.Booth b : booths) {
                Long existingId = null;
                boolean anyDirection = false;
                try (Cursor c = db.rawQuery(
                        "SELECT id, bearing_deg IS NULL FROM toll_booth WHERE source = 'osm' AND external_id = ?",
                        new String[]{b.externalId})) {
                    if (c.moveToFirst()) { existingId = c.getLong(0); anyDirection = c.getInt(1) != 0; }
                }
                ContentValues v = new ContentValues();
                v.put("name", b.name);
                if (b.operator != null) v.put("operator", b.operator); else v.putNull("operator");
                v.put("kind", b.kind);
                v.put("lat", b.lat);
                v.put("lon", b.lon);
                v.put("radius_m", b.radiusM);
                if (b.bearingDeg != null) v.put("bearing_deg", b.bearingDeg); else v.putNull("bearing_deg");
                v.put("bearing_tol_deg", b.bearingTolDeg);
                if (b.chargeRaw != null) v.put("charge_raw", b.chargeRaw); else v.putNull("charge_raw");
                if (b.catalogPrice != null) v.put("catalog_price", b.catalogPrice); else v.putNull("catalog_price");
                if (b.checkDate != null) v.put("check_date", b.checkDate); else v.putNull("check_date");
                v.put("updated_ms", nowMs);

                if (existingId != null && anyDirection) {
                    // A booth with no direction keeps none: the phone page's
                    // "count both directions" must survive the next refresh.
                    // (An OSM edit that adds a direction to such a booth is
                    // not taken; rare, and safer than undoing the owner's choice.)
                    v.remove("bearing_deg");
                }
                if (existingId != null) {
                    // Never overwrite user_price or enabled flag!
                    db.update("toll_booth", v, "id = ?", new String[]{String.valueOf(existingId)});
                } else {
                    v.put("uuid", UUID.randomUUID().toString());
                    v.put("source", "osm");
                    v.put("external_id", b.externalId);
                    v.put("enabled", 1);
                    db.insertWithOnConflict("toll_booth", null, v, SQLiteDatabase.CONFLICT_IGNORE);
                }
            }
            ContentValues rv = new ContentValues();
            rv.put("tile_key", tileKey);
            rv.put("fetched_ms", nowMs);
            rv.put("booth_count", booths.size());
            db.insertWithOnConflict("toll_region", null, rv, SQLiteDatabase.CONFLICT_REPLACE);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private static int matchTripInDb(SQLiteDatabase db, TollMatcher.SpatialIndex index,
                                     long tripId, String source) {
        if (index == null || index.isEmpty()) return 0;
        long[] ts;
        double[] lat, lon, spd;
        try (Cursor c = db.rawQuery(
                "SELECT ts_ms, lat, lon, COALESCE(speed_kmh, 0) FROM trip_point WHERE trip_id = ? ORDER BY ts_ms",
                new String[]{String.valueOf(tripId)})) {
            int n = c.getCount();
            if (n < 2) return 0;
            ts = new long[n]; lat = new double[n]; lon = new double[n]; spd = new double[n];
            for (int i = 0; c.moveToNext(); i++) {
                ts[i] = c.getLong(0); lat[i] = c.getDouble(1);
                lon[i] = c.getDouble(2); spd[i] = c.getDouble(3);
            }
        }
        List<TollMatcher.Hit> hits = TollMatcher.matchTrack(index, ts, lat, lon, spd, ZoneId.systemDefault());
        int added = 0;
        for (TollMatcher.Hit h : hits) {
            if (insertPassageIfNew(db, tripId, h, source)) added++;
        }
        return added;
    }

    private static boolean insertPassageIfNew(SQLiteDatabase db, Long tripId,
                                              TollMatcher.Hit h, String source) {
        // Dedupe against any existing (including dismissed!) passage: same spot
        // and time, or a Free Flow corridor that already holds part of this one.
        List<TollMatcher.Saved> saved = new ArrayList<>();
        try (Cursor c = db.rawQuery(
                "SELECT booth_id, ts_ms, lat, lon, booth_kind FROM toll_passage WHERE ts_ms BETWEEN ? AND ?",
                new String[]{String.valueOf(TollMatcher.dedupeFromMs(h)), String.valueOf(TollMatcher.dedupeToMs(h))})) {
            while (c.moveToNext()) {
                saved.add(new TollMatcher.Saved(c.isNull(0) ? -1L : c.getLong(0), c.getLong(1),
                    c.getDouble(2), c.getDouble(3), c.getString(4)));
            }
        }
        if (TollMatcher.isDuplicate(h, saved)) return false;
        String passageUid = UUID.randomUUID().toString();
        ContentValues v = new ContentValues();
        v.put("uuid", passageUid);
        if (tripId != null) v.put("trip_id", tripId);
        if (h.booth.id > 0) v.put("booth_id", h.booth.id);
        v.put("ts_ms", h.tsMs);
        v.put("lat", h.lat);
        v.put("lon", h.lon);
        v.put("speed_kmh", h.speedKmh);
        v.put("booth_name", h.booth.name);
        v.put("booth_kind", h.booth.kind);
        if (h.cost != null) v.put("cost", h.cost);
        v.put("dismissed", 0);
        v.put("source", source);
        boolean ok = db.insert("toll_passage", null, v) > 0;
        if (ok) {
            SyncJournal.recordUpsert(db, SyncJournal.COL_TOLL_PASSAGE, passageUid, h.tsMs);
        }
        return ok;
    }

    public static void reloadIndex(Context ctx) {
        List<TollMatcher.Booth> all = new ArrayList<>();
        try (Cursor c = CarDb.get(ctx).db().rawQuery(
                "SELECT id, external_id, name, operator, kind, lat, lon, radius_m, bearing_deg, "
              + "bearing_tol_deg, charge_raw, catalog_price, user_price, check_date "
              + "FROM toll_booth WHERE enabled = 1", null)) {
            while (c.moveToNext()) {
                all.add(new TollMatcher.Booth(
                    c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4),
                    c.getDouble(5), c.getDouble(6), c.getDouble(7),
                    c.isNull(8) ? null : c.getDouble(8), c.getDouble(9),
                    c.getString(10),
                    c.isNull(11) ? null : c.getDouble(11),
                    c.isNull(12) ? null : c.getDouble(12),
                    c.getString(13)));
            }
        } catch (Throwable t) {
            Log.w(TAG, "tolls: reloadIndex: " + t);
        }
        // Cross-tile dedupe in memory so overlapping tile border fetches never double-match.
        List<TollMatcher.Booth> deduped = TollMatcher.dedupeBooths(all);
        liveIndex = new TollMatcher.SpatialIndex(deduped, readAllRoads(ctx.getApplicationContext()));
        liveRunner = new TollMatcher.Runner(liveIndex, ZoneId.systemDefault());
    }

    // ---- Queries & user edits ----

    public static List<Passage> forTrip(Context ctx, long tripId) {
        List<Passage> out = new ArrayList<>();
        if (ctx == null || tripId <= 0) return out;
        try (Cursor c = CarDb.get(ctx).db().rawQuery(
                "SELECT id, trip_id, booth_id, ts_ms, lat, lon, speed_kmh, booth_name, booth_kind, cost, source "
              + "FROM toll_passage WHERE trip_id = ? AND dismissed = 0 ORDER BY ts_ms ASC",
                new String[]{String.valueOf(tripId)})) {
            while (c.moveToNext()) {
                out.add(new Passage(
                    c.getLong(0), c.isNull(1) ? null : c.getLong(1), c.isNull(2) ? null : c.getLong(2),
                    c.getLong(3), c.getDouble(4), c.getDouble(5),
                    c.isNull(6) ? null : c.getDouble(6), c.getString(7), c.getString(8),
                    c.isNull(9) ? null : c.getDouble(9), c.getString(10)));
            }
        } catch (Throwable t) {
            Log.w(TAG, "tolls: forTrip: " + t);
        }
        return out;
    }

    /** Batch-reads toll counts & totals for a set of trip IDs (used by DailyStatsProvider). */
    public static Map<Long, TripSummary> summariesForTrips(SQLiteDatabase db, Collection<Long> tripIds) {
        Map<Long, TripSummary> out = new HashMap<>();
        if (db == null || tripIds == null || tripIds.isEmpty()) return out;
        StringBuilder in = new StringBuilder();
        for (Long id : tripIds) {
            if (id == null || id <= 0) continue;
            if (in.length() > 0) in.append(',');
            in.append(id);
        }
        if (in.length() == 0) return out;
        try (Cursor c = db.rawQuery(
                "SELECT trip_id, COUNT(*), COALESCE(SUM(CASE WHEN cost > 0 THEN cost ELSE 0 END), 0), "
              + "SUM(CASE WHEN cost IS NULL THEN 1 ELSE 0 END) "
              + "FROM toll_passage WHERE dismissed = 0 AND trip_id IN (" + in + ") GROUP BY trip_id", null)) {
            while (c.moveToNext()) {
                TripSummary s = new TripSummary();
                s.count = c.getInt(1);
                s.totalCost = c.getDouble(2);
                s.unpricedCount = c.getInt(3);
                out.put(c.getLong(0), s);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    /** Updates one passage's price, optionally learning it on the booth for future passages. */
    public static void updatePassageCost(Context ctx, long passageId, Long boothId,
                                         double cost, boolean rememberForBooth) {
        updatePassageCost(ctx, passageId, boothId, cost, rememberForBooth, null);
    }

    public static void updatePassageCost(Context ctx, long passageId, Long boothId,
                                         double cost, boolean rememberForBooth, Runnable onDone) {
        TripSession.onUserEdit(ctx);   // an edit ends a trip waiting in its Park grace
        Context app = ctx.getApplicationContext();
        CarDb.get(app).writeTx(db -> {
            long now = System.currentTimeMillis();
            ContentValues v = new ContentValues();
            v.put("cost", cost);
            int rows = db.update("toll_passage", v, "id = ?",
                new String[]{String.valueOf(passageId)});
            if (rows > 0) {
                String pUid = rowUuid(db, "toll_passage", passageId);
                SyncJournal.recordUpsert(db, SyncJournal.COL_TOLL_PASSAGE, pUid, now);
            }
            if (rememberForBooth && boothId != null && boothId > 0) {
                ContentValues bv = new ContentValues();
                bv.put("user_price", cost);
                bv.put("updated_ms", now);
                if (db.update("toll_booth", bv, "id = ?",
                        new String[]{String.valueOf(boothId)}) > 0) {
                    String bUid = rowUuid(db, "toll_booth", boothId);
                    SyncJournal.recordUpsert(db, SyncJournal.COL_TOLL_BOOTH, bUid, now);
                }
                List<String> updatedUids = new ArrayList<>();
                try (Cursor uc = db.rawQuery(
                        "SELECT uuid FROM toll_passage WHERE booth_id = ? AND cost IS NULL "
                            + "AND dismissed = 0",
                        new String[]{String.valueOf(boothId)})) {
                    while (uc.moveToNext()) {
                        updatedUids.add(uc.getString(0));
                    }
                }
                db.execSQL("UPDATE toll_passage SET cost = ? WHERE booth_id = ? "
                    + "AND cost IS NULL AND dismissed = 0", new Object[]{cost, boothId});
                for (String u : updatedUids) {
                    SyncJournal.recordUpsert(db, SyncJournal.COL_TOLL_PASSAGE, u, now);
                }
                reloadIndex(app);
            }
            EntityBus.publish("toll.changed", CarActor.Reading.ok(passageId));
            if (onDone != null) {
                onDone.run();
            }
        });
    }

    /** Pins a toll the matcher missed (or a brand-new Free Flow gantry) at
     * one route point of a finished trip: a {@code source = 'user'} booth,
     * so later trips match it too, and this trip's passage. bearingDeg is the
     * travel direction there (null: any direction). price &lt;= 0: unpriced.
     * The OSM fetch only touches {@code source = 'osm'} booths, so a user
     * booth survives every map refresh. onDone runs on the main thread. */
    public static void addUserToll(Context ctx, long tripId, long tsMs, double lat, double lon,
                                   Double speedKmh, Double bearingDeg, String name, String kind,
                                   double price, Runnable onDone) {
        TripSession.onUserEdit(ctx);   // an edit ends a trip waiting in its Park grace
        Context app = ctx.getApplicationContext();
        final boolean ff = TollMatcher.KIND_FREE_FLOW.equals(kind);
        final String k = ff ? TollMatcher.KIND_FREE_FLOW : TollMatcher.KIND_PLAZA;
        final String n = name == null || name.trim().isEmpty()
            ? app.getString(ff ? com.geely.drivemem.R.string.toll_kind_free_flow
                               : com.geely.drivemem.R.string.toll_kind_plaza)
            : name.trim();
        CarDb.get(app).writeTx(db -> {
            long now = System.currentTimeMillis();
            String boothUid = UUID.randomUUID().toString();
            ContentValues b = new ContentValues();
            b.put("uuid", boothUid);
            b.put("source", "user");
            b.put("name", n);
            b.put("kind", k);
            b.put("lat", lat);
            b.put("lon", lon);
            b.put("radius_m", ff ? TollMatcher.FREE_FLOW_RADIUS_M : TollMatcher.PLAZA_RADIUS_M);
            if (bearingDeg != null) {
                b.put("bearing_deg", bearingDeg);
            }
            b.put("bearing_tol_deg", 45.0);
            if (price > 0) {
                b.put("user_price", price);
            }
            b.put("enabled", 1);
            b.put("updated_ms", now);
            long boothId = db.insert("toll_booth", null, b);
            if (boothId > 0) {
                SyncJournal.recordUpsert(db, SyncJournal.COL_TOLL_BOOTH, boothUid, now);
            }
            String passageUid = UUID.randomUUID().toString();
            ContentValues v = new ContentValues();
            v.put("uuid", passageUid);
            if (tripId > 0) {
                v.put("trip_id", tripId);
            }
            if (boothId > 0) {
                v.put("booth_id", boothId);
            }
            v.put("ts_ms", tsMs);
            v.put("lat", lat);
            v.put("lon", lon);
            if (speedKmh != null) {
                v.put("speed_kmh", speedKmh);
            }
            v.put("booth_name", n);
            v.put("booth_kind", k);
            if (price > 0) {
                v.put("cost", price);
            }
            v.put("dismissed", 0);
            v.put("source", "user");
            if (db.insert("toll_passage", null, v) > 0) {
                SyncJournal.recordUpsert(db, SyncJournal.COL_TOLL_PASSAGE, passageUid, now);
            }
            reloadIndex(app);
            EntityBus.publish("toll.changed", CarActor.Reading.ok(System.currentTimeMillis()));
            if (onDone != null) {
                new android.os.Handler(android.os.Looper.getMainLooper()).post(onDone);
            }
        });
    }

    /** One booth as the phone page lists it. bearingDeg null: any direction. */
    public static final class BoothRow {
        public long id;
        public String name, kind, source;
        public Double userPrice, catalogPrice, bearingDeg;
        public boolean enabled;
        public int passages;
    }

    /** Booths for the phone page: the ones this car crossed, priced, pinned
     * or turned off (not the whole OSM cache), most crossed first. */
    public static List<BoothRow> boothsForPhone(Context ctx) {
        List<BoothRow> out = new ArrayList<>();
        try (Cursor c = CarDb.get(ctx).db().rawQuery(
                "SELECT * FROM (SELECT b.id, b.name, b.kind, b.source, b.user_price, b.catalog_price, b.enabled, "
              + "b.bearing_deg, (SELECT COUNT(*) FROM toll_passage p WHERE p.booth_id = b.id AND p.dismissed = 0) AS n "
              + "FROM toll_booth b) WHERE n > 0 OR user_price IS NOT NULL OR source = 'user' OR enabled = 0 "
              + "ORDER BY n DESC, name", null)) {
            while (c.moveToNext()) {
                BoothRow b = new BoothRow();
                b.id = c.getLong(0);
                b.name = c.getString(1);
                b.kind = c.getString(2);
                b.source = c.getString(3);
                b.userPrice = c.isNull(4) ? null : c.getDouble(4);
                b.catalogPrice = c.isNull(5) ? null : c.getDouble(5);
                b.enabled = c.getInt(6) != 0;
                b.bearingDeg = c.isNull(7) ? null : c.getDouble(7);
                b.passages = c.getInt(8);
                out.add(b);
            }
        } catch (Throwable t) {
            Log.w(TAG, "tolls: boothsForPhone: " + t);
        }
        return out;
    }

    /** Every passage that is not dismissed, oldest first (the CSV export). */
    public static List<Passage> allPassages(Context ctx) {
        List<Passage> out = new ArrayList<>();
        try (Cursor c = CarDb.get(ctx).db().rawQuery(
                "SELECT id, trip_id, booth_id, ts_ms, lat, lon, speed_kmh, booth_name, booth_kind, cost, source "
              + "FROM toll_passage WHERE dismissed = 0 ORDER BY ts_ms ASC", null)) {
            while (c.moveToNext()) {
                out.add(new Passage(
                    c.getLong(0), c.isNull(1) ? null : c.getLong(1), c.isNull(2) ? null : c.getLong(2),
                    c.getLong(3), c.getDouble(4), c.getDouble(5),
                    c.isNull(6) ? null : c.getDouble(6), c.getString(7), c.getString(8),
                    c.isNull(9) ? null : c.getDouble(9), c.getString(10)));
            }
        } catch (Throwable t) {
            Log.w(TAG, "tolls: allPassages: " + t);
        }
        return out;
    }

    /** The phone page's booth edit: price (null clears it), any-direction, on/off. */
    public static void updateBooth(Context ctx, long boothId, Double userPrice,
                                   boolean anyDirection, boolean enabled, Runnable onDone) {
        Context app = ctx.getApplicationContext();
        CarDb.get(app).writeTx(db -> {
            long now = System.currentTimeMillis();
            ContentValues v = new ContentValues();
            if (userPrice != null && userPrice > 0) {
                v.put("user_price", userPrice);
            } else {
                v.putNull("user_price");
            }
            if (anyDirection) {
                v.putNull("bearing_deg");
            }
            v.put("enabled", enabled ? 1 : 0);
            v.put("updated_ms", now);
            if (db.update("toll_booth", v, "id = ?",
                    new String[]{String.valueOf(boothId)}) > 0) {
                String bUid = rowUuid(db, "toll_booth", boothId);
                SyncJournal.recordUpsert(db, SyncJournal.COL_TOLL_BOOTH, bUid, now);
            }
            if (userPrice != null && userPrice > 0) {
                List<String> updatedUids = new ArrayList<>();
                try (Cursor uc = db.rawQuery(
                        "SELECT uuid FROM toll_passage WHERE booth_id = ? AND cost IS NULL "
                            + "AND dismissed = 0",
                        new String[]{String.valueOf(boothId)})) {
                    while (uc.moveToNext()) {
                        updatedUids.add(uc.getString(0));
                    }
                }
                db.execSQL("UPDATE toll_passage SET cost = ? WHERE booth_id = ? "
                    + "AND cost IS NULL AND dismissed = 0", new Object[]{userPrice, boothId});
                for (String u : updatedUids) {
                    SyncJournal.recordUpsert(db, SyncJournal.COL_TOLL_PASSAGE, u, now);
                }
            }
            reloadIndex(app);
            EntityBus.publish("toll.changed", CarActor.Reading.ok(System.currentTimeMillis()));
            if (onDone != null) {
                onDone.run();
            }
        });
    }

    /** Soft-deletes a false positive so future backfills never recreate it. */
    public static void dismissPassage(Context ctx, long passageId) {
        dismissPassage(ctx, passageId, null);
    }

    public static void dismissPassage(Context ctx, long passageId, Runnable onDone) {
        TripSession.onUserEdit(ctx);   // an edit ends a trip waiting in its Park grace
        Context app = ctx.getApplicationContext();
        CarDb.get(app).writeTx(db -> {
            long now = System.currentTimeMillis();
            ContentValues v = new ContentValues();
            v.put("dismissed", 1);
            if (db.update("toll_passage", v, "id = ?",
                    new String[]{String.valueOf(passageId)}) > 0) {
                String pUid = rowUuid(db, "toll_passage", passageId);
                SyncJournal.recordUpsert(db, SyncJournal.COL_TOLL_PASSAGE, pUid, now);
            }
            EntityBus.publish("toll.changed", CarActor.Reading.ok(passageId));
            if (onDone != null) {
                onDone.run();
            }
        });
    }

    private static String rowUuid(SQLiteDatabase db, String table, long id) {
        try (Cursor c = db.rawQuery("SELECT uuid FROM " + table + " WHERE id = ?",
                new String[]{String.valueOf(id)})) {
            return c.moveToFirst() ? c.getString(0) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Returns {boothCount, activePassageCount, tileCount}. */
    public static int[] cacheStats(Context ctx) {
        try {
            SQLiteDatabase db = CarDb.get(ctx).db();
            int booths = countRows(db, "toll_booth");
            int tiles = countRows(db, "toll_region");
            int passages = 0;
            try (Cursor c = db.rawQuery("SELECT COUNT(*) FROM toll_passage WHERE dismissed = 0", null)) {
                if (c.moveToFirst()) passages = c.getInt(0);
            }
            return new int[]{booths, passages, tiles};
        } catch (Throwable t) {
            return new int[]{0, 0, 0};
        }
    }

    /** Clears fetched tile timestamps so the next scan refreshes OSM booths (keeps user_price). */
    public static void clearTileCache(Context ctx, Runnable onDone) {
        Context app = ctx.getApplicationContext();
        CarDb.get(app).write(() -> {
            CarDb.get(app).db().delete("toll_region", null, null);
            Prefs.setTollLastScannedTrip(app, 0L);
            if (onDone != null) onDone.run();
        });
    }

    private static int countRows(SQLiteDatabase db, String table) {
        try (Cursor c = db.rawQuery("SELECT COUNT(*) FROM " + table, null)) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        } catch (Throwable t) { return 0; }
    }

    private static boolean hasNetwork(Context ctx) { return com.geely.drivemem.net.Overpass.hasNetwork(ctx); }
}
