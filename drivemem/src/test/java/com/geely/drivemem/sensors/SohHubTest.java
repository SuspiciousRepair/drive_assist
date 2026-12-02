package com.geely.drivemem.sensors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import com.geely.drivemem.car.CarActor;

import org.junit.Test;

public class SohHubTest {
    @Test public void decodesTenthsOfPercent() {
        assertEquals(99.9f, SohHub.decode("999"), 0.001f);
        assertEquals(99.9f, SohHub.decode(" 999.0 "), 0.001f);
        assertEquals(100f, SohHub.decode("1000"), 0.001f);
        assertEquals(87.5f, SohHub.decode("875"), 0.001f);
    }

    @Test public void rejectsNoValueAndWhatIsNoPercent() {
        assertNull(SohHub.decode(null));
        assertNull(SohHub.decode(""));
        assertNull(SohHub.decode("abc"));
        assertNull(SohHub.decode("NaN"));
        assertNull(SohHub.decode("0"));
        assertNull(SohHub.decode("-5"));
        assertNull(SohHub.decode("1001"));
    }

    @Test public void carValueWinsOverTheDongle() {
        CarActor.Reading car = CarActor.Reading.ok(99.9f);
        CarActor.Reading obd = CarActor.Reading.ok(99.8f);
        assertSame(car, SohHub.pick(car, obd));
        assertEquals(SohHub.SOURCE_CAR, SohHub.source(car, obd));
    }

    @Test public void dongleIsUsedWhenTheCarGivesNothing() {
        CarActor.Reading obd = CarActor.Reading.ok(99.8f);
        assertSame(obd, SohHub.pick(CarActor.Reading.NOT_AVAILABLE, obd));
        assertSame(obd, SohHub.pick(CarActor.Reading.error("no reading"), obd));
        assertEquals(SohHub.SOURCE_OBD, SohHub.source(CarActor.Reading.NOT_AVAILABLE, obd));
    }

    @Test public void nothingWhenNeitherHasIt() {
        assertSame(CarActor.Reading.NOT_AVAILABLE,
            SohHub.pick(CarActor.Reading.NOT_AVAILABLE, CarActor.Reading.NOT_AVAILABLE));
        assertNull(SohHub.source(CarActor.Reading.NOT_AVAILABLE, CarActor.Reading.NOT_AVAILABLE));
    }
}
