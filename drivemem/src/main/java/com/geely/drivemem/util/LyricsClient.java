package com.geely.drivemem.util;

import android.content.Context;
import android.util.Log;

import com.geely.drivemem.car.CarAccess;

import java.io.File;
import java.nio.charset.StandardCharsets;

/** Synced lyrics for the music card, from LRCLIB (lrclib.net).
 *
 * LRCLIB is a free, open lyrics database with time-stamped (LRC) lines and
 * no API key. What it gets from the car: the track name, the artist, the
 * album and the length. Nothing else, and only while the "Lyrics search"
 * switch is on (Config > Integrations > Lyrics; the callers check it: that
 * switch is the driver's consent to this lookup).
 *
 * One request per track, made when the track starts. The answer is kept in
 * the cache folder, one file per track id (CarMediaSessions.trackKey), so a
 * song heard again costs no network. The MAX_FILES songs heard last are
 * kept (a hit counts as heard now). A track
 * with no synced lyrics is kept too, as an empty file, and asked again
 * after NONE_RETRY_MS (LRCLIB grows). A network failure is not kept: the
 * next request for that track tries again, at most once per RETRY_MS.
 *
 * Synced lines come first: the card follows the song line by line. When a
 * song has only plain (untimed) text, that is kept instead (marked with
 * Lrc.PLAIN_MARK), and the driver steps through it with a tap. */
public final class LyricsClient {
    private static final String TAG = CarAccess.TAG;
    private static final String BASE = "https://lrclib.net/api";
    private static final long NONE_RETRY_MS = 7L * 24 * 3600_000L;
    private static final long RETRY_MS = 60_000L;
    // About 3 KB a song: 1000 songs are about 3 MB.
    static final int MAX_FILES = 1000;
    /** A search hit counts only when its length is this close to the track's. */
    static final int DURATION_TOLERANCE_S = 3;

    private static final java.util.concurrent.ExecutorService io =
        java.util.concurrent.Executors.newSingleThreadExecutor(r -> new Thread(r, "lyrics"));

    private static volatile String loadedId;   // track the lines below belong to
    private static volatile Lrc loaded;        // null: none (yet) for loadedId
    private static volatile String inFlightId;
    private static volatile String failedId;
    private static volatile long failedAtMs;
    private static String userAgent;

    private LyricsClient() {}

    /** The lines for trackId, or null when they are not here (yet). */
    public static Lrc linesFor(String trackId) {
        return trackId != null && trackId.equals(loadedId) ? loaded : null;
    }

    // The owner's timing fixes (LyricSync), one entry per song, in a prefs
    // file of their own: the song list can grow, the main prefs must not.
    private static final String SYNC_PREFS = "lyric_sync";

