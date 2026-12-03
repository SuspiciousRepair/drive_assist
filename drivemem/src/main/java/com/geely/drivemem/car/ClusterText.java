package com.geely.drivemem.car;

import android.content.Context;
import android.util.Log;

import com.geely.drivemem.sensors.SpeedLimitHub;
import com.geely.drivemem.state.CarState;
import com.geely.drivemem.state.MusicState;
import com.geely.drivemem.util.Prefs;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * The road speed limit on the cluster, in its music area: the limit on the
 * song line, the road's name on the singer line.
 *
 * The cluster has no place of its own for a limit: the car's navigation
 * values reach the CAN bus but this cluster shows none of them (tested
 * 2026-12-02). What it does show is the song text the head unit sends
 * through MCU_CAN_PRIVATE, so the limit goes there.
 *
 * Shown only out of Park, while the switch and road.speed_limit have a
 * value. The car's media app sends the real song again at every song change
 * and at no other time, so the limit is sent again every REFRESH_MS while it
 * is shown. When the limit goes (Park, no road, switch off) the real song is
 * sent back from MusicState; with no song known (the music card hid it) an
 * empty song is sent, so the limit never stays behind.
 *
 * The cluster's music area shows only while music plays: with no music,
 * there is no limit either.
 */
public final class ClusterText {
    private static final String TAG = "DriveMem";

    /** VHAL MCU_CAN_PRIVATE: bytes, the head unit's private channel to the cluster. */
    static final int MCU_CAN_PRIVATE = 0x2170a047;
    static final long REFRESH_MS = 5_000L;
    /** Most characters one line carries (5 bits of length). */
    static final int MAX_CHARS = 31;

    private static Context app;
    private static boolean subscribed;
    // Car thread only.
    private static String shown;   // our song line on the cluster now, null = not ours
    private static String shownName = " ";

    private ClusterText() {}

    public static synchronized void ensureSubscribed(Context ctx) {
        if (subscribed) return;
        subscribed = true;
        app = ctx.getApplicationContext();
        EntityBus.subscribe(SpeedLimitHub.LIMIT, (key, reading) -> update());
        EntityBus.subscribe(SpeedLimitHub.NAME, (key, reading) -> update());
        CarState.addListener(parked -> CarActor.get(app).runOnCarThread(ClusterText::update));
    }

    /** The switch changed (Config). */
    public static void onSwitch(Context ctx) {
        if (app == null) app = ctx.getApplicationContext();
        CarActor.get(app).runOnCarThread(ClusterText::update);
    }

    private static final Runnable refresh = ClusterText::refresh;

    private static void update() {
        CarActor.Reading r = CarActor.get(app).get(SpeedLimitHub.LIMIT);
        Integer limit = r.status == CarActor.Reading.Status.OK && r.value instanceof Number
            ? ((Number) r.value).intValue() : null;
        String want = wanted(Prefs.getClusterSpeedLimit(app), CarState.isParked(), limit);
        CarActor.Reading n = CarActor.get(app).get(SpeedLimitHub.NAME);
        String name = singerLine(n.status == CarActor.Reading.Status.OK ? String.valueOf(n.value) : null);
        if (java.util.Objects.equals(want, shown) && (want == null || name.equals(shownName))) return;
        CarActor.get(app).cancelOnCarThread(refresh);
        if (want != null) {
            shown = want;
            shownName = name;
            send(want, name, " ");
            CarActor.get(app).runOnCarThreadDelayed(refresh, REFRESH_MS);
        } else {
            shown = null;
            if (MusicState.title() != null) send(MusicState.title(), MusicState.artist(), MusicState.album());
            else send(" ", " ", " ");
        }
    }

    private static void refresh() {
        if (shown == null) return;
        send(shown, shownName, " ");
        CarActor.get(app).runOnCarThreadDelayed(refresh, REFRESH_MS);
    }

    private static void send(String title, String artist, String album) {
        CarAccess c = CarActor.get(app).rawAccess();
        if (c == null || !c.isReady()) return;
        boolean ok = c.setBytesRaw(MCU_CAN_PRIVATE, 0, mediaMessage(title, artist, album));
        if (!ok) Log.w(TAG, "cluster text: write failed");
    }

