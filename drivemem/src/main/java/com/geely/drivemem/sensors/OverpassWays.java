package com.geely.drivemem.sensors;

import java.io.IOException;
import java.io.Reader;
import java.util.HashMap;
import java.util.Map;

/** Reads the ways of an Overpass {@code out tags geom} JSON answer one at a
 * time, without holding the whole answer in memory.
 *
 * Why not org.json: one 0.5 deg tile of São Paulo roads with a speed limit
 * is about 14 MB of JSON (140 000 points). As one org.json tree that is tens
 * of MB of heap on the head unit, for data that ends up as about 1 MB of
 * numbers. This reader keeps only the way being read.
 *
 * It is a small general JSON reader: values it does not need (other element
 * types, other fields, nested objects) are skipped whatever their shape.
 * Only the top level {@code elements} array is read. */
public final class OverpassWays {
    private OverpassWays() {}

    /** Gets one way: its tags, and its points in order (NaN where Overpass
     * wrote {@code null} for a point outside the query area). */
    public interface Sink { void onWay(Map<String, String> tags, double[] lat, double[] lon); }

    /** Reads the whole answer. Returns the number of ways given to the sink.
     * Throws when the server says the query failed: Overpass then still
     * answers 200, with the ways it got so far and a {@code remark} naming
     * the error, and a cut answer must not be kept as the tile. */
    public static int read(Reader in, Sink sink) throws IOException {
        Parser p = new Parser(in);
        int ways = 0;
        String remark = null;
        p.expect('{');
        if (p.peekSkip() == '}') { p.next(); return 0; }
        while (true) {
            String key = p.readString();
            p.expect(':');
            if ("elements".equals(key)) {
                ways += readElements(p, sink);
            } else if ("remark".equals(key) && p.peekSkip() == '"') {
                remark = p.readString();
            } else {
                p.skipValue();
            }
            int c = p.nextSkip();
            if (c == '}') break;
            if (c != ',') throw p.error("expected , or }");
        }
        if (remark != null && remark.toLowerCase(java.util.Locale.ROOT).contains("error")) {
            throw new IOException("overpass: " + remark);
        }
        return ways;
    }

    private static int readElements(Parser p, Sink sink) throws IOException {
        int ways = 0;
        p.expect('[');
        if (p.peekSkip() == ']') { p.next(); return 0; }
        while (true) {
            if (readElement(p, sink)) ways++;
            int c = p.nextSkip();
            if (c == ']') return ways;
            if (c != ',') throw p.error("expected , or ]");
        }
    }

    private static boolean readElement(Parser p, Sink sink) throws IOException {
        p.expect('{');
        String type = null;
        Map<String, String> tags = new HashMap<>();
        double[] lat = new double[0], lon = new double[0];
        int n = 0;
        if (p.peekSkip() == '}') { p.next(); return false; }
        while (true) {
            String key = p.readString();
            p.expect(':');
            if ("type".equals(key) && p.peekSkip() == '"') {
                type = p.readString();
            } else if ("tags".equals(key) && p.peekSkip() == '{') {
                readTags(p, tags);
            } else if ("geometry".equals(key) && p.peekSkip() == '[') {
                p.expect('[');
                lat = new double[64];
                lon = new double[64];
                if (p.peekSkip() == ']') {
                    p.next();
                } else {
                    while (true) {
                        if (n == lat.length) {
                            lat = java.util.Arrays.copyOf(lat, n * 2);
                            lon = java.util.Arrays.copyOf(lon, n * 2);
                        }
                        double[] ll = readPoint(p);
                        lat[n] = ll[0];
                        lon[n] = ll[1];
                        n++;
                        int c = p.nextSkip();
                        if (c == ']') break;
                        if (c != ',') throw p.error("expected , or ] in geometry");
                    }
                }
            } else {
                p.skipValue();
            }
            int c = p.nextSkip();
            if (c == '}') break;
            if (c != ',') throw p.error("expected , or } in element");
        }
        if (!"way".equals(type)) return false;
        sink.onWay(tags, java.util.Arrays.copyOf(lat, n), java.util.Arrays.copyOf(lon, n));
        return true;
    }

