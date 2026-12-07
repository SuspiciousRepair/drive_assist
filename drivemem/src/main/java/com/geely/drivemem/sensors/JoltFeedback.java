package com.geely.drivemem.sensors;

import android.content.Context;
import android.util.Log;

import com.geely.drivemem.state.CarDiary;
import com.geely.drivemem.util.Prefs;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Driver-labeled event feedback log (files/jolt-feedback.tsv).
 *
 * Records full physical feature vectors (peak/mean G on Z/X/Y, vertical RMS,
 * longitudinal & vertical jerk, pulse width, CAN brake pedal, CAN dv/dt,
 * drive power/regen, speed, GPS) alongside the driver's 1-tap ground-truth
 * label. Reads both legacy v1 (12-column LOGGED/DISMISSED) and v2 (23-column
 * rich feature + ground-truth label) rows seamlessly. */
public final class JoltFeedback {
    private static final String TAG = "DriveMem";
    public static final String FILE_NAME = "jolt-feedback.tsv";
    private static final String PREV_V1_FILE_NAME = "jolt-feedback.v1.tsv";
    static final String HEADER_V2 =
        "wall\tts_ms\tverdict\tsensitivity\tspeed_kmh\tpeak_z_g\tpeak_jerk_z_gs"
      + "\trms_z_g\tpeak_x_g\tpeak_y_g\tlat\tlon"
      + "\tmean_x_g\tmean_y_g\tpeak_jerk_x_gs\tpulse_samples\tbrake\tcan_dv_dt"
      + "\tdrive_kw\tuser_label\tpredicted_label\tdirection\tevent_uuid";

    public static final String VERDICT_LOGGED = "LOGGED";
    public static final String VERDICT_DISMISSED = "DISMISSED";
    public static final String VERDICT_LABELED = "LABELED";
    public static final String VERDICT_IMPORTED = "IMPORTED";

    private JoltFeedback() {}

    /** One parsed feedback row (supports both v1 and v2 schemas). */
    public static final class Sample {
        public final long tsMs;
        public final boolean logged;
        public final String sensitivity;
        public final float peakZG;
        public final float peakJerkZGs;
        public final float rmsZG;
        public final float peakXG;
        public final float peakYG;
        public final Float speedKmh;
        public final float meanXG;
        public final float meanYG;
        public final float peakJerkXGs;
        public final int pulseSamples;
        public final Integer brakePedal;
        public final Float canDvDt;
        public final Float driveKw;
        public final SensorEvent.UserLabel userLabel;
        public final SensorEvent.PredictedLabel predictedLabel;
        public final String direction;
        public final String eventUuid;

        public Sample(long tsMs, boolean logged, String sensitivity, Float speedKmh,
                      float peakZG, float peakJerkZGs, float rmsZG, float peakXG, float peakYG) {
            this(tsMs, logged, sensitivity, speedKmh, peakZG, peakJerkZGs, rmsZG, peakXG, peakYG,
                0f, 0f, 0f, 0, null, null, null, null, null, null, null);
        }

        public Sample(long tsMs, boolean logged, String sensitivity, Float speedKmh,
                      float peakZG, float peakJerkZGs, float rmsZG, float peakXG, float peakYG,
                      float meanXG, float meanYG, float peakJerkXGs, int pulseSamples,
                      Integer brakePedal, Float canDvDt, Float driveKw,
                      SensorEvent.UserLabel userLabel, SensorEvent.PredictedLabel predictedLabel,
                      String direction, String eventUuid) {
            this.tsMs = tsMs;
            this.logged = logged;
            this.sensitivity = sensitivity;
            this.speedKmh = speedKmh;
            this.peakZG = peakZG;
            this.peakJerkZGs = peakJerkZGs;
            this.rmsZG = rmsZG;
            this.peakXG = peakXG;
            this.peakYG = peakYG;
            this.meanXG = meanXG;
            this.meanYG = meanYG;
            this.peakJerkXGs = peakJerkXGs;
            this.pulseSamples = pulseSamples;
            this.brakePedal = brakePedal;
            this.canDvDt = canDvDt;
            this.driveKw = driveKw;
            this.userLabel = userLabel;
            this.predictedLabel = predictedLabel;
            this.direction = direction;
            this.eventUuid = eventUuid;
        }

        public float maxG() {
            return Math.max(Math.abs(peakZG), Math.max(Math.abs(peakXG), Math.abs(peakYG)));
        }

