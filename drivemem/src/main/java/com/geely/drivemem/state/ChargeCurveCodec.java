package com.geely.drivemem.state;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure-JVM JSON codec for compact, durable charging power/temperature/SoC curves matching
 * DriveSync v1 (`charge_session.curve_json`). Preserves curves past 90-day raw sample pruning.
 */
public final class ChargeCurveCodec {
    public static final int DEFAULT_MAX_POINTS = 240;

    private static final String[] COLUMNS = {
        "dt_s", "power_kw", "charge_v", "charge_a", "soc_pct", "batt_temp_c", "out_temp_c"
    };

    private ChargeCurveCodec() {}

    /** One point along a charging curve. */
    public static final class SamplePoint {
        public final int dtSeconds;
        public final Double powerKw;
        public final Double chargeV;
        public final Double chargeA;
        public final Integer socPct;
        public final Double battTempC;
        public final Double outTempC;

        public SamplePoint(int dtSeconds, Double powerKw, Double chargeV, Double chargeA,
                           Integer socPct, Double battTempC, Double outTempC) {
            this.dtSeconds = dtSeconds;
            this.powerKw = powerKw;
            this.chargeV = chargeV;
            this.chargeA = chargeA;
            this.socPct = socPct;
            this.battTempC = battTempC;
            this.outTempC = outTempC;
        }
    }

    /** Encodes downsampled curve samples into DriveSync v1 JSON, or returns null when empty. */
    public static String encode(long startMs, List<SamplePoint> samples, int maxPoints) {
        if (samples == null || samples.isEmpty()) {
            return null;
        }
        List<SamplePoint> kept = downsample(samples, Math.max(2, maxPoints));
        try {
            JSONObject root = new JSONObject();
            root.put("t0_ms", startMs);
            JSONArray cols = new JSONArray();
            for (String col : COLUMNS) {
                cols.put(col);
            }
            root.put("columns", cols);
            JSONArray points = new JSONArray();
            for (SamplePoint p : kept) {
                JSONArray row = new JSONArray();
                row.put(p.dtSeconds);
                putNumberOrNull(row, p.powerKw, 2);
                putNumberOrNull(row, p.chargeV, 1);
                putNumberOrNull(row, p.chargeA, 1);
                row.put(p.socPct != null ? p.socPct : JSONObject.NULL);
                putNumberOrNull(row, p.battTempC, 1);
                putNumberOrNull(row, p.outTempC, 1);
                points.put(row);
            }
            root.put("points", points);
            return root.toString();
        } catch (JSONException e) {
            return null;
        }
    }

    /** Decodes DriveSync v1 `curve_json` back into ordered points (empty list on null/invalid). */
    public static List<SamplePoint> decode(String json) {
        if (json == null || json.isEmpty()) {
            return Collections.emptyList();
        }
        try {
            JSONObject root = new JSONObject(json);
            JSONArray points = root.optJSONArray("points");
            if (points == null || points.length() == 0) {
                return Collections.emptyList();
            }
            List<SamplePoint> out = new ArrayList<>(points.length());
            for (int i = 0; i < points.length(); i++) {
                JSONArray row = points.optJSONArray(i);
                if (row == null || row.length() < 1) {
                    continue;
                }
                int dt = row.optInt(0, 0);
                Double power = optNullableDouble(row, 1);
                Double voltage = optNullableDouble(row, 2);
                Double current = optNullableDouble(row, 3);
                Integer soc = optNullableInt(row, 4);
                Double battT = optNullableDouble(row, 5);
                Double outT = optNullableDouble(row, 6);
                out.add(new SamplePoint(dt, power, voltage, current, soc, battT, outT));
            }
            return out;
        } catch (JSONException e) {
            return Collections.emptyList();
        }
    }

    /** Extracts and downsamples a curve snapshot from retained `telemetry_sample` rows. */
    public static String buildFromDb(SQLiteDatabase db, long startMs, long endMs) {
        if (db == null || endMs < startMs) {
            return null;
        }
        List<SamplePoint> pts = new ArrayList<>();
        try (Cursor c = db.rawQuery(
                "SELECT ts_ms, charge_a, charge_v, battery_pct, battery_temp_c, outside_temp_c "
                    + "FROM telemetry_sample WHERE ts_ms BETWEEN ? AND ? ORDER BY ts_ms ASC",
                new String[]{String.valueOf(startMs), String.valueOf(endMs)})) {
            while (c.moveToNext()) {
                long ts = c.getLong(0);
                int dt = (int) Math.max(0L, (ts - startMs) / 1000L);
                Double a = c.isNull(1) ? null : c.getDouble(1);
                Double v = c.isNull(2) ? null : c.getDouble(2);
                Double kw = (a != null && v != null && a >= 0.0 && v > 0.0)
                    ? Double.valueOf(a * v / 1000.0) : null;
                Integer soc = c.isNull(3) ? null : c.getInt(3);
                Double battT = c.isNull(4) ? null : c.getDouble(4);
                Double outT = c.isNull(5) ? null : c.getDouble(5);
                if (kw != null || soc != null || battT != null || outT != null) {
                    pts.add(new SamplePoint(dt, kw, v, a, soc, battT, outT));
                }
            }
        }
        return encode(startMs, pts, DEFAULT_MAX_POINTS);
    }

    private static List<SamplePoint> downsample(List<SamplePoint> samples, int maxPoints) {
        int n = samples.size();
        if (n <= maxPoints) {
            return samples;
        }
        List<SamplePoint> out = new ArrayList<>(maxPoints);
        for (int i = 0; i < maxPoints; i++) {
            int idx = (int) Math.round(i * (double) (n - 1) / (double) (maxPoints - 1));
            out.add(samples.get(idx));
        }
        return out;
    }

    private static void putNumberOrNull(JSONArray row, Double val, int decimals) throws JSONException {
        if (val == null || !Double.isFinite(val)) {
            row.put(JSONObject.NULL);
            return;
        }
        double scale = Math.pow(10.0, decimals);
        row.put(Math.round(val * scale) / scale);
    }

    private static Double optNullableDouble(JSONArray row, int idx) {
        if (idx >= row.length() || row.isNull(idx)) {
            return null;
        }
        double v = row.optDouble(idx, Double.NaN);
        return Double.isFinite(v) ? Double.valueOf(v) : null;
    }

    private static Integer optNullableInt(JSONArray row, int idx) {
        if (idx >= row.length() || row.isNull(idx)) {
            return null;
        }
        return row.optInt(idx);
    }
}