    private static void readTags(Parser p, Map<String, String> tags) throws IOException {
        p.expect('{');
        if (p.peekSkip() == '}') { p.next(); return; }
        while (true) {
            String k = p.readString();
            p.expect(':');
            if (p.peekSkip() == '"') tags.put(k, p.readString()); else p.skipValue();
            int c = p.nextSkip();
            if (c == '}') return;
            if (c != ',') throw p.error("expected , or } in tags");
        }
    }

    /** {"lat": .., "lon": ..} or null. */
    private static double[] readPoint(Parser p) throws IOException {
        double lat = Double.NaN, lon = Double.NaN;
        if (p.peekSkip() != '{') {
            p.skipValue();
            return new double[]{lat, lon};
        }
        p.expect('{');
        if (p.peekSkip() == '}') { p.next(); return new double[]{lat, lon}; }
        while (true) {
            String k = p.readString();
            p.expect(':');
            if ("lat".equals(k)) lat = p.readNumber();
            else if ("lon".equals(k)) lon = p.readNumber();
            else p.skipValue();
            int c = p.nextSkip();
            if (c == '}') return new double[]{lat, lon};
            if (c != ',') throw p.error("expected , or } in point");
        }
    }

    /** A minimal pull reader over a character stream, one character of look-ahead. */
    static final class Parser {
        private final Reader in;
        private int peeked = -2;
        private long pos;
        private final StringBuilder sb = new StringBuilder();

        Parser(Reader in) { this.in = in; }

        int next() throws IOException {
            int c;
            if (peeked != -2) { c = peeked; peeked = -2; } else c = in.read();
            pos++;
            return c;
        }

        int peek() throws IOException {
            if (peeked == -2) peeked = in.read();
            return peeked;
        }

        int peekSkip() throws IOException {
            while (true) {
                int c = peek();
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') { next(); continue; }
                return c;
            }
        }

        int nextSkip() throws IOException {
            peekSkip();
            return next();
        }

        void expect(char want) throws IOException {
            int c = nextSkip();
            if (c != want) throw error("expected " + want);
        }

        IOException error(String what) {
            return new IOException("overpass json: " + what + " at " + pos);
        }

        String readString() throws IOException {
            expect('"');
            sb.setLength(0);
            while (true) {
                int c = next();
                if (c < 0) throw error("end inside string");
                if (c == '"') return sb.toString();
                if (c != '\\') { sb.append((char) c); continue; }
                int e = next();
                switch (e) {
                    case '"': case '\\': case '/': sb.append((char) e); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case 'u': {
                        int v = 0;
                        for (int i = 0; i < 4; i++) {
                            int h = Character.digit(next(), 16);
                            if (h < 0) throw error("bad \\u escape");
                            v = v * 16 + h;
                        }
                        sb.append((char) v);
                        break;
                    }
                    default: throw error("bad escape");
                }
            }
        }

        double readNumber() throws IOException {
            peekSkip();
            sb.setLength(0);
            while (true) {
                int c = peek();
                if ((c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') {
                    sb.append((char) next());
                } else break;
            }
            if (sb.length() == 0) {
                // null or another word: no number here.
                skipValue();
                return Double.NaN;
            }
            try {
                return Double.parseDouble(sb.toString());
            } catch (NumberFormatException ex) {
                throw error("bad number");
            }
        }

        void skipValue() throws IOException {
            int c = peekSkip();
            if (c == '"') { readString(); return; }
            if (c == '{' || c == '[') {
                int depth = 0;
                while (true) {
                    int d = peekSkip();
                    if (d < 0) throw error("end inside value");
                    if (d == '"') { readString(); continue; }
                    next();
                    if (d == '{' || d == '[') depth++;
                    else if (d == '}' || d == ']') { if (--depth == 0) return; }
                }
            }
            // number, true, false, null
            boolean any = false;
            while (true) {
                int d = peek();
                if (d < 0 || d == ',' || d == '}' || d == ']' || d == ' ' || d == '\n' || d == '\r' || d == '\t') break;
                next();
                any = true;
            }
            if (!any) throw error("expected a value");
        }
    }
}
