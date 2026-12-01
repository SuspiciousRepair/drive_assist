package com.geely.drivemem.car;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class CruiseHubTest {
    @Test public void decodesIntAndFloatForms() {
        assertEquals(Integer.valueOf(CruiseHub.OFF), CruiseHub.decode("0"));
        assertEquals(Integer.valueOf(CruiseHub.ARMED), CruiseHub.decode("1.0"));
        assertEquals(Integer.valueOf(CruiseHub.ACTIVE), CruiseHub.decode("7"));
        assertEquals(Integer.valueOf(CruiseHub.ACTIVE), CruiseHub.decode(" 7.0 "));
    }

    @Test public void passesAnUnknownStateOnAsTheCarGaveIt() {
        assertEquals(Integer.valueOf(3), CruiseHub.decode("3"));
    }

    @Test public void rejectsWhatIsNoStateNumber() {
        assertNull(CruiseHub.decode(null));
        assertNull(CruiseHub.decode(""));
        assertNull(CruiseHub.decode("abc"));
        assertNull(CruiseHub.decode("NaN"));
        assertNull(CruiseHub.decode("-1"));
        assertNull(CruiseHub.decode("4000"));
    }
}
