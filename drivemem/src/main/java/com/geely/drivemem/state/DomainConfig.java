package com.geely.drivemem.state;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import com.geely.drivemem.car.CarDb;
import com.geely.drivemem.car.SyncJournal;
import com.geely.drivemem.util.Prefs;

import org.json.JSONException;
import org.json.JSONObject;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Durable SQLite-backed domain configuration (`domain_config` table) separated from
 * ephemeral process preferences (`SharedPreferences`).
 */
public final class DomainConfig { // pii: allow (17-char identifier note)
    public static final String KEY_SCHEDULE_CONFIG = "schedule_config";
    public static final String KEY_CURRENCY = "currency";

    private DomainConfig() {}

    /** Serializes a {@link CarDiary.ScheduleConfig} to DriveSync v1 JSON format. Pure-JVM. */
    public static String scheduleConfigToJson(CarDiary.ScheduleConfig cfg, long updatedMs) {
        CarDiary.ScheduleConfig c = (cfg != null) ? cfg : CarDiary.ScheduleConfig.defaults();
        try {
            JSONObject root = new JSONObject();
            root.put("updated_ms", updatedMs);
            root.put("balance_days", c.balanceDays);
            root.put("tire_pressure_days", c.tirePressureDays);
            root.put("cold_snap_enabled", c.coldSnapEnabled);
            root.put("tire_rotation_km", c.tireRotationKm);
            root.put("service_km", c.serviceKm);
            root.put("service_months", c.serviceMonths);
            root.put("cabin_filter_km", c.cabinFilterKm);
            root.put("cabin_filter_months", c.cabinFilterMonths);
            root.put("brake_fluid_km", c.brakeFluidKm);
            root.put("brake_fluid_months", c.brakeFluidMonths);
            root.put("coolant_km", c.coolantKm);
            root.put("coolant_months", c.coolantMonths);
            root.put("gear_oil_km", c.gearOilKm);
            root.put("gear_oil_months", c.gearOilMonths);
            root.put("wipers_months", c.wipersMonths);
            root.put("battery_12v_months", c.battery12vMonths);
            root.put("pickup_ms", c.pickupMs);
            root.put("pickup_km", c.pickupKm);

            JSONObject extras = new JSONObject();
            if (c.extras != null) {
                for (Map.Entry<CarDiary.Category, int[]> e : c.extras.entrySet()) {
                    int[] arr = e.getValue();
                    if (arr == null || arr.length < 3) {
                        continue;
                    }
                    JSONObject item = new JSONObject();
                    item.put("km", Math.max(0, arr[0]));
                    item.put("months", Math.max(0, arr[1]));
                    item.put("days", Math.max(0, arr[2]));
                    extras.put(e.getKey().name(), item);
                }
            }
            root.put("extras", extras);
            return root.toString();
        } catch (JSONException e) {
            return "{}";
        }
    }