        public SensorEvent.Features toFeatures() {
            return new SensorEvent.Features(
                peakZG, peakXG, peakYG, meanXG, meanYG, rmsZG,
                peakJerkXGs, peakJerkZGs, pulseSamples,
                brakePedal, canDvDt, driveKw, speedKmh);
        }
    }

    /** Aggregated calibration & learning summary from driver verdicts. Pure. */
    public static final class Stats {
        public final int loggedCount;
        public final int dismissedCount;
        public final int labeledCount;
        public final float maxDismissedG;   // 0 if none dismissed
        public final float minLoggedG;      // 0 if none logged
        public final String suggestedSensitivity; // null when current setting looks good
        public final Map<SensorEvent.UserLabel, Integer> labelCounts;

        public Stats(int loggedCount, int dismissedCount, float maxDismissedG,
                     float minLoggedG, String suggestedSensitivity) {
            this(loggedCount, dismissedCount, 0, maxDismissedG, minLoggedG,
                suggestedSensitivity, Collections.emptyMap());
        }

        public Stats(int loggedCount, int dismissedCount, int labeledCount, float maxDismissedG,
                     float minLoggedG, String suggestedSensitivity,
                     Map<SensorEvent.UserLabel, Integer> labelCounts) {
            this.loggedCount = loggedCount;
            this.dismissedCount = dismissedCount;
            this.labeledCount = labeledCount;
            this.maxDismissedG = maxDismissedG;
            this.minLoggedG = minLoggedG;
            this.suggestedSensitivity = suggestedSensitivity;
            this.labelCounts = labelCounts != null
                ? Collections.unmodifiableMap(new EnumMap<>(labelCounts))
                : Collections.emptyMap();
        }

        public int total() {
            return loggedCount + dismissedCount;
        }

        public boolean learnerActive() {
            return labeledCount >= EventLearner.MIN_SAMPLES_TO_ACTIVATE;
        }
    }

    public static File file(Context ctx) {
        File dir = ctx.getExternalFilesDir(null);
        if (dir == null) {
            dir = ctx.getFilesDir();
        }
        return new File(dir, FILE_NAME);
    }

    /** Appends one legacy driver verdict (LOGGED or DISMISSED) asynchronously. */
    public static void record(Context ctx, CarDiary.PendingJolt j, boolean logged) {
        if (ctx == null || j == null) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        final String sensitivity = Prefs.getDiaryJoltSensitivity(app);
        SensorEvent.Features f = new SensorEvent.Features(
            j.peakZG, j.peakXG, j.peakYG, 0f, 0f, j.rmsZG, 0f, j.peakJerkZGs,
            0, null, null, null, j.speedKmh);
        SensorEvent ev = new SensorEvent(0L, j.id, j.tsMs, SensorEvent.SOURCE_IMU,
            SensorEvent.PredictedLabel.SUDDEN_JOLT, null, j.direction,
            logged ? SensorEvent.UserLabel.REAL_IMPACT : null,
            true, null, sensitivity, j.odoKm, j.lat, j.lon, null, f, null, null, j.tsMs);
        recordEvent(app, ev, logged ? VERDICT_LOGGED : VERDICT_DISMISSED);
    }

    /** Appends one rich v2 feedback row (full feature vector + true label) asynchronously. */
    public static void recordEvent(Context ctx, SensorEvent event, String verdict) {
        if (ctx == null || event == null) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        final String sens = event.sensitivity != null
            ? event.sensitivity : Prefs.getDiaryJoltSensitivity(app);
        final String v = verdict != null ? verdict : VERDICT_LABELED;
        com.geely.drivemem.util.AppExecutors.runIo(() -> appendEventSync(file(app), event, v, sens));
    }

