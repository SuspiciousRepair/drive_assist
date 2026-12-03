package com.geely.drivemem.car;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class ScreenTempHubTest {
    @Test public void decodesIntAndFloatForms() {
        assertEquals(Integer.valueOf(2249), ScreenTempHub.decode("2249"));
        assertEquals(Integer.valueOf(2051), ScreenTempHub.decode(" 2051.0 "));
        assertEquals(Integer.valueOf(-150), ScreenTempHub.decode("-150"));
    }

    @Test public void rejectsWhatIsNoNumber() {
        assertNull(ScreenTempHub.decode(null));
        assertNull(ScreenTempHub.decode(""));
        assertNull(ScreenTempHub.decode("abc"));
        assertNull(ScreenTempHub.decode("NaN"));
        assertNull(ScreenTempHub.decode("671876097"));
    }

    @Test public void lineHasOneFieldForEachHeaderColumn() {
        String with = ScreenTempHub.line("2026-12-01 21:00:00", 5L, 2249, 23.44f);
        assertEquals("2026-12-01 21:00:00\t5\t2249\t23.4", with);
        String without = ScreenTempHub.line("2026-12-01 21:00:00", 5L, 2249, null);
        assertEquals("2026-12-01 21:00:00\t5\t2249\t", without);
        assertEquals(ScreenTempHub.HEADER.split("\t", -1).length, without.split("\t", -1).length);
    }
}
