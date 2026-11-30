package com.geely.drivemem.car;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The charging current is not read while the plug says "no cable": the
 * vendor VHAL logs every read, and without a plug car.is_charging is 0
 * whatever the current says. The car's current value latches after the
 * cable is out; the hub key is then 0, not the latched value. */
public class CarActorChargePollTest {
    private static final int CHARGE_A = 605291008, PLUG = 557887621;

    @Test public void noCableNoCurrentRead() {
        CarActorTestHarness h = new CarActorTestHarness();
        h.car().seedIntRaw(CHARGE_A, 0, 12);   // a current sensor stuck at 12 A
        h.car().seedIntRaw(PLUG, 0, 0);
        h.tickNow();
        assertEquals(0f, ((Number) h.actor().get("car.charge_a").value).floatValue(), 0f);
        assertEquals(0, h.actor().get("car.is_charging").value);

        // The cable goes in: the same tick reads the plug, then the current.
        h.car().seedIntRaw(PLUG, 0, 1);
        h.tickNow();
        assertEquals(12f, ((Number) h.actor().get("car.charge_a").value).floatValue(), 0f);
        assertEquals(1, h.actor().get("car.is_charging").value);

        // And out again.
        h.car().seedIntRaw(PLUG, 0, 0);
        h.tickNow();
        assertEquals(0f, ((Number) h.actor().get("car.charge_a").value).floatValue(), 0f);
        assertEquals(0, h.actor().get("car.is_charging").value);
    }

    @Test public void onlyAGoodNoCableReadingStopsTheRead() {
        assertTrue(CarActor.unplugged(CarActor.Reading.ok(0)));
        assertFalse(CarActor.unplugged(CarActor.Reading.ok(1)));
        assertFalse(CarActor.unplugged(CarActor.Reading.error("no reading")));
        assertFalse(CarActor.unplugged(CarActor.Reading.LOADING));
        assertFalse(CarActor.unplugged(null));
    }
}
