package com.geely.drivemem;

import com.geely.drivemem.controls.ThreeFingerSwipe;

import org.junit.Test;
import static org.junit.Assert.*;
import static com.geely.drivemem.controls.ThreeFingerSwipe.*;

// Three fingers on the home screen: up/down = the car's temperature, right/left = its fan.
public class ThreeFingerSwipeTest {
    static final int H = 1080;   // the panel height in px

    private static ThreeFingerSwipe threeDown(float x, float y) {
        ThreeFingerSwipe s = new ThreeFingerSwipe();
        assertEquals(PASS, s.feed(ACTION_DOWN, 1, x, y, H));
        assertEquals(PASS, s.feed(ACTION_POINTER_DOWN, 2, x, y, H));
        assertEquals(CLAIM, s.feed(ACTION_POINTER_DOWN, 3, x, y, H));
        return s;
    }

    @Test public void upIsTempUpOnceThenTheTouchIsSwallowedToTheEnd() {
        ThreeFingerSwipe s = threeDown(900, 700);
        assertTrue(s.claimed());
        assertEquals(SWALLOW, s.feed(ACTION_MOVE, 3, 900, 650, H));   // not far enough yet
        assertEquals(TEMP_UP, s.feed(ACTION_MOVE, 3, 900, 500, H));
        // One swipe is one mark: going on does nothing more.
        assertEquals(SWALLOW, s.feed(ACTION_MOVE, 3, 900, 200, H));
        assertEquals(SWALLOW, s.feed(ACTION_POINTER_UP, 3, 900, 200, H));
        assertEquals(SWALLOW, s.feed(ACTION_POINTER_UP, 2, 900, 200, H));
        assertEquals(SWALLOW, s.feed(ACTION_UP, 1, 900, 200, H));
        assertFalse(s.claimed());
    }

    @Test public void downIsTempDown() {
        ThreeFingerSwipe s = threeDown(900, 300);
        assertEquals(TEMP_DOWN, s.feed(ACTION_MOVE, 3, 900, 500, H));
    }

    @Test public void rightIsFanUpAndLeftIsFanDown() {
        ThreeFingerSwipe s = threeDown(900, 500);
        assertEquals(FAN_UP, s.feed(ACTION_MOVE, 3, 1100, 520, H));
        ThreeFingerSwipe t = threeDown(900, 500);
        assertEquals(FAN_DOWN, t.feed(ACTION_MOVE, 3, 700, 480, H));
    }

    // The longer axis of the move decides.
    @Test public void aSlantedSwipeGoesToItsLongerAxis() {
        ThreeFingerSwipe s = threeDown(900, 500);
        assertEquals(FAN_UP, s.feed(ACTION_MOVE, 3, 1400, 350, H));     // more right than up
        ThreeFingerSwipe t = threeDown(900, 500);
        assertEquals(TEMP_UP, t.feed(ACTION_MOVE, 3, 1000, 300, H));    // more up than right
    }

    @Test public void oneAndTwoFingersAreNeverOurs() {
        ThreeFingerSwipe s = new ThreeFingerSwipe();
        assertEquals(PASS, s.feed(ACTION_DOWN, 1, 900, 700, H));
        assertEquals(PASS, s.feed(ACTION_MOVE, 1, 900, 100, H));
        assertEquals(PASS, s.feed(ACTION_POINTER_DOWN, 2, 900, 100, H));
        assertEquals(PASS, s.feed(ACTION_MOVE, 2, 900, 900, H));
        assertEquals(PASS, s.feed(ACTION_POINTER_UP, 2, 900, 900, H));
        assertEquals(PASS, s.feed(ACTION_UP, 1, 900, 900, H));
        assertFalse(s.claimed());
    }

    @Test public void aFourthFingerSpoilsTheTouch() {
        ThreeFingerSwipe s = threeDown(900, 700);
        assertEquals(SWALLOW, s.feed(ACTION_POINTER_DOWN, 4, 900, 700, H));
        assertEquals(SWALLOW, s.feed(ACTION_MOVE, 4, 900, 300, H));
        assertEquals(SWALLOW, s.feed(ACTION_POINTER_UP, 4, 900, 300, H));
        // Back to three fingers: still nothing for this touch.
        assertEquals(SWALLOW, s.feed(ACTION_MOVE, 3, 900, 100, H));
    }

    // When a finger lifts, the mean of the rest jumps. That is not a swipe.
    @Test public void aMoveWithAFingerLiftedDoesNotCount() {
        ThreeFingerSwipe s = threeDown(900, 700);
        assertEquals(SWALLOW, s.feed(ACTION_POINTER_UP, 3, 900, 700, H));
        assertEquals(SWALLOW, s.feed(ACTION_MOVE, 2, 900, 300, H));
    }

    @Test public void theNextTouchStartsClean() {
        ThreeFingerSwipe s = threeDown(900, 700);
        assertEquals(TEMP_UP, s.feed(ACTION_MOVE, 3, 900, 400, H));
        assertEquals(SWALLOW, s.feed(ACTION_UP, 1, 900, 400, H));
        assertEquals(PASS, s.feed(ACTION_DOWN, 1, 900, 400, H));
        assertEquals(PASS, s.feed(ACTION_UP, 1, 900, 400, H));
        ThreeFingerSwipe t = threeDown(900, 400);
        assertEquals(TEMP_DOWN, t.feed(ACTION_MOVE, 3, 900, 700, H));
    }

    @Test public void aCancelEndsIt() {
        ThreeFingerSwipe s = threeDown(900, 700);
        assertEquals(SWALLOW, s.feed(ACTION_CANCEL, 3, 900, 700, H));
        assertFalse(s.claimed());
    }

    // The move is a part of the screen, not dp (1 dp = 1 px on this panel).
    @Test public void theMoveIsAPartOfTheScreenHeight() {
        int need = Math.round(H * 0.12f);
        ThreeFingerSwipe s = threeDown(900, 700);
        assertEquals(SWALLOW, s.feed(ACTION_MOVE, 3, 900, 700 - need + 5, H));
        assertEquals(TEMP_UP, s.feed(ACTION_MOVE, 3, 900, 700 - need - 1, H));
        ThreeFingerSwipe t = threeDown(900, 700);
        assertEquals(SWALLOW, t.feed(ACTION_MOVE, 3, 900 + need - 5, 700, H));
        assertEquals(FAN_UP, t.feed(ACTION_MOVE, 3, 900 + need + 1, 700, H));
    }

    // When the window has no height yet, a swipe does nothing.
    @Test public void noHeightNoMove() {
        ThreeFingerSwipe s = threeDown(900, 700);
        assertEquals(SWALLOW, s.feed(ACTION_MOVE, 3, 900, 100, 0));
    }
}
