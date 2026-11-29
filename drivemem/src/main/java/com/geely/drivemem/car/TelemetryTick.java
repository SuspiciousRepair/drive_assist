package com.geely.drivemem.car;

import java.util.Collections;
import java.util.Map;

/**
 * Immutable typed snapshot of a {@code telemetry.tick} bus payload so consumers
 * do not need raw unchecked map casts while legacy Map readers stay supported via {@link #raw()}.
 */
public final class TelemetryTick {
    public static final EntityBus.Topic<TelemetryTick> TOPIC = new EntityBus.Topic<>(
        "telemetry.tick",
        TelemetryTick.class,
        val -> {
            if (val instanceof TelemetryTick) {
                return (TelemetryTick) val;
            }
            if (val instanceof Map) {
                return fromMap((Map<?, ?>) val);
            }
            return null;
        });

    public final Double odometerKm;
    public final Integer batteryPct;
    public final Double batteryRawPct;
    public final Double speedKmh;
    public final Integer gear;
    public final boolean charging;
    public final Double chargeA;
    public final Double chargeV;
    public final Double outsideTempC;
    public final Double instantPowerKwEst;
    private final Map<String, Object> raw;

    private TelemetryTick(
            Double odometerKm,
            Integer batteryPct,
            Double batteryRawPct,
            Double speedKmh,
            Integer gear,
            boolean charging,
            Double chargeA,
            Double chargeV,
            Double outsideTempC,
            Double instantPowerKwEst,
            Map<String, Object> raw) {
        this.odometerKm = odometerKm;
        this.batteryPct = batteryPct;
        this.batteryRawPct = batteryRawPct;
        this.speedKmh = speedKmh;
        this.gear = gear;
        this.charging = charging;
        this.chargeA = chargeA;
        this.chargeV = chargeV;
        this.outsideTempC = outsideTempC;
        this.instantPowerKwEst = instantPowerKwEst;
        this.raw = raw;
    }

    /** Extracts a typed snapshot from a {@link CarActor.Reading}, or null if unavailable. */
    public static TelemetryTick fromReading(CarActor.Reading reading) {
        if (reading == null || reading.status != CarActor.Reading.Status.OK) {
            return null;
        }
        if (reading.value instanceof TelemetryTick) {
            return (TelemetryTick) reading.value;
        }
        if (reading.value instanceof Map) {
            return fromMap((Map<?, ?>) reading.value);
        }
        return null;
    }

    /** Wraps a legacy string-keyed telemetry map into a typed {@link TelemetryTick}. */
    @SuppressWarnings("unchecked")
    public static TelemetryTick fromMap(Map<?, ?> map) {
        if (map == null) {
            return null;
        }
        Map<String, Object> typedRaw = Collections.unmodifiableMap((Map<String, Object>) map);
        return new TelemetryTick(
            asDouble(map.get("odometer")),
            asInt(map.get("battery")),
            asDouble(map.get("battery_raw_pct")),
            asDouble(map.get("speed")),
            asInt(map.get("gear")),
            asCharging(map.get("is_charging")),
            asDouble(map.get("charge_a")),
            asDouble(map.get("charge_v")),
            asDouble(map.get("outside_temp")),
            asDouble(map.get("instant_power_kw_est")),
            typedRaw);
    }

    public Map<String, Object> raw() {
        return raw;
    }

    private static Double asDouble(Object o) {
        if (o instanceof Number) {
            double v = ((Number) o).doubleValue();
            return Double.isFinite(v) ? Double.valueOf(v) : null;
        }
        return null;
    }

    private static Integer asInt(Object o) {
        if (o instanceof Integer) {
            return (Integer) o;
        }
        if (o instanceof Number) {
            return Integer.valueOf(((Number) o).intValue());
        }
        return null;
    }

    private static boolean asCharging(Object o) {
        if (o instanceof Boolean) {
            return ((Boolean) o).booleanValue();
        }
        if (o instanceof Number) {
            return ((Number) o).intValue() != 0;
        }
        return false;
    }
}