    /** The owner's timing fix for this song; NONE when there is none. */
    public static LyricSync sync(Context ctx, String trackId) {
        if (trackId == null) return LyricSync.NONE;
        return LyricSync.decode(ctx.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE)
            .getString(trackId, null));
    }

    /** Keeps the fix for this song; an empty one removes it. */
    public static void saveSync(Context ctx, String trackId, LyricSync s) {
        if (trackId == null) return;
        android.content.SharedPreferences.Editor e =
            ctx.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE).edit();
        if (s == null || s.isEmpty()) e.remove(trackId); else e.putString(trackId, s.encode());
        e.apply();
    }

    /** True while the lyrics for trackId are being fetched. */
    public static boolean pending(String trackId) {
        return trackId != null && trackId.equals(inFlightId);
    }

    /** Gets the lyrics for this track in the background, from the cache or
     * from LRCLIB, then runs onDone (on the lyrics thread) -- with lines or
     * without, unless a newer track took over meanwhile. Cheap to call again
     * for the same track: it does nothing then. */
    public static void request(Context ctx, String trackId, String title, String artist,
                               String album, long durationMs, Runnable onDone) {
        if (trackId == null || title == null || title.isEmpty() || artist == null) return;
        if (trackId.equals(loadedId) || trackId.equals(inFlightId)) return;
        if (trackId.equals(failedId) && System.currentTimeMillis() - failedAtMs < RETRY_MS) return;
        final Context app = ctx.getApplicationContext();
        inFlightId = trackId;
        io.execute(() -> {
            try {
                String lrc = load(app, trackId, title, artist, album, durationMs);
                if (!trackId.equals(inFlightId)) return;   // a newer track took over
                if (lrc == null) { failedId = trackId; failedAtMs = System.currentTimeMillis(); }
                else { loaded = Lrc.parseAny(lrc); loadedId = trackId; }
            } catch (Throwable t) {
                Log.w(TAG, "lyrics: " + t);
            }
            if (!trackId.equals(inFlightId)) return;
            inFlightId = null;
            if (onDone != null) onDone.run();
        });
    }

    /** The LRC text (or PLAIN_MARK and plain text), "" when LRCLIB has no
     * lyrics, null on a failure. */
    private static String load(Context app, String trackId, String title, String artist,
                               String album, long durationMs) {
        // "lyrics2": the first cache kept "none" for songs with plain text
        // only. Its files go once, so those songs are asked again.
        File old = new File(app.getCacheDir(), "lyrics");
        if (old.isDirectory()) {
            File[] fs = old.listFiles();
            if (fs != null) for (File x : fs) FileOps.deleteQuietly(x);
            FileOps.deleteQuietly(old);
        }
        File dir = new File(app.getCacheDir(), "lyrics2");
        File f = new File(dir, safeName(trackId) + ".lrc");
        if (f.isFile()) {
            boolean none = f.length() == 0;
            if (!none || System.currentTimeMillis() - f.lastModified() < NONE_RETRY_MS) {
                String cached = read(f);
                if (cached != null) {
                    // Heard now: it stays in the cache. Not for "none": its
                    // time says when to ask LRCLIB again.
                    if (!none) FileOps.touchQuietly(f, System.currentTimeMillis());
                    return cached;
                }
            }
        }
        String lrc = fetch(app, title, artist, album, durationMs);
        if (lrc == null) return null;
        try {
            if (dir.isDirectory() || dir.mkdirs()) {
                java.nio.file.Files.write(f.toPath(), lrc.getBytes(StandardCharsets.UTF_8));
                FileCache.trim(dir, MAX_FILES);
            }
        } catch (Throwable t) { Log.w(TAG, "lyrics cache: " + t); }
        return lrc;
    }

    private static String fetch(Context app, String title, String artist, String album, long durationMs) {
        int durS = (int) Math.round(durationMs / 1000.0);
        // 1. The exact match: LRCLIB answers 404 when it has no such track.
        StringBuilder q = new StringBuilder("/get?track_name=").append(enc(title))
            .append("&artist_name=").append(enc(artist));
        if (album != null && !album.isEmpty()) q.append("&album_name=").append(enc(album));
        if (durS > 0) q.append("&duration=").append(durS);
        Http got = get(app, q.toString());
        if (got == null) return null;
        String plain = null;
        if (got.code == 200) {
            try {
                org.json.JSONObject o = new org.json.JSONObject(got.body);
                String s = syncedOf(o);
                if (s != null) return s;
                plain = plainOf(o);
            } catch (Throwable t) { Log.w(TAG, "lyrics get: " + t); }
        } else if (got.code != 404) {
            return null;
        }
        // 2. A search, for an album name or length that differs a little.
        Http found = get(app, "/search?track_name=" + enc(title) + "&artist_name=" + enc(artist));
        if (found == null) return plain != null ? Lrc.PLAIN_MARK + "\n" + plain : null;
        try {
            if (found.code == 200) {
                org.json.JSONArray hits = new org.json.JSONArray(found.body);
                String s = pickSynced(hits, durS);
                if (s != null) return s;
                if (plain == null) plain = pickPlain(hits, durS);
            }
        } catch (Throwable t) {
            Log.w(TAG, "lyrics search: " + t);
        }
        // 3. No synced lines anywhere: the plain text, if there is one.
        return plain != null ? Lrc.PLAIN_MARK + "\n" + plain : "";
    }

    /** The plain text of one LRCLIB record, or null (instrumental, none). */
    static String plainOf(org.json.JSONObject o) {
        if (o == null || o.optBoolean("instrumental", false)) return null;
        if (o.isNull("plainLyrics")) return null;
        String s = o.optString("plainLyrics", "");
        return s.trim().isEmpty() ? null : s;
    }

    /** Like pickSynced, for plain text. */
    static String pickPlain(org.json.JSONArray hits, int durationS) {
        if (hits == null) return null;
        for (int i = 0; i < hits.length(); i++) {
            org.json.JSONObject o = hits.optJSONObject(i);
            String s = plainOf(o);
            if (s == null) continue;
            if (durationS > 0) {
                double d = o.optDouble("duration", -1);
                if (d < 0 || Math.abs(d - durationS) > DURATION_TOLERANCE_S) continue;
            }
            return s;
        }
        return null;
    }

    /** The synced text of one LRCLIB record, or null (instrumental, plain only). */
    static String syncedOf(org.json.JSONObject o) {
        if (o == null || o.optBoolean("instrumental", false)) return null;
        if (o.isNull("syncedLyrics")) return null;
        String s = o.optString("syncedLyrics", "");
        return s.trim().isEmpty() ? null : s;
    }

    /** The first search hit with synced lines whose length matches the
     * track's (when the track's length is known). */
    static String pickSynced(org.json.JSONArray hits, int durationS) {
        if (hits == null) return null;
        for (int i = 0; i < hits.length(); i++) {
            org.json.JSONObject o = hits.optJSONObject(i);
            String s = syncedOf(o);
            if (s == null) continue;
            if (durationS > 0) {
                double d = o.optDouble("duration", -1);
                if (d < 0 || Math.abs(d - durationS) > DURATION_TOLERANCE_S) continue;
            }
            return s;
        }
        return null;
    }

    private static final class Http {
        final int code; final String body;
        Http(int code, String body) { this.code = code; this.body = body; }
    }

    private static Http get(Context app, String path) {
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) new java.net.URL(BASE + path).openConnection();
            c.setRequestProperty("User-Agent", userAgent(app));
            c.setConnectTimeout(8000); c.setReadTimeout(8000);
            int code = c.getResponseCode();
            if (code != 200) return new Http(code, null);
            try (java.io.InputStream in = c.getInputStream()) {
                return new Http(code, new String(readAllBytes(in), StandardCharsets.UTF_8));
            }
        } catch (Throwable t) {
            Log.w(TAG, "lyrics fetch: " + t);
            return null;
        } finally {
            // Frees the socket, also after a 404 (no lyrics), whose body
            // is never read.
            if (c != null) c.disconnect();
        }
    }

    private static synchronized String userAgent(Context app) {
        if (userAgent == null) {
            String ver = "?";
            try { ver = app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName; }
            catch (android.content.pm.PackageManager.NameNotFoundException e) {
                Log.w(TAG, "lyrics version lookup: " + e);
            }
            userAgent = "DriveAssist/" + ver + " (+https://github.com/SuspiciousRepair/drive_assist)";
        }
        return userAgent;
    }

    /** Track ids are made file-safe for the cache file name. */
    static String safeName(String id) {
        return id.replaceAll("[^A-Za-z0-9_-]", "_");
    }

    private static String read(File f) {
        try { return new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8); }
        catch (Throwable t) { return null; }
    }

    private static byte[] readAllBytes(java.io.InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    private static String enc(String s) {
        try { return java.net.URLEncoder.encode(s, "UTF-8"); }
        catch (Exception e) { return s; }
    }
}
