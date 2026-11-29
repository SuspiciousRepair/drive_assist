package com.geely.drivemem.net;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class NetGateTest {

    @Test
    public void backoffDoublesCapsAndResetsCleanly() {
        NetGate gate = new NetGate(1_000L, 5_000L);

        assertFalse(gate.canAttempt(10_000L, false));
        assertEquals(0, gate.consecutiveFailures());
        assertTrue(gate.canAttempt(10_000L, true));

        assertEquals(11_000L, gate.recordFailure(10_000L));
        assertEquals(1, gate.consecutiveFailures());
        assertFalse(gate.canAttempt(10_999L, true));
        assertTrue(gate.canAttempt(11_000L, true));

        assertEquals(13_000L, gate.recordFailure(11_000L));
        assertEquals(17_000L, gate.recordFailure(13_000L));
        // Capped at maxBackoffMs = 5_000
        assertEquals(22_000L, gate.recordFailure(17_000L));
        assertEquals(22_000L, gate.nextAllowedMs());

        gate.recordSuccess(22_500L);
        assertEquals(0, gate.consecutiveFailures());
        assertTrue(gate.canAttempt(22_500L, true));

        gate.recordFailure(23_000L);
        gate.reset();
        assertEquals(0, gate.consecutiveFailures());
        assertEquals(0L, gate.nextAllowedMs());
        assertTrue(gate.canAttempt(23_001L, true));
    }
}
