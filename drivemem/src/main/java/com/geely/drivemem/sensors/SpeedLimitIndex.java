package com.geely.drivemem.sensors;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Speed limits of the roads in one map tile, from OpenStreetMap
 * {@code maxspeed}, and the lookup "what is the limit where the car is".
 *
 * Pure Java (no Android), so it is tested on the PC.
 *
 * Checked on the owner's trips on 2026-12-02: of 2001 trip points at 60 km/h
 * or more, 97 % matched a road that has a limit in OSM (motorways 100 %,
 * main roads 91 %, motorway ramps only 38 %). The same rules as here: the
 * nearest road within {@link #MAX_DIST_M}, going the same way within
 * {@link #MAX_ANGLE_DEG}.
 *
 * Kept as flat arrays (about 1 MB for the São Paulo tile) and saved to a
 * file in that form, so the car does not parse JSON again. */
public final class SpeedLimitIndex {
    /** Roads further than this from the car are not the car's road. */
    public static final double MAX_DIST_M = 30.0;
    /** The car's heading and the road's direction must agree this well. */
    public static final double MAX_ANGLE_DEG = 35.0;
    /** A road whose first or last point the car has passed by more than this
     * is not the car's road: right after a turn at a T, the end of the
     * street on the other side was the nearest road for a while. */
    static final double END_SLACK_M = 8.0;
    /** Grid cell for the lookup, about 550 m: much more than MAX_DIST_M, so
     * the cell and its 8 neighbours always hold every road within reach. */
    static final double CELL_DEG = 0.005;
    private static final int MAGIC = 0x53504c32; // "SPL2"; a file with another magic is dropped and downloaded again

    private final int[] lat6, lon6;       // all points, 1e-6 deg
    private final int[] wayStart;         // first point of each way; wayStart[nWays] = nPoints
    private final short[] fwd, bwd;       // km/h along / against the point order; 0 = none
    private final byte[] oneway;          // 0 both ways, 1 along only, -1 against only
    private final int[] nameIdx;          // index into names, -1 = no name
    private final String[] names;         // each road name once
    private final HashMap<Long, int[]> grid = new HashMap<>(); // cell -> first points of segments

    private SpeedLimitIndex(int[] lat6, int[] lon6, int[] wayStart, short[] fwd, short[] bwd, byte[] oneway,
                            int[] nameIdx, String[] names) {
        this.lat6 = lat6; this.lon6 = lon6; this.wayStart = wayStart;
        this.fwd = fwd; this.bwd = bwd; this.oneway = oneway;
        this.nameIdx = nameIdx; this.names = names;
        buildGrid();
    }

    public int wayCount() { return fwd.length; }
    public int pointCount() { return lat6.length; }

    // ---- the OSM tags ----

    /** km/h from one OSM maxspeed value, or 0 when it is not one number:
     * "80", "80 km/h", "50 mph" give numbers; "BR:urban", "none", "walk",
     * "signals", "60;80" give 0. */
    public static int parseMaxspeed(String v) {
        if (v == null) return 0;
        String s = v.trim().toLowerCase(Locale.ROOT);
        boolean mph = false;
        if (s.endsWith("mph")) { mph = true; s = s.substring(0, s.length() - 3).trim(); }
        else if (s.endsWith("km/h")) s = s.substring(0, s.length() - 4).trim();
        else if (s.endsWith("kmh")) s = s.substring(0, s.length() - 3).trim();
        else if (s.endsWith("kph")) s = s.substring(0, s.length() - 3).trim();
        if (s.isEmpty()) return 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return 0;
        }
        int n;
        try { n = Integer.parseInt(s); } catch (NumberFormatException e) { return 0; }
        if (mph) n = (int) Math.round(n * 1.609344);
        return (n >= 5 && n <= 200) ? n : 0;
    }

    /** 1 when the way is one-way along its point order, -1 against it, 0
     * when both ways. Motorways and roundabouts are one-way unless tagged
     * otherwise (the OSM default). */
    public static int onewayOf(Map<String, String> tags) {
        String o = tags.get("oneway");
        if (o != null) {
            String s = o.trim().toLowerCase(Locale.ROOT);
            if (s.equals("yes") || s.equals("true") || s.equals("1")) return 1;
            if (s.equals("-1") || s.equals("reverse")) return -1;
            return 0;
        }
        String hw = tags.get("highway");
        if ("motorway".equals(hw) || "motorway_link".equals(hw)) return 1;
        if ("roundabout".equals(tags.get("junction"))) return 1;
        return 0;
    }

    /** The road's name for people: its {@code name}, else its number
     * ({@code ref}, e.g. "SP-348"), else null. */
    public static String nameOf(Map<String, String> tags) {
        String n = tags.get("name");
        if (n == null || n.trim().isEmpty()) n = tags.get("ref");
        if (n == null) return null;
        n = n.trim();
        return n.isEmpty() ? null : n;
    }

    // ---- building ----

    public static final class Builder implements OverpassWays.Sink {
        private int[] lat6 = new int[1024], lon6 = new int[1024];
        private int nPoints;
        private int[] wayStart = new int[256];
        private short[] fwd = new short[256], bwd = new short[256];
        private byte[] oneway = new byte[256];
        private int[] nameIdx = new int[256];
        private final java.util.ArrayList<String> names = new java.util.ArrayList<>();
        private final HashMap<String, Integer> namePos = new HashMap<>();
        private int nWays;

        /** Adds one OSM way. Ways with no usable limit, or with fewer than two
         * points, are left out. Points that are NaN split nothing: they are
         * dropped, which joins their neighbours (Overpass only gives null for
         * points outside the asked area, at the ends of a way). */
        @Override public void onWay(Map<String, String> tags, double[] lat, double[] lon) {
            int all = parseMaxspeed(tags.get("maxspeed"));
            int f = parseMaxspeed(tags.get("maxspeed:forward"));
            int b = parseMaxspeed(tags.get("maxspeed:backward"));
            if (f == 0) f = all;
            if (b == 0) b = all;
            if (f == 0 && b == 0) return;
            int start = nPoints;
            int n = Math.min(lat.length, lon.length);
            for (int i = 0; i < n; i++) {
                if (!Double.isFinite(lat[i]) || !Double.isFinite(lon[i])) continue;
                if (nPoints == lat6.length) {
                    lat6 = Arrays.copyOf(lat6, nPoints * 2);
                    lon6 = Arrays.copyOf(lon6, nPoints * 2);
                }
                lat6[nPoints] = (int) Math.round(lat[i] * 1e6);
                lon6[nPoints] = (int) Math.round(lon[i] * 1e6);
                nPoints++;
            }
            if (nPoints - start < 2) { nPoints = start; return; }
            if (nWays + 1 >= wayStart.length) {
                int cap = wayStart.length * 2;
                wayStart = Arrays.copyOf(wayStart, cap);
                fwd = Arrays.copyOf(fwd, cap);
                bwd = Arrays.copyOf(bwd, cap);
                oneway = Arrays.copyOf(oneway, cap);
                nameIdx = Arrays.copyOf(nameIdx, cap);
            }
            wayStart[nWays] = start;
            fwd[nWays] = (short) f;
            bwd[nWays] = (short) b;
            oneway[nWays] = (byte) onewayOf(tags);
            String name = nameOf(tags);
            Integer at = name == null ? null : namePos.get(name);
            if (name != null && at == null) { at = names.size(); names.add(name); namePos.put(name, at); }
            nameIdx[nWays] = at == null ? -1 : at;
            nWays++;
        }

        public SpeedLimitIndex build() {
            int[] ws = Arrays.copyOf(wayStart, nWays + 1);
            ws[nWays] = nPoints;
            return new SpeedLimitIndex(Arrays.copyOf(lat6, nPoints), Arrays.copyOf(lon6, nPoints), ws,
                Arrays.copyOf(fwd, nWays), Arrays.copyOf(bwd, nWays), Arrays.copyOf(oneway, nWays),
                Arrays.copyOf(nameIdx, nWays), names.toArray(new String[0]));
        }
    }

    private static long cellKey(long cLat, long cLon) { return (cLat << 32) ^ (cLon & 0xffffffffL); }
    private static long cellOf(int v6) { return (long) Math.floor(v6 / 1e6 / CELL_DEG); }

    private void buildGrid() {
        HashMap<Long, int[]> tmp = new HashMap<>();
        HashMap<Long, Integer> fill = new HashMap<>();
        for (int w = 0; w < fwd.length; w++) {
            for (int i = wayStart[w]; i < wayStart[w + 1] - 1; i++) {
                long la0 = cellOf(Math.min(lat6[i], lat6[i + 1])), la1 = cellOf(Math.max(lat6[i], lat6[i + 1]));
                long lo0 = cellOf(Math.min(lon6[i], lon6[i + 1])), lo1 = cellOf(Math.max(lon6[i], lon6[i + 1]));
                for (long a = la0; a <= la1; a++) {
                    for (long o = lo0; o <= lo1; o++) {
                        long k = cellKey(a, o);
                        int[] arr = tmp.get(k);
                        int f = fill.getOrDefault(k, 0);
                        if (arr == null) arr = new int[4];
                        else if (f == arr.length) arr = Arrays.copyOf(arr, f * 2);
                        arr[f] = i;
                        tmp.put(k, arr);
                        fill.put(k, f + 1);
                    }
                }
            }
        }
        for (Map.Entry<Long, int[]> e : tmp.entrySet()) {
            grid.put(e.getKey(), Arrays.copyOf(e.getValue(), fill.get(e.getKey())));
        }
    }

    // ---- lookup ----

    /** The limit in km/h on the road the car is on, or 0 when no road with a
     * limit is close enough and going the car's way. {@code bearingDeg} NaN
     * means the heading is not known: then any direction counts. */
    public int limitAt(double lat, double lon, double bearingDeg) {
        return limitOf(match(lat, lon, bearingDeg));
    }

    /** One search for both answers: the match for {@link #limitOf} and
     * {@link #nameOf}. */
    public long matchAt(double lat, double lon, double bearingDeg) { return match(lat, lon, bearingDeg); }

    /** The limit of a {@link #matchAt} result, or 0. */
    public static int limitOf(long m) { return m < 0 ? 0 : (int) (m & 0xffff); }

    /** The road name of a {@link #matchAt} result, or null. */
    public String nameOf(long m) {
        if (m < 0) return null;
        int n = nameIdx[(int) (m >>> 16)];
        return n < 0 ? null : names[n];
    }

    /** The name of the road {@link #limitAt} picks, or null (no road, or a
     * road with no name and no number). */
    public String nameAt(double lat, double lon, double bearingDeg) {
        return nameOf(match(lat, lon, bearingDeg));
    }

    /** The nearest road with a limit going the car's way, as (way << 16 |
     * limit), or -1 when none. */
    private long match(double lat, double lon, double bearingDeg) {
        long cLat = (long) Math.floor(lat / CELL_DEG), cLon = (long) Math.floor(lon / CELL_DEG);
        double kx = Math.cos(Math.toRadians(lat)) * 111_320.0, ky = 110_540.0;
        double best = Double.MAX_VALUE;
        long bestMatch = -1;
        for (long a = cLat - 1; a <= cLat + 1; a++) {
            for (long o = cLon - 1; o <= cLon + 1; o++) {
                int[] segs = grid.get(cellKey(a, o));
                if (segs == null) continue;
                for (int i : segs) {
                    double ax = (lon6[i] / 1e6 - lon) * kx, ay = (lat6[i] / 1e6 - lat) * ky;
                    double bx = (lon6[i + 1] / 1e6 - lon) * kx, by = (lat6[i + 1] / 1e6 - lat) * ky;
                    double dx = bx - ax, dy = by - ay, len2 = dx * dx + dy * dy;
                    double raw = len2 == 0 ? 0 : -(ax * dx + ay * dy) / len2;
                    double t = Math.max(0, Math.min(1, raw));
                    double d = Math.hypot(ax + t * dx, ay + t * dy);
                    if (d > MAX_DIST_M || d >= best) continue;
                    int w = wayOf(i);
                    double len = Math.sqrt(len2);
                    if (raw < 0 && i == wayStart[w] && -raw * len > END_SLACK_M) continue;
                    if (raw > 1 && i + 2 == wayStart[w + 1] && (raw - 1) * len > END_SLACK_M) continue;
                    int lim = limitFor(w, dx, dy, bearingDeg);
                    if (lim <= 0) continue;
                    best = d;
                    bestMatch = ((long) w << 16) | lim;
                }
            }
        }
        return bestMatch;
    }

    /** The limit of way {@code w} for a car with this heading on a segment
     * pointing (dx east, dy north), or 0 when the car does not go that way. */
    private int limitFor(int w, double dx, double dy, double bearingDeg) {
        if (Double.isNaN(bearingDeg)) {
            // Heading unknown: only an answer that holds both ways.
            if (oneway[w] == 1) return fwd[w];
            if (oneway[w] == -1) return bwd[w];
            return fwd[w] == bwd[w] ? fwd[w] : 0;
        }
        double seg = Math.toDegrees(Math.atan2(dx, dy));
        double diff = Math.abs(((bearingDeg - seg) % 360 + 540) % 360 - 180);
        if (diff <= MAX_ANGLE_DEG && oneway[w] != -1) return fwd[w];
        if (diff >= 180 - MAX_ANGLE_DEG && oneway[w] != 1) return bwd[w];
        return 0;
    }

    private int wayOf(int point) {
        int i = Arrays.binarySearch(wayStart, point);
        if (i >= 0) {
            // Empty ways cannot exist (two points at least), so this is the way.
            return i;
        }
        return -i - 2;
    }

    // ---- file ----

    public void write(DataOutputStream out) throws IOException {
        out.writeInt(MAGIC);
        out.writeInt(fwd.length);
        out.writeInt(lat6.length);
        for (int i = 0; i <= fwd.length; i++) out.writeInt(wayStart[i]);
        for (int i = 0; i < fwd.length; i++) {
            out.writeShort(fwd[i]);
            out.writeShort(bwd[i]);
            out.writeByte(oneway[i]);
            out.writeInt(nameIdx[i]);
        }
        for (int i = 0; i < lat6.length; i++) {
            out.writeInt(lat6[i]);
            out.writeInt(lon6[i]);
        }
        out.writeInt(names.length);
        for (String n : names) out.writeUTF(n);
    }

    public static SpeedLimitIndex read(DataInputStream in) throws IOException {
        if (in.readInt() != MAGIC) throw new IOException("not a speed limit file");
        int ways = in.readInt(), points = in.readInt();
        // Bounded by what the file can hold (13 bytes a way, 8 a point), so
        // a broken header cannot ask for hundreds of MB of arrays.
        int room = in.available();
        if (ways < 0 || points < 0 || ways > 10_000_000 || points > 50_000_000
                || (room > 0 && (ways * 13L > room || points * 8L > room))) throw new IOException("bad sizes");
        int[] ws = new int[ways + 1];
        for (int i = 0; i <= ways; i++) ws[i] = in.readInt();
        short[] f = new short[ways], b = new short[ways];
        byte[] o = new byte[ways];
        int[] ni = new int[ways];
        for (int i = 0; i < ways; i++) {
            f[i] = in.readShort();
            b[i] = in.readShort();
            o[i] = in.readByte();
            ni[i] = in.readInt();
        }
        int[] la = new int[points], lo = new int[points];
        for (int i = 0; i < points; i++) {
            la[i] = in.readInt();
            lo[i] = in.readInt();
        }
        int nNames = in.readInt();
        if (nNames < 0 || nNames > ways) throw new IOException("bad names");
        String[] names = new String[nNames];
        for (int i = 0; i < nNames; i++) names[i] = in.readUTF();
        for (int i = 0; i < ways; i++) {
            if (ws[i] < 0 || ws[i + 1] > points || ws[i + 1] - ws[i] < 2) throw new IOException("bad way " + i);
            if (ni[i] < -1 || ni[i] >= nNames) throw new IOException("bad name of way " + i);
        }
        return new SpeedLimitIndex(la, lo, ws, f, b, o, ni, names);
    }

    // ---- the Overpass question ----

    /** Roads that can carry a speed limit worth knowing, with a limit tag.
     * Same coarse tile as tolls ({@link TollMatcher#tileBounds}): the exact
     * route never leaves the car. */
    public static String overpassQuery(String tileKey) {
        double[] b = TollMatcher.tileBounds(tileKey);
        String box = String.format(Locale.US, "(%.4f,%.4f,%.4f,%.4f)", b[0], b[1], b[2], b[3]);
        String roads = "way[\"highway\"~\"^(motorway|trunk|primary|secondary|tertiary)(_link)?$\"]";
        return "[out:json][timeout:120];("
            + roads + "[\"maxspeed\"]" + box + ";"
            + roads + "[\"maxspeed:forward\"]" + box + ";"
            + roads + "[\"maxspeed:backward\"]" + box + ";"
            + ");out tags geom;";
    }
}
