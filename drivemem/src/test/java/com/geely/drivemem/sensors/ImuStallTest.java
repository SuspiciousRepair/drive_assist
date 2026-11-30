package com.geely.drivemem.sensors;

import org.junit.Test;

import static org.junit.Assert.*;

/** ImuStall: a listening sensor that sends nothing gets one wake request,
 * not a stream of them. */
public class ImuStallTest {
    private static final long T0 = 1_000_000L;

    @Test public void notListeningNeverWakes() {
        assertFalse(ImuStall.shouldWake(T0 + 3_600_000L, 0, 0, 0, 0));
    }

    @Test public void silentSinceRegistrationWakesAfterTheWait() {
        assertFalse(ImuStall.shouldWake(T0 + ImuStall.SILENT_MS - 1, T0, 0, 0, 0));
        assertTrue(ImuStall.shouldWake(T0 + ImuStall.SILENT_MS, T0, 0, 0, 0));
    }

    @Test public void anOldSampleFromBeforeTheSleepDoesNotCount() {
        // The last sample is from yesterday's drive; the wait runs from the
        // registration, not from that sample.
        long old = T0 - 50_000_000L;
        assertFalse(ImuStall.shouldWake(T0 + 5_000, T0, old, 0, 0));
        assertTrue(ImuStall.shouldWake(T0 + ImuStall.SILENT_MS, T0, old, 0, 0));
    }

    @Test public void aLiveSensorIsLeftAlone() {
        long now = T0 + 600_000L;
        assertFalse(ImuStall.shouldWake(now, T0, now - 500, 0, 0));
    }

    @Test public void aSensorThatStopsMidDriveWakes() {
        long last = T0 + 600_000L;
        assertFalse(ImuStall.shouldWake(last + ImuStall.SILENT_MS - 1, T0, last, 0, 0));
        assertTrue(ImuStall.shouldWake(last + ImuStall.SILENT_MS, T0, last, 0, 0));
    }

    @Test public void secondRequestWaitsForTheRetryTime() {
        long wake = T0 + ImuStall.SILENT_MS;
        assertFalse(ImuStall.shouldWake(wake + 60_000, T0, 0, wake, 1));
        assertFalse(ImuStall.shouldWake(wake + ImuStall.RETRY_MS - 1, T0, 0, wake, 1));
        assertTrue(ImuStall.shouldWake(wake + ImuStall.RETRY_MS, T0, 0, wake, 1));
    }

    @Test public void retryTimeHoldsAcrossAShortStopInPark() {
        // New drive (count back to 0) two minutes after a request.
        long wake = T0;
        long drive2 = wake + 120_000;
        assertFalse(ImuStall.shouldWake(drive2 + ImuStall.SILENT_MS, drive2, 0, wake, 0));
        assertTrue(ImuStall.shouldWake(wake + ImuStall.RETRY_MS, drive2, 0, wake, 0));
    }

    @Test public void stopsAfterTheMostForOneDrive() {
        long wake = T0;
        assertFalse(ImuStall.shouldWake(wake + 10 * ImuStall.RETRY_MS, T0, 0, wake, ImuStall.MAX_PER_DRIVE));
    }

    @Test public void retryIsLongerThanTheHelpersOwnGap() {
        // ModeHelper refuses a second restart inside five minutes.
        assertTrue(ImuStall.RETRY_MS > 5 * 60_000L);
    }

    @Test public void gapBetweenSamples() {
        assertFalse(ImuStall.afterGap(T0, 0));                       // the first sample ever
        assertFalse(ImuStall.afterGap(T0 + 500, T0));                // one batch apart
        assertTrue(ImuStall.afterGap(T0 + ImuStall.GAP_MS, T0));
    }
}
