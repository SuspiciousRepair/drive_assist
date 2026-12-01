package com.geely.drivemem.util;

import org.junit.Test;

import static org.junit.Assert.*;

public class CarMediaSessionsTest {
    @Test public void trackKeyIsStableAndIgnoresCaseAndSpaces() {
        String a = CarMediaSessions.trackKey("Queen", "Under Pressure");
        assertEquals(a, CarMediaSessions.trackKey(" queen ", "under pressure "));
        assertTrue(a.startsWith("s-"));
        assertNotEquals(a, CarMediaSessions.trackKey("Queen", "Bohemian Rhapsody"));
        assertEquals(LyricsClient.safeName(a), a);   // usable as a cache file name as is
    }

    @Test public void trackKeyWithNoArtist() {
        assertNotNull(CarMediaSessions.trackKey(null, "Song"));
    }

    @Test public void endsAtIsWhenThePlayingSongEnds() {
        // 4 min song, at 1 min when reported at t=10 s: ends at 190 s.
        assertEquals(190_000, CarMediaSessions.endsAt(true, 60_000, 10_000, 240_000));
        assertEquals(10_000, CarMediaSessions.endsAt(true, 300_000, 10_000, 240_000));
        assertEquals(0, CarMediaSessions.endsAt(false, 60_000, 10_000, 240_000));
        assertEquals(0, CarMediaSessions.endsAt(true, 60_000, 10_000, 0));
    }

    @Test public void stuckAtTheEndIsStaleAfterTheGrace() {
        long g = CarMediaSessions.STALE_GRACE_MS;
        assertEquals(0, CarMediaSessions.staleAt("a", 190_000, 100_000));       // still playing
        assertEquals(200_000 + g, CarMediaSessions.staleAt("a", 190_000, 200_000)); // first seen at the end
        // Android re-stamps the position on each read: the end moves to "now",
        // but the first sighting holds.
        assertEquals(200_000 + g, CarMediaSessions.staleAt("a", 215_000, 215_000));
        assertEquals(200_000 + g, CarMediaSessions.staleAt("a", 240_000, 240_000));
        // Another track starts the count again.
        assertEquals(250_000 + g, CarMediaSessions.staleAt("b", 250_000, 250_000));
        // Playing again (not at the end) clears it.
        assertEquals(0, CarMediaSessions.staleAt("b", 400_000, 260_000));
        assertEquals(300_000 + g, CarMediaSessions.staleAt("b", 300_000, 300_000));
    }

    @Test public void linksOnlyToOpenBrowsersOfOtherApps() {
        assertTrue(CarMediaSessions.usable("com.android.bluetooth", true, null, "com.geely.drivemem"));
        assertFalse(CarMediaSessions.usable("com.geely.drivemem", true, null, "com.geely.drivemem"));
        assertFalse(CarMediaSessions.usable("com.x", false, null, "com.geely.drivemem"));
        assertFalse(CarMediaSessions.usable("com.x", true, "com.x.PRIVATE", "com.geely.drivemem"));
    }

    @Test public void aPausedSongLeavesTheCardAfterTenMinutes() {
        assertEquals(5_000 + CarMediaSessions.PAUSED_SHOW_MS, CarMediaSessions.pausedHideAt(false, 5_000));
        assertEquals(0, CarMediaSessions.pausedHideAt(true, 5_000));    // playing: never by this rule
        assertEquals(0, CarMediaSessions.pausedHideAt(false, 0));       // pause time unknown
    }

    @Test public void onlyBluetoothStartsThroughTheCarsBluetoothApp() {
        assertTrue(CarMediaSessions.viaCarBluetoothApp("com.android.bluetooth"));
        assertFalse(CarMediaSessions.viaCarBluetoothApp("com.njda.carplay"));
        assertFalse(CarMediaSessions.viaCarBluetoothApp(null));
    }

    @Test public void aDisconnectedPhoneLeavesNoSongOnTheCard() {
        // PlaybackState values: 7 error (Bluetooth after the phone leaves), 0 none.
        assertTrue(CarMediaSessions.ended(7));
        assertTrue(CarMediaSessions.ended(0));
        assertFalse(CarMediaSessions.ended(1));   // stopped: Play can still start it
        assertFalse(CarMediaSessions.ended(2));   // paused: still on the card for a while
        assertFalse(CarMediaSessions.ended(3));   // playing
    }

