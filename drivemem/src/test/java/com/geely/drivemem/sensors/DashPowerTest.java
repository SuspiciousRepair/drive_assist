package com.geely.drivemem.sensors;

import com.geely.drivemem.car.CarActor;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/** DashPower: what the dashcam is told about the battery power, and when. */
public class DashPowerTest {
    private static final CarActor.Reading D = CarActor.Reading.ok(8), P = CarActor.Reading.ok(4);

    private static final class Out implements DashPower.Core.Out {
        final List<String> log = new ArrayList<>();
        boolean timer;
        @Override public void send(Integer kw) { log.add("send " + kw); }
        @Override public void repeatIn(long ms) { timer = true; log.add("repeat " + ms); }
        @Override public void cancelRepeat() { timer = false; }
        String take() { String s = String.join(", ", log); log.clear(); return s; }
    }

    @Test public void wholeKwOutOfPark() {
        assertEquals(Integer.valueOf(12), DashPower.shown(CarActor.Reading.ok(12.4), D));
        assertEquals(Integer.valueOf(-30), DashPower.shown(CarActor.Reading.ok(-29.6f), D));
        assertEquals(Integer.valueOf(0), DashPower.shown(CarActor.Reading.ok(0.3), CarActor.Reading.ok(2)));
    }

    @Test public void nothingInParkOrWithoutAGear() {
        assertNull(DashPower.shown(CarActor.Reading.ok(1.2), P));
        assertNull(DashPower.shown(CarActor.Reading.ok(1.2), CarActor.Reading.NOT_AVAILABLE));
        assertNull(DashPower.shown(CarActor.Reading.ok(1.2), null));
    }

    @Test public void nothingWithoutAPower() {
        assertNull(DashPower.shown(CarActor.Reading.NOT_AVAILABLE, D));
        assertNull(DashPower.shown(CarActor.Reading.error("x"), D));
        assertNull(DashPower.shown(CarActor.Reading.ok("12"), D));
        assertNull(DashPower.shown(CarActor.Reading.ok(Double.NaN), D));
        assertNull(DashPower.shown(null, D));
    }

    @Test public void aValueIsSentAndRepeatedUntilItIsGone() {
        DashPower.Core c = new DashPower.Core();
        Out o = new Out();
        c.onValue(12, o);
        assertEquals("send 12, repeat " + DashPower.REPEAT_MS, o.take());
        c.onRepeat(o);
        assertEquals("send 12, repeat 4000", o.take());
        c.onValue(null, o);
        assertEquals("send null", o.take());
        assertFalse("not known stops the repeat", o.timer);
        c.onRepeat(o);
        assertEquals("", o.take());
    }

    @Test public void theSameValueIsNotSentTwice() {
        DashPower.Core c = new DashPower.Core();
        Out o = new Out();
        c.onValue(12, o);
        c.onValue(12, o);
        assertEquals("send 12, repeat 4000", o.take());
        c.onValue(-3, o);
        assertEquals("send -3, repeat 4000", o.take());
    }

    // In Park from the start: the helper already shows nothing.
    @Test public void notKnownAtTheStartIsNotSent() {
        DashPower.Core c = new DashPower.Core();
        Out o = new Out();
        c.onValue(null, o);
        c.onValue(null, o);
        assertEquals("", o.take());
    }
}
