package com.geely.drivemem.car;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** The head unit's own screen temperature, as the car gives it, into the hub
 * (CLAUDE.md rule 7) and into files/screen-temp.tsv.
 *
 * Why: the screen sits in the cabin, so its temperature follows the cabin's.
 * The log is there to learn the unit and the range, next to the outside
 * temperature, before anything is shown or stored in car.db.
 *
 * VHAL 557885075 (0x2140a693, MCU_DISPLAY_TEMP_VAL), integer. Seen on
 * 2026-12-01, one evening drive: 2249, 2110, 2097, 2051, falling slowly.
 * The unit is NOT known. 0.01 degC is a guess (22.5 to 20.5 degC), so the
 * number is kept raw. The car sends MCU_DISPLAY_HIGH_TEMP_WARN (557885074)
 * with it; that one is not read here. */
public final class ScreenTempHub {
    private ScreenTempHub() {}

    private static final String TAG = "DriveMem";

    /** MCU_DISPLAY_TEMP_VAL (0x2140a693). */
    static final int PROP_TEMP = 557885075;
    static final int POLL_MS = 60_000;

    /** Hub key: the screen temperature, the car's raw number (Integer). */
    public static final String RAW = "car.screen_temp_raw";

    static final String FILE = "screen-temp.tsv";
    private static final String PREV_FILE = "screen-temp.prev.tsv";
    private static final long CAP_BYTES = 1024L * 1024;
    static final String HEADER = "wall\tts_ms\tscreen_raw\toutside_c";
    private static final ThreadLocal<SimpleDateFormat> FMT =
        ThreadLocal.withInitial(() -> new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US));

    private static volatile boolean subscribed;

    static void register(CarActor a) {
        a.registerPoll(RAW, POLL_MS, ScreenTempHub::read);
    }

    private static CarActor.Reading read(CarAccess c) {
        String raw = c.readAny(PROP_TEMP, 0, 'i');
        if (raw == null) return CarActor.Reading.error("no reading");
        Integer v = decode(raw);
        return v != null ? CarActor.Reading.ok(v) : CarActor.Reading.error("not a number: " + raw);
    }

    /** Pure: "2249" or "2249.0" in, 2249 out; null when it is no number. */
    public static Integer decode(String raw) {
        if (raw == null) return null;
        try {
            double d = Double.parseDouble(raw.trim());
            if (Double.isNaN(d) || Double.isInfinite(d)) return null;
            if (d < -100_000 || d > 100_000) return null;
            return (int) Math.round(d);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Writes one log line for each change of the hub value; idempotent. */
    public static void ensureSubscribed(Context ctx) {
        if (subscribed) return;
        subscribed = true;
        final Context app = ctx.getApplicationContext();
        EntityBus.subscribe(RAW, (key, reading) -> {
            if (reading.status != CarActor.Reading.Status.OK
                    || !(reading.value instanceof Integer)) return;
            Float outC = null;
            CarActor a = CarActor.get();
            if (a != null) {
                CarActor.Reading o = a.get("telemetry.outside_temp");
                if (o != null && o.status == CarActor.Reading.Status.OK
                        && o.value instanceof Number) outC = ((Number) o.value).floatValue();
            }
            long now = System.currentTimeMillis();
            write(app, line(FMT.get().format(new Date(now)), now, (Integer) reading.value, outC));
        });
    }

    /** Pure: one log line, no line end. An unknown outside temperature is empty. */
    static String line(String wall, long tsMs, int raw, Float outsideC) {
        return wall + '\t' + tsMs + '\t' + raw + '\t'
            + (outsideC != null ? String.format(Locale.US, "%.1f", outsideC) : "");
    }

    private static synchronized void write(Context c, String line) {
        try {
            File dir = c.getExternalFilesDir(null);
            if (dir == null) dir = c.getFilesDir();
            File f = new File(dir, FILE);
            if (f.exists() && f.length() > CAP_BYTES) {
                File prev = new File(dir, PREV_FILE);
                if (prev.exists() && !prev.delete()) {
                    Log.w(TAG, "car: could not delete " + PREV_FILE);
                }
                if (!f.renameTo(prev)) {
                    Log.w(TAG, "car: could not rotate " + FILE);
                }
            }
            boolean fresh = !f.exists();
            try (java.io.Writer w = new java.io.OutputStreamWriter(
                    new java.io.FileOutputStream(f, true), java.nio.charset.StandardCharsets.UTF_8)) {
                if (fresh) w.write(HEADER + '\n');
                w.write(line + '\n');
            }
        } catch (Throwable t) {
            Log.w(TAG, "car: " + FILE + " write: " + t);
        }
    }
}
