package com.geely.drivemem.state;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class CareScheduleEngineAndTcoTest {
    private static final long DAY = 86_400_000L;

    private static CarDiary.Entry entry(long id, CarDiary.Category cat, long tsMs,
                                        Double odoKm, Double cost, String metaJson) {
        return new CarDiary.Entry(id, "u-" + id, tsMs, cat.kind, cat,
            CarDiary.STATUS_DONE, odoKm, null, null, null, cost,
            null, null, null, null, null, metaJson, 1);
    }

    private static CarDiary.DueStatus find(List<CarDiary.DueStatus> list, CarDiary.Category c) {
        for (CarDiary.DueStatus d : list) {
            if (d.category == c) {
                return d;
            }
        }
        throw new AssertionError("Missing category " + c);
    }

    @Test
    public void careScheduleEngineHandlesBundledTopUpPostponeAndUrgency() {
        long now = 1_800_000_000_000L;
        CarDiary.Entry svc = entry(1, CarDiary.Category.SERVICE, now - 30 * DAY, 10_000.0, 500.0,
            "{\"bundled\":[\"CABIN_FILTER\"]}");
        CarDiary.Entry coolantOrig = entry(2, CarDiary.Category.COOLANT, now - 100 * DAY, 1_000.0, null,
            CarDiary.buildCoolantMeta(false));
        CarDiary.Entry coolantTopUp = entry(3, CarDiary.Category.COOLANT, now - 5 * DAY, 19_500.0, 50.0,
            CarDiary.buildCoolantMeta(true));
        CarDiary.Entry wipers = entry(4, CarDiary.Category.WIPERS, now - 400 * DAY, 5_000.0, 120.0, null);
        CarDiary.Entry wipersPostponed = entry(5, CarDiary.Category.WIPERS, now - 2 * DAY, null, null,
            CarDiary.buildPostponedMeta(25_000, null));

        List<CarDiary.Entry> entries = Arrays.asList(svc, coolantOrig, coolantTopUp, wipers, wipersPostponed);
        List<CarDiary.DueStatus> dues = CareScheduleEngine.computeDueStatuses(
            entries, 20_000.0, now, 20.0, CarDiary.ScheduleConfig.defaults());

        // Bundled cabin filter tracks the service timestamp & odo
        CarDiary.DueStatus cabin = find(dues, CarDiary.Category.CABIN_FILTER);
        assertEquals(10_000.0, cabin.kmSinceLast, 0.01);

        // Coolant top-up does not reset original coolant flush baseline (1,000 km -> 19,000 km ago)
        CarDiary.DueStatus coolant = find(dues, CarDiary.Category.COOLANT);
        assertEquals(19_000.0, coolant.kmSinceLast, 0.01);

        // Postponed wipers now wait until 25,000 km (+5,000 km remaining), not overdue
        CarDiary.DueStatus wiperDue = find(dues, CarDiary.Category.WIPERS);
        assertFalse(wiperDue.overdue);
        assertEquals(5_000.0, wiperDue.kmRemaining, 0.01);

        CarDiary.DueStatus urgent = CareScheduleEngine.mostUrgent(dues, 40.0);
        assertNotNull(urgent);
        List<CarDiary.DueStatus> top2 = CareScheduleEngine.scheduleRows(dues, 40.0, 2);
        assertEquals(2, top2.size());
        assertEquals(urgent.category, top2.get(0).category);
    }

    @Test
    public void tcoCalculatorBucketsAndProrationMatchCarDiaryDelegates() {
        long t0 = 1_800_000_000_000L;
        long winStart = t0;
        long winEnd = t0 + 30L * DAY;
        CarDiary.Entry insurance = entry(1, CarDiary.Category.INSURANCE, t0, null, 3650.0, null);
        CarDiary.Entry wash = entry(2, CarDiary.Category.WASH_DETAIL, t0 + 5L * DAY, null, 80.0, null);
        CarDiary.Entry tollNote = entry(3, CarDiary.Category.TOLL, t0 + 7L * DAY, null, 45.0, null);

        List<CarDiary.Entry> list = Arrays.asList(insurance, wash, tollNote);
        CarDiary.TcoSummary calc = TcoCalculator.computeTco(
            120.0, 30.0, list, 1000.0, winStart, winEnd, winStart, winEnd, false);
        CarDiary.TcoSummary delegate = CarDiary.computeTco(
            120.0, 30.0, list, 1000.0, winStart, winEnd, winStart, winEnd, false);

        assertEquals(delegate.totalCost, calc.totalCost, 0.001);
        assertEquals(delegate.chargeCost, calc.chargeCost, 0.001);
        assertEquals(delegate.maintenanceCost, calc.maintenanceCost, 0.001);
        assertEquals(delegate.roadCost, calc.roadCost, 0.001);
        assertEquals(delegate.bureaucracyCost, calc.bureaucracyCost, 0.001);
        assertTrue(calc.prorated);
        assertEquals(120.0, calc.chargeCost, 0.001);
        assertEquals(80.0, calc.maintenanceCost, 0.001);
        assertEquals(75.0, calc.roadCost, 0.001);
        assertEquals(300.0, calc.bureaucracyCost, 1.0);
        assertEquals(0.0, TcoCalculator.entryCostForWindow(null, 0, 1, 0, 1, true), 0.0001);
        assertEquals(0.0,
            TcoCalculator.computeTco(0.0, Collections.emptyList(), 0.0, 0L, 1L, true).totalCost,
            0.0001);
    }
}