    /** The singer line: the road's name, or a space (an empty line shows
     * nothing; the cluster was not tried with no text at all). The kind of
     * road in front ("Rua", "Alameda", ...) and a "da/do/dos" after it are
     * dropped: the line is short, and the kind tells the driver nothing. */
    static String singerLine(String roadName) {
        if (roadName == null || roadName.trim().isEmpty()) return " ";
        return shortName(roadName.trim());
    }

    /** First words dropped from a road name: Portuguese and Spanish kinds of
     * road, also abbreviated (lower case, without a final dot). */
    private static final java.util.Set<String> KINDS = new java.util.HashSet<>(java.util.Arrays.asList(
        "rua", "r", "avenida", "av", "alameda", "al", "travessa", "tv", "trav",
        "estrada", "estr", "est", "rodovia", "rod", "praça", "praca", "pça", "pca",
        "largo", "lgo", "viela", "viaduto", "ponte", "marginal", "via", "acesso",
        "calle", "carrera", "camino", "avda", "pasaje", "paseo"));
    private static final java.util.Set<String> LINKS = new java.util.HashSet<>(java.util.Arrays.asList(
        "de", "da", "do", "das", "dos", "del", "la", "las", "los"));

    static String shortName(String name) {
        String[] w = name.split("\\s+");
        int i = 0;
        if (w.length > 1 && KINDS.contains(word(w[0]))) i = 1;
        while (i > 0 && i < w.length - 1 && LINKS.contains(word(w[i]))) i++;
        if (i == 0 || LINKS.contains(word(w[i]))) return name;   // nothing real left
        StringBuilder b = new StringBuilder();
        for (int k = i; k < w.length; k++) { if (b.length() > 0) b.append(' '); b.append(w[k]); }
        return b.toString();
    }

    private static String word(String w) {
        String s = w.toLowerCase(java.util.Locale.ROOT);
        return s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
    }

    /** The cluster text wanted now: the limit out of Park with the switch on,
     * else null (the real song). */
    static String wanted(boolean enabled, boolean parked, Integer limitKmh) {
        if (!enabled || parked || limitKmh == null || limitKmh <= 0) return null;
        return limitKmh + " km/h";
    }

    /**
     * The song message the car's media app sends, rebuilt byte for byte from
     * real ones (2026-12-02): {@code 01 LL HH} (payload length, little
     * endian), then one block each for the song (kind 0), the singer (1) and
     * the album (2). A block is a run of 8-byte CAN frames: the first is
     * {@code 07, chars<<3 | kind<<1} and 6 text bytes, the next ones a
     * counter {@code n<<4} and 7 bytes. The text is UTF-16LE and is followed
     * by one check byte, the sum of every byte of the block before it.
     * The album is sent but this cluster does not show it.
     */
    static byte[] mediaMessage(String title, String artist, String album) {
        return mediaMessage(0x07, title, artist, album);
    }

    /** {@code first}: the first byte of each block; the car's app sends 0x07,
     * and 0x08 once in a while (meaning not known). */
    static byte[] mediaMessage(int first, String title, String artist, String album) {
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        block(payload, title, 0, first);
        block(payload, artist, 1, first);
        block(payload, album, 2, first);
        int n = payload.size();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0x01);
        out.write(n & 0xff);
        out.write(n >> 8);
        byte[] p = payload.toByteArray();
        out.write(p, 0, p.length);
        return out.toByteArray();
    }

    static void block(ByteArrayOutputStream out, String text, int kind, int first) {
        String s = text == null ? "" : text;
        if (s.length() > MAX_CHARS) s = s.substring(0, MAX_CHARS);
        byte[] t = s.getBytes(StandardCharsets.UTF_16LE);
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(first);
        b.write((s.length() << 3) | (kind << 1));
        int i = Math.min(6, t.length);
        b.write(t, 0, i);
        int seq = 1;
        while (i < t.length) {
            int len = Math.min(7, t.length - i);
            b.write(seq++ << 4);
            b.write(t, i, len);
            i += len;
        }
        // The check byte goes right after the text, in a new frame when the
        // last one is full; the frame counter counts in the sum.
        if (b.size() % 8 == 0) b.write(seq << 4);
        int sum = 0;
        for (byte x : b.toByteArray()) sum += x & 0xff;
        b.write(sum & 0xff);
        while (b.size() % 8 != 0) b.write(0);
        byte[] bytes = b.toByteArray();
        out.write(bytes, 0, bytes.length);
    }
}
