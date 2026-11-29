package com.geely.drivemem.sync;

import com.geely.drivemem.sensors.EnergySplit;
import com.geely.drivemem.sensors.SpeedBuckets;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Pure-JVM JSON formatters shared by {@link AndroidDriveSyncStore} and protocol unit tests
 * to construct DriveSync v1 nested structures matching {@code protocol/v1/schemas/}.
 */
public final class DriveSyncRowCodec {
    private static final String[] SCHEMA_SPEED_LABELS = {"0-40", "40-80", "80-120", "120+"};

    public static final JSONArray ROUTE_COLUMNS = routeColumns();

    private DriveSyncRowCodec() {}

    private static JSONArray routeColumns() {
        JSONArray cols = new JSONArray();
        String[] names = {
            "dt_s", "lat", "lon", "alt_m", "speed_kmh", "bearing", "accuracy_m",
            "drive_mode", "regen_mode", "power_kw", "spent_kwh", "regen_kwh",
            "road_rms_z", "road_peak_z"
        };
        for (String name : names) {
            cols.put(name);
        }
        return cols;
    }

    public static void putNullableNumber(JSONObject obj, String key, Double val)
            throws JSONException {
        if (val != null && Double.isFinite(val)) {
            obj.put(key, val.doubleValue());
        } else {
            obj.put(key, JSONObject.NULL);
        }
    }

    public static void putNullableInt(JSONObject obj, String key, Integer val)
            throws JSONException {
        if (val != null) {
            obj.put(key, val.intValue());
        } else {
            obj.put(key, JSONObject.NULL);
        }
    }

    public static void putNullableLong(JSONObject obj, String key, Long val)
            throws JSONException {
        if (val != null) {
            obj.put(key, val.longValue());
        } else {
            obj.put(key, JSONObject.NULL);
        }
    }

    public static void putNullableString(JSONObject obj, String key, String val)
            throws JSONException {
        if (val != null) {
            obj.put(key, val);
        } else {
            obj.put(key, JSONObject.NULL);
        }
    }

    public static void putNullableBoolean(JSONObject obj, String key, Boolean val)
            throws JSONException {
        if (val != null) {
            obj.put(key, val.booleanValue());
        } else {
            obj.put(key, JSONObject.NULL);
        }
    }

    /** Formats a 4-element score object, or null if all score fields are null. */
    public static JSONObject buildScoresObject(
            Integer roadScore, Integer driverScore, Integer roadBumps,
            Integer hardBrakes, Integer hardAccels, Integer hardCorners) throws JSONException {
        if (roadScore == null && driverScore == null && roadBumps == null
                && hardBrakes == null && hardAccels == null && hardCorners == null) {
            return null;
        }
        JSONObject s = new JSONObject();
        putNullableInt(s, "road_score", roadScore);
        putNullableInt(s, "driver_score", driverScore);
        putNullableInt(s, "road_bumps", roadBumps);
        putNullableInt(s, "hard_brakes", hardBrakes);
        putNullableInt(s, "hard_accels", hardAccels);
        putNullableInt(s, "hard_corners", hardCorners);
        return s;
    }

    /** Formats {@link EnergySplit} into DriveSync v1 {@code energy_split}. */
    public static JSONObject buildEnergySplitObject(EnergySplit split) throws JSONException {
        if (split == null) {
            return null;
        }
        JSONObject obj = new JSONObject();
        obj.put("drive_kwh", round3(split.driveKwh));
        obj.put("climate_kwh", round3(split.climateKwh));
        obj.put("other_kwh", round3(split.otherKwh));
        obj.put("motor_out_kwh", round3(split.motorOutKwh));
        obj.put("motor_regen_kwh", round3(split.motorRegenKwh));
        return obj;
    }

    /** Formats a 24x4 hourly speed array into DriveSync v1 JSON. */
    public static JSONArray buildHourlySpeedArray(double[][] km) throws JSONException {
        if (km == null) {
            return null;
        }
        JSONArray hours = new JSONArray();
        for (int h = 0; h < 24; h++) {
            JSONArray row = new JSONArray();
            double[] vals = (h < km.length && km[h] != null) ? km[h] : new double[SpeedBuckets.COUNT];
            for (int b = 0; b < SpeedBuckets.COUNT; b++) {
                double v = b < vals.length ? vals[b] : 0.0;
                row.put(round2(Math.max(0.0, v)));
            }
            hours.put(row);
        }
        return hours;
    }

    /** Formats speed bucket distances and efficiencies (`0-40`, `40-80`, `80-120`, `120+`). */
    public static JSONArray buildSpeedBucketsArray(double[] distKm, double[] kwhPer100Km)
            throws JSONException {
        if (distKm == null || kwhPer100Km == null) {
            return null;
        }
        JSONArray arr = new JSONArray();
        for (int i = 0; i < SCHEMA_SPEED_LABELS.length; i++) {
            JSONObject obj = new JSONObject();
            obj.put("label", SCHEMA_SPEED_LABELS[i]);
            obj.put("distance_km", round2(i < distKm.length ? Math.max(0.0, distKm[i]) : 0.0));
            obj.put("kwh_per_100km",
                round2(i < kwhPer100Km.length ? Math.max(0.0, kwhPer100Km[i]) : 0.0));
            arr.put(obj);
        }
        return arr;
    }

    /** Builds the `heat` sub-object from raw `daily_stat` columns. */
    public static JSONObject buildHeatObject(
            Double battMin, Double battMax, Long battMaxMs, Double battSum, Integer battN,
            Integer fullN, Long fullMs, Long fullLongestMs,
            Long below10Ms, Long below20Ms,
            Double outMin, Double outMax) throws JSONException {
        if (battMin == null && battMax == null && fullN == null
                && below10Ms == null && below20Ms == null && outMin == null && outMax == null) {
            return null;
        }
        JSONObject heat = new JSONObject();
        putNullableNumber(heat, "batt_t_min_c", battMin);
        putNullableNumber(heat, "batt_t_max_c", battMax);
        putNullableLong(heat, "batt_t_max_ms", battMaxMs);
        Double battAvg = (battSum != null && battN != null && battN > 0)
            ? Double.valueOf(round2(battSum.doubleValue() / battN.intValue())) : null;
        putNullableNumber(heat, "batt_t_avg_c", battAvg);
        putNullableInt(heat, "full_count", fullN);
        putNullableLong(heat, "full_ms", fullMs);
        putNullableLong(heat, "full_longest_ms", fullLongestMs);
        putNullableLong(heat, "below10_ms", below10Ms);
        putNullableLong(heat, "below20_ms", below20Ms);
        putNullableNumber(heat, "out_t_min_c", outMin);
        putNullableNumber(heat, "out_t_max_c", outMax);
        return heat;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }
}
