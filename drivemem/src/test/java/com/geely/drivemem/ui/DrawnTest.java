package com.geely.drivemem.ui;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** A screen draws a part only when Drawn says its data changed. */
public class DrawnTest {
    @Test public void aPartIsDrawnOnceForTheSameData() {
        Drawn d = new Drawn();
        assertTrue(d.changed("card", 5));
        assertFalse(d.changed("card", 5));
        assertTrue(d.changed("card", 6));
        assertFalse(d.changed("card", 6));
    }

    @Test public void eachPartCountsByItself() {
        Drawn d = new Drawn();
        assertTrue(d.changed("a", 5));
        assertTrue(d.changed("b", 5));
        assertFalse(d.changed("a", 5));
    }

    @Test public void afterForgetAllEveryPartIsDrawnAgain() {
        Drawn d = new Drawn();
        d.changed("a", 5);
        assertFalse(d.isEmpty());
        d.forgetAll();
        assertTrue(d.isEmpty());
        assertTrue(d.changed("a", 5));
    }
}
