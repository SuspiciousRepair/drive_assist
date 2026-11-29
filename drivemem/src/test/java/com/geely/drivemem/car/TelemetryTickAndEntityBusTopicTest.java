package com.geely.drivemem.car;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class TelemetryTickAndEntityBusTopicTest {

    @Test
    public void telemetryTickExtractsTypedFieldsAndPreservesRawMap() {
        Map<String, Object> raw = new HashMap<>();
        raw.put("odometer", 15432.5f);
        raw.put("battery", 78);
        raw.put("battery_raw_pct", 77.6d);
        raw.put("speed", 64.2f);
        raw.put("gear", 16);
        raw.put("is_charging", true);
        raw.put("charge_a", 30.5f);
        raw.put("charge_v", 220.0f);
        raw.put("outside_temp", 26.5f);
        raw.put("instant_power_kw_est", Double.NaN);

        TelemetryTick tick = TelemetryTick.fromMap(raw);
        assertNotNull(tick);
        assertEquals(15432.5, tick.odometerKm, 0.001);
        assertEquals(Integer.valueOf(78), tick.batteryPct);
        assertEquals(77.6, tick.batteryRawPct, 0.001);
        assertEquals(64.2, tick.speedKmh, 0.01);
        assertEquals(Integer.valueOf(16), tick.gear);
        assertTrue(tick.charging);
        assertEquals(30.5, tick.chargeA, 0.01);
        assertEquals(220.0, tick.chargeV, 0.01);
        assertEquals(26.5, tick.outsideTempC, 0.01);
        assertNull(tick.instantPowerKwEst);
        assertEquals(78, tick.raw().get("battery"));

        assertSame(tick, TelemetryTick.fromReading(CarActor.Reading.ok(tick)));
        TelemetryTick fromMapReading = TelemetryTick.fromReading(CarActor.Reading.ok(raw));
        assertNotNull(fromMapReading);
        assertEquals(Integer.valueOf(78), fromMapReading.batteryPct);

        assertNull(TelemetryTick.fromReading(null));
        assertNull(TelemetryTick.fromReading(CarActor.Reading.error("unavailable")));
    }

    @Test
    public void entityBusTopicSupportsTypedAndLegacyMapPublications() {
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<TelemetryTick> lastTick = new AtomicReference<>();
        EntityBus.Listener handle = EntityBus.subscribe(TelemetryTick.TOPIC, tick -> {
            calls.incrementAndGet();
            lastTick.set(tick);
        });
        assertNotNull(handle);
        try {
            Map<String, Object> m = new HashMap<>();
            m.put("odometer", 100.0);
            m.put("battery", 60);
            m.put("is_charging", false);
            TelemetryTick explicit = TelemetryTick.fromMap(m);

            // Typed publish
            EntityBus.publish(TelemetryTick.TOPIC, explicit);
            assertEquals(1, calls.get());
            assertSame(explicit, lastTick.get());

            // Legacy raw Map publish onto "telemetry.tick" adapted automatically via TOPIC
            Map<String, Object> m2 = new HashMap<>();
            m2.put("odometer", 102.5);
            m2.put("battery", 59);
            m2.put("is_charging", true);
            EntityBus.publish("telemetry.tick", CarActor.Reading.ok(m2));
            assertEquals(2, calls.get());
            assertNotNull(lastTick.get());
            assertEquals(102.5, lastTick.get().odometerKm, 0.001);
            assertTrue(lastTick.get().charging);

            // Non-OK reading ignored
            EntityBus.publish("telemetry.tick", CarActor.Reading.error("unavailable"));
            assertEquals(2, calls.get());
        } finally {
            EntityBus.unsubscribe(TelemetryTick.TOPIC.key, handle);
        }

        // Unsubscribed handle receives no further events
        EntityBus.publish("telemetry.tick", CarActor.Reading.ok(new HashMap<String, Object>()));
        assertEquals(2, calls.get());
        assertFalse(TelemetryTick.fromMap(new HashMap<String, Object>()).charging);
    }
}
