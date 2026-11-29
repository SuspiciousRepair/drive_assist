package com.geely.drivemem.car;

import org.junit.Test;

import static org.junit.Assert.*;

/** car-events.log takes lines from ModeHelper only, one short line each. */
public class HelperEventsTest {
    @Test public void lineFromModeHelperIsWritten() {
        assertEquals("cluster: 15 s after start -> sent night",
            HelperEvents.clean("com.geely.modehelper", "cluster: 15 s after start -> sent night"));
    }

    @Test public void lineFromAnyOtherAppIsDropped() {
        assertNull(HelperEvents.clean("com.example.other", "cluster: sent night"));
        assertNull(HelperEvents.clean(null, "cluster: sent night"));
    }

    @Test public void emptyOrMissingLineIsDropped() {
        assertNull(HelperEvents.clean("com.geely.modehelper", null));
        assertNull(HelperEvents.clean("com.geely.modehelper", " \n\t "));
    }

    @Test public void tabsAndLineBreaksCannotAddColumnsOrLines() {
        assertEquals("a b c", HelperEvents.clean("com.geely.modehelper", "a\tb\nc"));
    }

    @Test public void longLineIsCut() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 500; i++) b.append('x');
        assertEquals(HelperEvents.MAX_LINE,
            HelperEvents.clean("com.geely.modehelper", b.toString()).length());
    }
}