    static synchronized void appendEventSync(File f, SensorEvent ev, String verdict, String sensitivity) {
        try {
            if (f.exists() && f.length() > 0 && !HEADER_V2.equals(firstLine(f))) {
                File prev = new File(f.getParentFile(), PREV_V1_FILE_NAME);
                if (!prev.exists() && !f.renameTo(prev)) {
                    Log.w(TAG, "jolt feedback rotate failed");
                }
            }
            boolean fresh = !f.exists() || f.length() == 0;
            try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(
                    new FileOutputStream(f, true), StandardCharsets.UTF_8))) {
                if (fresh) {
                    w.write(HEADER_V2);
                    w.newLine();
                }
                SensorEvent.Features feat = ev.features;
                String wall = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                    .format(new Date(ev.tsMs));
                String spd = fmtOpt(feat.speedKmh, "%.1f");
                String lat = ev.lat != null ? String.format(Locale.US, "%.5f", ev.lat) : "";
                String lon = ev.lon != null ? String.format(Locale.US, "%.5f", ev.lon) : "";
                String brk = feat.brakePedal != null ? String.valueOf(feat.brakePedal) : "";
                String dvDt = fmtOpt(feat.canDvDt, "%.3f");
                String kw = fmtOpt(feat.driveKw, "%.1f");
                String uLbl = ev.userLabel != null ? ev.userLabel.name() : "";
                String pLbl = ev.predictedLabel != null ? ev.predictedLabel.name() : "";
                String dir = ev.direction != null ? ev.direction : "";
                String uuid = ev.uuid != null ? ev.uuid : "";
                w.write(String.format(Locale.US,
                    "%s\t%d\t%s\t%s\t%s\t%.3f\t%.2f\t%.3f\t%.3f\t%.3f\t%s\t%s"
                    + "\t%.3f\t%.3f\t%.2f\t%d\t%s\t%s\t%s\t%s\t%s\t%s\t%s",
                    wall, ev.tsMs, verdict,
                    sensitivity != null ? sensitivity : ImuHub.JOLT_MEDIUM,
                    spd, feat.peakZG, feat.peakJerkZGs, feat.rmsZG, feat.peakXG, feat.peakYG,
                    lat, lon,
                    feat.meanXG, feat.meanYG, feat.peakJerkXGs, feat.pulseSamples,
                    brk, dvDt, kw, uLbl, pLbl, dir, uuid));
                w.newLine();
            }
        } catch (Throwable t) {
            Log.w(TAG, "jolt feedback write failed: " + t);
        }
    }

    static synchronized void appendSync(File f, CarDiary.PendingJolt j, boolean logged, String sensitivity) {
        if (f == null || j == null) {
            return;
        }
        SensorEvent.Features feat = new SensorEvent.Features(
            j.peakZG, j.peakXG, j.peakYG, 0f, 0f, j.rmsZG, 0f, j.peakJerkZGs,
            0, null, null, null, j.speedKmh);
        SensorEvent ev = new SensorEvent(0L, j.id, j.tsMs, SensorEvent.SOURCE_IMU,
            SensorEvent.PredictedLabel.SUDDEN_JOLT, null, j.direction,
            logged ? SensorEvent.UserLabel.REAL_IMPACT : null,
            true, null, sensitivity, j.odoKm, j.lat, j.lon, null, feat, null, null, j.tsMs);
        appendEventSync(f, ev, logged ? VERDICT_LOGGED : VERDICT_DISMISSED, sensitivity);
    }

    /** Reads and summarizes all recorded feedback samples (including rotated v1 history). */
    public static Stats readStats(Context ctx) {
        if (ctx == null) {
            return summarize(new ArrayList<>(), ImuHub.JOLT_MEDIUM);
        }
        String cur = Prefs.getDiaryJoltSensitivity(ctx);
        File f = file(ctx);
        List<Sample> all = new ArrayList<>();
        File prev = new File(f.getParentFile(), PREV_V1_FILE_NAME);
        if (prev.exists()) {
            all.addAll(readSamples(prev));
        }
        all.addAll(readSamples(f));
        return summarize(all, cur);
    }

    static List<Sample> readSamples(File f) {
        List<Sample> out = new ArrayList<>();
        if (f == null || !f.exists()) {
            return out;
        }
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            boolean first = true;
            while ((line = r.readLine()) != null) {
                if (first && line.startsWith("wall\t")) {
                    first = false;
                    continue;
                }
                first = false;
                String[] c = line.split("\t", -1);
                if (c.length < 10) {
                    continue;
                }
                try {
                    long ts = Long.parseLong(c[1]);
                    String verdict = c[2];
                    String sens = c[3];
                    Float spd = parseOptFloat(c[4]);
                    float pz = Float.parseFloat(c[5]);
                    float pjz = Float.parseFloat(c[6]);
                    float rz = Float.parseFloat(c[7]);
                    float px = Float.parseFloat(c[8]);
                    float py = Float.parseFloat(c[9]);
                    float mx = c.length > 12 ? parseOrZero(c[12]) : 0f;
                    float my = c.length > 13 ? parseOrZero(c[13]) : 0f;
                    float pjx = c.length > 14 ? parseOrZero(c[14]) : 0f;
                    int pulse = c.length > 15 ? parseOrZeroInt(c[15]) : 0;
                    Integer brk = c.length > 16 ? parseOptInt(c[16]) : null;
                    Float dvDt = c.length > 17 ? parseOptFloat(c[17]) : null;
                    Float kw = c.length > 18 ? parseOptFloat(c[18]) : null;
                    SensorEvent.UserLabel uLbl = c.length > 19 ? SensorEvent.UserLabel.fromName(c[19]) : null;
                    SensorEvent.PredictedLabel pLbl = (c.length > 20 && !c[20].isEmpty())
                        ? SensorEvent.PredictedLabel.fromName(c[20]) : null;
                    String dir = (c.length > 21 && !c[21].isEmpty()) ? c[21] : null;
                    String uuid = (c.length > 22 && !c[22].isEmpty()) ? c[22] : null;

                    boolean logged = VERDICT_LOGGED.equals(verdict)
                        || VERDICT_IMPORTED.equals(verdict)
                        || (uLbl != null && uLbl.isIncident());
                    out.add(new Sample(ts, logged, sens, spd, pz, pjz, rz, px, py,
                        mx, my, pjx, pulse, brk, dvDt, kw, uLbl, pLbl, dir, uuid));
                } catch (NumberFormatException ignored) {
                    // Skip malformed row
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "jolt feedback read failed: " + t);
        }
        return out;
    }

    /** Pure summary & preset suggestion from labeled jolt samples. */
    public static Stats summarize(List<Sample> samples, String currentSensitivity) {
        int logged = 0;
        int dismissed = 0;
        int labeled = 0;
        float maxDisG = 0f;
        float minLogG = Float.MAX_VALUE;
        int dismissedAboveCurrent = 0;
        float[] curTh = ImuHub.joltThresholds(currentSensitivity);
        float curFloor = curTh != null ? Math.min(curTh[0], curTh[1]) : Float.MAX_VALUE;
        Map<SensorEvent.UserLabel, Integer> labelCounts = new EnumMap<>(SensorEvent.UserLabel.class);

        if (samples != null) {
            for (Sample s : samples) {
                float g = s.maxG();
                if (s.userLabel != null) {
                    labeled++;
                    labelCounts.put(s.userLabel, labelCounts.getOrDefault(s.userLabel, 0) + 1);
                }
                if (s.logged) {
                    logged++;
                    if (g < minLogG) {
                        minLogG = g;
                    }
                } else {
                    dismissed++;
                    if (g > maxDisG) {
                        maxDisG = g;
                    }
                    if (g >= curFloor) {
                        dismissedAboveCurrent++;
                    }
                }
            }
        }
        if (logged == 0) {
            minLogG = 0f;
        }

        // Suggest stepping sensitivity down (higher G floor) when at least 2 benign bumps
        // were dismissed above the current floor and no real incident was logged below the next floor.
        String suggest = null;
        if (dismissedAboveCurrent >= 2) {
            if (ImuHub.JOLT_HIGH.equals(currentSensitivity) && (logged == 0 || minLogG >= 0.85f)) {
                suggest = ImuHub.JOLT_MEDIUM;
            } else if (ImuHub.JOLT_MEDIUM.equals(currentSensitivity) && (logged == 0 || minLogG >= 1.10f)) {
                suggest = ImuHub.JOLT_LOW;
            }
        }
        return new Stats(logged, dismissed, labeled, maxDisG, minLogG, suggest, labelCounts);
    }

    private static String firstLine(File f) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(f), StandardCharsets.UTF_8))) {
            return r.readLine();
        } catch (Throwable t) {
            return null;
        }
    }

    private static String fmtOpt(Float v, String fmt) {
        return (v != null && Float.isFinite(v)) ? String.format(Locale.US, fmt, v) : "";
    }

    private static Float parseOptFloat(String s) {
        if (s == null || s.isEmpty()) {
            return null;
        }
        float v = Float.parseFloat(s);
        return Float.isFinite(v) ? v : null;
    }

    private static Integer parseOptInt(String s) {
        if (s == null || s.isEmpty()) {
            return null;
        }
        return Integer.valueOf(Integer.parseInt(s));
    }

    private static float parseOrZero(String s) {
        if (s == null || s.isEmpty()) {
            return 0f;
        }
        float v = Float.parseFloat(s);
        return Float.isFinite(v) ? v : 0f;
    }

    private static int parseOrZeroInt(String s) {
        if (s == null || s.isEmpty()) {
            return 0;
        }
        return Integer.parseInt(s);
    }
}
