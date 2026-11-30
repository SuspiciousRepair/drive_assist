package com.geely.drivemem.car;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** A screen poll rests while the screen is asleep: the vendor VHAL logs every
 * read, and nobody is in the car to see an ambient light value. The cache
 * keeps the last value, and the first tick awake reads again. An ordinary
 * poll (charging, the plug) never rests. */
public class CarActorScreenPollTest {

    @Test public void screenPollRestsWhileAsleepAndReadsAgainOnWake() {
        CarActorTestHarness h = new CarActorTestHarness();
        final boolean[] awake = {true};
        h.actor().setScreenStateForTesting(() -> awake[0]);
        final int[] screenReads = {0}, plainReads = {0};
        h.actor().registerScreenPoll("test.screen", 4000, c -> CarActor.Reading.ok(++screenReads[0]));
        h.actor().registerPoll("test.plain", 2000, c -> CarActor.Reading.ok(++plainReads[0]));
        h.tickNow();   // runs both registrations (one read each) and one tick
        int s0 = screenReads[0], p0 = plainReads[0];

        awake[0] = false;
        h.tickNow();
        h.tickNow();
        assertEquals("no read while asleep", s0, screenReads[0]);
        assertEquals("the cache keeps the last value", s0, h.actor().get("test.screen").value);
        assertEquals("an ordinary poll goes on", p0 + 2, plainReads[0]);

        awake[0] = true;
        h.tickNow();
        assertEquals("read on the first tick awake", s0 + 1, screenReads[0]);
    }
}