    @Test public void aTickingPlayerThatGoesQuietIsGone() {
        long last = 100_000;
        // CarPlay: an update every ~5 s while playing; the cable pulled stops them.
        assertEquals(last + CarMediaSessions.SILENT_MS, CarMediaSessions.silentAt(true, 3, last));
        assertEquals(0, CarMediaSessions.silentAt(false, 9, last));   // paused: other rules
        assertEquals(0, CarMediaSessions.silentAt(true, 2, last));    // not ticking yet (Bluetooth)
        assertEquals(0, CarMediaSessions.silentAt(true, 5, 0));
    }

    @Test public void aFrozenPlayingSessionIsNotFollowed() {
        long last = 100_000;
        // CarPlay ticked, then the cable came out: gone after SILENT_MS.
        assertFalse(CarMediaSessions.gone(true, 3, last, 0, last, last + 5_000));
        assertTrue(CarMediaSessions.gone(true, 3, last, 0, last, last + CarMediaSessions.SILENT_MS));
        // Bluetooth sends on change only: never gone just for being quiet.
        assertFalse(CarMediaSessions.gone(true, 1, last, 0, last, last + 600_000));
        // "Playing" past the song's end, longer than the grace: gone.
        long ends = 200_000;
        assertFalse(CarMediaSessions.gone(true, 1, last, ends, last, ends + 1_000));
        assertTrue(CarMediaSessions.gone(true, 1, last, ends, last, ends + CarMediaSessions.STALE_GRACE_MS));
        // Paused for long: gone.
        assertTrue(CarMediaSessions.gone(false, 0, 0, 0, 1_000, 1_000 + CarMediaSessions.PAUSED_SHOW_MS));
        assertFalse(CarMediaSessions.gone(false, 0, 0, 0, 1_000, 2_000));
    }

    @Test public void aLostLinkIsTriedAgainLaterAndLater() {
        assertEquals(15_000, CarMediaSessions.relinkDelayMs(0));
        assertEquals(30_000, CarMediaSessions.relinkDelayMs(1));
        assertEquals(60_000, CarMediaSessions.relinkDelayMs(2));
        assertEquals(CarMediaSessions.RELINK_MAX_MS, CarMediaSessions.relinkDelayMs(10));
        assertEquals(CarMediaSessions.RELINK_MAX_MS, CarMediaSessions.relinkDelayMs(1000));
    }

    @Test public void theSamePictureOnTheSameAlbumIsKept() {
        assertEquals(CarMediaSessions.ArtUse.SAME, CarMediaSessions.artUse("a", "a", true));
    }

    @Test public void aNewPictureOnTheSameSongWins() {
        // The phone's grey "no cover" picture first, the real cover after.
        assertEquals(CarMediaSessions.ArtUse.NEW, CarMediaSessions.artUse("a", "a", false));
    }

    @Test public void theLastSongsCoverOnANewAlbumIsNotUsed() {
        assertEquals(CarMediaSessions.ArtUse.STALE, CarMediaSessions.artUse("a", "b", true));
        assertEquals(CarMediaSessions.ArtUse.NEW, CarMediaSessions.artUse("a", "b", false));
    }

    @Test public void theFirstPictureIsNew() {
        assertEquals(CarMediaSessions.ArtUse.NEW, CarMediaSessions.artUse(null, "a", false));
    }

    @Test public void artistLosesThePlayersNote() {
        assertEquals("Parcels", CarMediaSessions.cleanArtist("Parcels \u2022 V\u00eddeo dispon\u00edvel"));
        assertEquals("Parcels", CarMediaSessions.cleanArtist("Parcels"));
        assertEquals("AC/DC", CarMediaSessions.cleanArtist(" AC/DC "));
        assertNull(CarMediaSessions.cleanArtist(null));
    }

    @Test public void artistThatIsOnlyANoteIsKept() {
        assertEquals("\u2022 Live", CarMediaSessions.cleanArtist("\u2022 Live"));
    }

    @Test public void aStoppedCarplaySessionIsSkippedOnceThePhoneLeft() {
        assertTrue(CarMediaSessions.phoneLeft("com.njda.carplay", false, false, false));
        assertFalse(CarMediaSessions.phoneLeft("com.njda.carplay", false, true, false));
        assertTrue(CarMediaSessions.phoneLeft("com.njda.aauto", false, true, false));
        assertFalse(CarMediaSessions.phoneLeft("com.njda.aauto", false, false, true));
    }

    @Test public void aPlayingSessionIsNeverSkippedForTheLink() {
        assertFalse(CarMediaSessions.phoneLeft("com.njda.carplay", true, false, false));
    }

    @Test public void bluetoothDoesNotDependOnThePhoneLink() {
        assertFalse(CarMediaSessions.phoneLeft("com.android.bluetooth", false, false, false));
    }
}
