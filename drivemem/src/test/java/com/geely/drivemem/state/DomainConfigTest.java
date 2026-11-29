package com.geely.drivemem.state;

import org.json.JSONObject;
import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class DomainConfigTest {

    @Test
    public void scheduleConfigJsonRoundTripsFieldsExtrasAndPickup() {
        CarDiary.ScheduleConfig cfg = new CarDiary.ScheduleConfig(
            7, 14, false,
            12_000, 15_000, 18,
            15_000, 12,
            30_000, 36,
            60_000, 48,
            40_000, 24,
            9, 30);
        cfg.pickupMs = 1_750_000_000_000L;
        cfg.pickupKm = 123.5;
        Map<CarDiary.Category, int[]> extras = new LinkedHashMap<>();
        extras.put(CarDiary.Category.WASH_DETAIL, new int[]{0, 0, 21});
        cfg.extras = extras;

        String json = DomainConfig.scheduleConfigToJson(cfg, 9999L);
        CarDiary.ScheduleConfig out = DomainConfig.scheduleConfigFromJson(json);

        assertEquals(7, out.balanceDays);
        assertEquals(14, out.tirePressureDays);
        assertFalse(out.coldSnapEnabled);
        assertEquals(12_000, out.tireRotationKm);
        assertEquals(15_000, out.serviceKm);
        assertEquals(18, out.serviceMonths);
        assertEquals(30_000, out.brakeFluidKm);
        assertEquals(36, out.brakeFluidMonths);
        assertEquals(9, out.wipersMonths);
        assertEquals(30, out.battery12vMonths);
        assertEquals(1_750_000_000_000L, out.pickupMs);
        assertEquals(123.5, out.pickupKm, 0.001);
        assertTrue(out.extras.containsKey(CarDiary.Category.WASH_DETAIL));
        assertArrayEquals(new int[]{0, 0, 21}, out.extras.get(CarDiary.Category.WASH_DETAIL));
    }

    @Test
    public void unknownExtrasAndMalformedJsonAreHandledSafely() throws Exception {
        JSONObject root = new JSONObject(
            DomainConfig.scheduleConfigToJson(CarDiary.ScheduleConfig.defaults(), 1L));
        JSONObject extras = new JSONObject();
        extras.put("FUTURE_CATEGORY_XYZ", new JSONObject().put("km", 5000).put("months", 6).put("days", 0));
        extras.put("WAX_CERAMIC", new JSONObject().put("km", 0).put("months", 3).put("days", 0));
        root.put("extras", extras);

        CarDiary.ScheduleConfig parsed = DomainConfig.scheduleConfigFromJson(root.toString());
        assertEquals(1, parsed.extras.size());
        assertArrayEquals(new int[]{0, 3, 0}, parsed.extras.get(CarDiary.Category.WAX_CERAMIC));

        CarDiary.ScheduleConfig fallbackNull = DomainConfig.scheduleConfigFromJson(null);
        CarDiary.ScheduleConfig fallbackBad = DomainConfig.scheduleConfigFromJson("{bad-json");
        CarDiary.ScheduleConfig defs = CarDiary.ScheduleConfig.defaults();
        assertEquals(defs.serviceKm, fallbackNull.serviceKm);
        assertEquals(defs.tirePressureDays, fallbackBad.tirePressureDays);
    }
}
