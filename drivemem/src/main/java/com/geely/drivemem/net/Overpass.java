package com.geely.drivemem.net;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** The public OpenStreetMap Overpass servers, shared by every OSM lookup
 * (tolls, speed limits): one server list, one "last server that answered",
 * one age for a saved tile. Callers send only coarse 0.5 deg tiles. */
public final class Overpass {
    private Overpass() {}

    public static final String[] URLS = {
        "https://overpass.openstreetmap.fr/api/interpreter",
        "https://overpass-api.de/api/interpreter",
        "https://overpass.private.coffee/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter",
        "https://maps.mail.ru/osm/tools/overpass/api/interpreter"
    };
    /** A saved tile (toll places, speed limits) is asked for again after this. */
    public static final long TILE_TTL_MS = 30L * 24 * 60 * 60_000L;

    /** Whether the car has a network now. */
    public static boolean hasNetwork(android.content.Context ctx) {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                ctx.getSystemService(android.content.Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            android.net.NetworkInfo ni = cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Throwable t) { return false; }
    }

    public static final String USER_AGENT = "DriveAssist/1.0 (+https://github.com/SuspiciousRepair/drive_assist)";

    /** Reads one answer as a stream. */
    public interface Body { void read(InputStream in) throws IOException; }

    private static volatile int lastGood = 0;

    /** Sends {@code ql} to each server in turn, starting with the last one
     * that answered, until one answers 200 and {@code body} reads it without
     * an error. Returns null on success, else the last error. */
    public static String post(String ql, int readTimeoutMs, Body body) {
        String err = "no server";
        int n = URLS.length;
        int start = lastGood % n;
        for (int k = 0; k < n; k++) {
            int idx = (start + k) % n;
            HttpURLConnection conn = null;
            try {
                byte[] req = ("data=" + URLEncoder.encode(ql, "UTF-8")).getBytes(StandardCharsets.UTF_8);
                conn = (HttpURLConnection) new URL(URLS[idx]).openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(8_000);
                conn.setReadTimeout(readTimeoutMs);
                conn.setDoOutput(true);
                conn.setRequestProperty("User-Agent", USER_AGENT);
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
                try (OutputStream os = conn.getOutputStream()) { os.write(req); }
                int code = conn.getResponseCode();
                if (code != 200) { err = "HTTP " + code; continue; }
                try (InputStream in = conn.getInputStream()) { body.read(in); }
                lastGood = idx;
                return null;
            } catch (Throwable t) {
                err = t.getClass().getSimpleName();
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return err;
    }
}