    /** Parses a DriveSync v1 JSON object into {@link CarDiary.ScheduleConfig}. Pure-JVM. */
    public static CarDiary.ScheduleConfig scheduleConfigFromJson(String json) {
        CarDiary.ScheduleConfig def = CarDiary.ScheduleConfig.defaults();
        if (json == null || json.isEmpty()) {
            return def;
        }
        try {
            JSONObject root = new JSONObject(json);
            CarDiary.ScheduleConfig cfg = new CarDiary.ScheduleConfig(
                root.optInt("balance_days", def.balanceDays),
                root.optInt("tire_pressure_days", def.tirePressureDays),
                root.optBoolean("cold_snap_enabled", def.coldSnapEnabled),
                root.optInt("tire_rotation_km", def.tireRotationKm),
                root.optInt("service_km", def.serviceKm),
                root.optInt("service_months", def.serviceMonths),
                root.optInt("cabin_filter_km", def.cabinFilterKm),
                root.optInt("cabin_filter_months", def.cabinFilterMonths),
                root.optInt("brake_fluid_km", def.brakeFluidKm),
                root.optInt("brake_fluid_months", def.brakeFluidMonths),
                root.optInt("coolant_km", def.coolantKm),
                root.optInt("coolant_months", def.coolantMonths),
                root.optInt("gear_oil_km", def.gearOilKm),
                root.optInt("gear_oil_months", def.gearOilMonths),
                root.optInt("wipers_months", def.wipersMonths),
                root.optInt("battery_12v_months", def.battery12vMonths));

            cfg.pickupMs = Math.max(0L, root.optLong("pickup_ms", 0L));
            double pickupKm = root.optDouble("pickup_km", 0.0);
            cfg.pickupKm = Double.isFinite(pickupKm) ? Math.max(0.0, pickupKm) : 0.0;

            JSONObject extrasJson = root.optJSONObject("extras");
            if (extrasJson != null) {
                Map<CarDiary.Category, int[]> extras = new LinkedHashMap<>();
                Iterator<String> keys = extrasJson.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    JSONObject item = extrasJson.optJSONObject(k);
                    if (item == null) {
                        continue;
                    }
                    try {
                        CarDiary.Category cat = CarDiary.Category.valueOf(k);
                        if (!CarDiary.ScheduleConfig.hasOwnSetting(cat)) {
                            extras.put(cat, new int[]{
                                Math.max(0, item.optInt("km", 0)),
                                Math.max(0, item.optInt("months", 0)),
                                Math.max(0, item.optInt("days", 0))
                            });
                        }
                    } catch (IllegalArgumentException ignored) {
                        // Forward-compatible: ignore categories added in newer app versions.
                    }
                }
                cfg.extras = extras;
            }
            return cfg;
        } catch (JSONException e) {
            return def;
        }
    }

    /** Patches {@code base} using only fields present in {@code patch}, keeping untouched intervals. */
    public static CarDiary.ScheduleConfig mergeScheduleConfigFromJson(
            CarDiary.ScheduleConfig base, JSONObject patch) {
        CarDiary.ScheduleConfig def = (base != null) ? base : CarDiary.ScheduleConfig.defaults();
        if (patch == null) {
            return def;
        }
        CarDiary.ScheduleConfig cfg = new CarDiary.ScheduleConfig(
            patch.has("balance_days") ? Math.max(0, patch.optInt("balance_days", def.balanceDays)) : def.balanceDays,
            patch.has("tire_pressure_days")
                ? Math.max(0, patch.optInt("tire_pressure_days", def.tirePressureDays)) : def.tirePressureDays,
            patch.has("cold_snap_enabled")
                ? patch.optBoolean("cold_snap_enabled", def.coldSnapEnabled) : def.coldSnapEnabled,
            patch.has("tire_rotation_km")
                ? Math.max(0, patch.optInt("tire_rotation_km", def.tireRotationKm)) : def.tireRotationKm,
            patch.has("service_km") ? Math.max(0, patch.optInt("service_km", def.serviceKm)) : def.serviceKm,
            patch.has("service_months")
                ? Math.max(0, patch.optInt("service_months", def.serviceMonths)) : def.serviceMonths,
            patch.has("cabin_filter_km")
                ? Math.max(0, patch.optInt("cabin_filter_km", def.cabinFilterKm)) : def.cabinFilterKm,
            patch.has("cabin_filter_months")
                ? Math.max(0, patch.optInt("cabin_filter_months", def.cabinFilterMonths)) : def.cabinFilterMonths,
            patch.has("brake_fluid_km")
                ? Math.max(0, patch.optInt("brake_fluid_km", def.brakeFluidKm)) : def.brakeFluidKm,
            patch.has("brake_fluid_months")
                ? Math.max(0, patch.optInt("brake_fluid_months", def.brakeFluidMonths)) : def.brakeFluidMonths,
            patch.has("coolant_km") ? Math.max(0, patch.optInt("coolant_km", def.coolantKm)) : def.coolantKm,
            patch.has("coolant_months")
                ? Math.max(0, patch.optInt("coolant_months", def.coolantMonths)) : def.coolantMonths,
            patch.has("gear_oil_km") ? Math.max(0, patch.optInt("gear_oil_km", def.gearOilKm)) : def.gearOilKm,
            patch.has("gear_oil_months")
                ? Math.max(0, patch.optInt("gear_oil_months", def.gearOilMonths)) : def.gearOilMonths,
            patch.has("wipers_months")
                ? Math.max(0, patch.optInt("wipers_months", def.wipersMonths)) : def.wipersMonths,
            patch.has("battery_12v_months")
                ? Math.max(0, patch.optInt("battery_12v_months", def.battery12vMonths)) : def.battery12vMonths);

        cfg.pickupMs = patch.has("pickup_ms") ? Math.max(0L, patch.optLong("pickup_ms", def.pickupMs)) : def.pickupMs;
        double pickupKm = patch.has("pickup_km") ? patch.optDouble("pickup_km", def.pickupKm) : def.pickupKm;
        cfg.pickupKm = Double.isFinite(pickupKm) ? Math.max(0.0, pickupKm) : def.pickupKm;

        JSONObject extrasJson = patch.optJSONObject("extras");
        if (extrasJson != null) {
            Map<CarDiary.Category, int[]> extras = new LinkedHashMap<>();
            Iterator<String> keys = extrasJson.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                JSONObject item = extrasJson.optJSONObject(k);
                if (item == null) {
                    continue;
                }
                try {
                    CarDiary.Category cat = CarDiary.Category.valueOf(k);
                    if (!CarDiary.ScheduleConfig.hasOwnSetting(cat)) {
                        extras.put(cat, new int[]{
                            Math.max(0, item.optInt("km", 0)),
                            Math.max(0, item.optInt("months", 0)),
                            Math.max(0, item.optInt("days", 0))
                        });
                    }
                } catch (IllegalArgumentException ignored) {
                    // Forward-compatible: ignore unknown category keys.
                }
            }
            cfg.extras = extras;
        } else {
            cfg.extras = new LinkedHashMap<>(def.extras);
        }
        return cfg;
    }

    /** Writes a {@link CarDiary.ScheduleConfig} back to the UI prefs so Config & Diary match. */
    public static void applyScheduleConfigToPrefs(Context ctx, CarDiary.ScheduleConfig cfg) {
        if (ctx == null || cfg == null) {
            return;
        }
        Prefs.setDiaryBalanceDays(ctx, cfg.balanceDays);
        Prefs.setDiaryTirePressureDays(ctx, cfg.tirePressureDays);
        Prefs.setDiaryTireColdSnap(ctx, cfg.coldSnapEnabled);
        Prefs.setDiaryTireRotationKm(ctx, cfg.tireRotationKm);
        Prefs.setDiaryServiceInterval(ctx, cfg.serviceKm, cfg.serviceMonths);
        Prefs.setDiaryCabinFilterInterval(ctx, cfg.cabinFilterKm, cfg.cabinFilterMonths);
        Prefs.setDiaryBrakeFluidInterval(ctx, cfg.brakeFluidKm, cfg.brakeFluidMonths);
        Prefs.setDiaryCoolantInterval(ctx, cfg.coolantKm, cfg.coolantMonths);
        Prefs.setDiaryGearOilInterval(ctx, cfg.gearOilKm, cfg.gearOilMonths);
        Prefs.setDiaryWipersMonths(ctx, cfg.wipersMonths);
        Prefs.setDiaryBattery12vMonths(ctx, cfg.battery12vMonths);
        if (cfg.pickupMs > 0L) {
            long epochDay = Instant.ofEpochMilli(cfg.pickupMs).atZone(ZoneId.systemDefault())
                .toLocalDate().toEpochDay();
            Prefs.setDiaryPickupDay(ctx, epochDay);
        } else {
            Prefs.setDiaryPickupDay(ctx, -1L);
        }
        Prefs.setDiaryPickupKm(ctx, (int) Math.round(Math.max(0.0, cfg.pickupKm)));
        Prefs.setDiaryExtraSchedules(ctx, CarDiary.formatExtras(cfg.extras));
    }

    /** Seeds missing `domain_config` rows from existing preferences once without overwriting. */
    public static void seedFromPrefsIfMissing(Context ctx) {
        if (ctx == null) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        final CarDiary.ScheduleConfig cfg = CarDiary.ScheduleConfig.fromPrefs(app);
        final String cur = Prefs.getCurrency(app);
        final long now = System.currentTimeMillis();
        CarDb.get(app).writeTx(db -> {
            seedIfAbsent(db, KEY_SCHEDULE_CONFIG, scheduleConfigToJson(cfg, now), now);
            try {
                JSONObject curObj = new JSONObject();
                curObj.put("currency", cur);
                seedIfAbsent(db, KEY_CURRENCY, curObj.toString(), now);
            } catch (JSONException ignored) {
                // ignore
            }
        });
    }

    /** Reads `schedule_config` from SQLite if present, else falls back to prefs. */
    public static CarDiary.ScheduleConfig readScheduleConfig(Context ctx) {
        if (ctx == null) {
            return CarDiary.ScheduleConfig.defaults();
        }
        String json = readString(CarDb.get(ctx).db(), KEY_SCHEDULE_CONFIG);
        if (json != null && !json.isEmpty()) {
            return scheduleConfigFromJson(json);
        }
        return CarDiary.ScheduleConfig.fromPrefs(ctx);
    }

    /** Saves a modified schedule config transactionally into `domain_config`. */
    public static void saveScheduleConfig(Context ctx, CarDiary.ScheduleConfig cfg) {
        if (ctx == null) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        final long now = System.currentTimeMillis();
        final String json = scheduleConfigToJson(cfg, now);
        CarDb.get(app).writeTx(db -> {
            putJson(db, KEY_SCHEDULE_CONFIG, json, now);
            SyncJournal.recordUpsert(db, SyncJournal.COL_DOMAIN_CONFIG, KEY_SCHEDULE_CONFIG, now);
        }, CarDiary::notifyChanged);
    }

    public static String readString(SQLiteDatabase db, String key) {
        if (db == null || key == null) {
            return null;
        }
        try (Cursor c = db.rawQuery(
                "SELECT value_json FROM domain_config WHERE key = ?",
                new String[]{key})) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }

    public static void putJson(SQLiteDatabase db, String key, String valueJson, long updatedMs) {
        if (db == null || key == null || valueJson == null) {
            return;
        }
        ContentValues cv = new ContentValues();
        cv.put("key", key);
        cv.put("value_json", valueJson);
        cv.put("updated_ms", updatedMs);
        db.insertWithOnConflict("domain_config", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    private static void seedIfAbsent(SQLiteDatabase db, String key, String valueJson,
                                     long updatedMs) {
        if (readString(db, key) == null) {
            putJson(db, key, valueJson, updatedMs);
        }
    }
}
