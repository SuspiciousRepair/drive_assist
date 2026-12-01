package com.geely.drivemem.car;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class CruiseHubTest {
    @Test public void decodesIntAndFloatForms() {
        assertEquals(Integer.valueOf(CruiseHub.OFF), CruiseHub.decode("0"));
        assertEquals(Integer.valueOf(1), CruiseHub.decode("1.0"));
        assertEquals(Integer.valueOf(7), CruiseHub.decode("7"));
        assertEquals(Integer.valueOf(3), CruiseHub.decode(" 3.0 "));
    }

    @Test public void passesAnUnknownStateOnAsTheCarGaveIt() {
        assertEquals(Integer.valueOf(9), CruiseHub.decode("9"));
    }

    @Test public void onIsThreeToSeven() {
        org.junit.Assert.assertFalse(CruiseHub.isOn(null));
        org.junit.Assert.assertFalse(CruiseHub.isOn(0));
        org.junit.Assert.assertFalse(CruiseHub.isOn(1));
        org.junit.Assert.assertFalse(CruiseHub.isOn(2));
        for (int s = 3; s <= 7; s++) org.junit.Assert.assertTrue(CruiseHub.isOn(s));
        org.junit.Assert.assertFalse(CruiseHub.isOn(8));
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
