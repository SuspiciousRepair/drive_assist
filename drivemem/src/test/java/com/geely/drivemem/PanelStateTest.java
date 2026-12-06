package com.geely.drivemem;

import com.geely.drivemem.state.PanelState;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class PanelStateTest {

    private static final class Recorder implements PanelState.Listener {
        String last;
        int calls;

        @Override
        public void onPanel(String json) {
            last = json;
            calls++;
        }
    }

    private static final class MemoryStore implements PanelState.Store {
        String saved = "";

        @Override
        public String load() {
            return saved;
        }

        @Override
        public void save(String key) {
            saved = key;
        }
    }

    @Before
    public void setUp() {
        PanelState.resetForTest();
    }

    @After
    public void tearDown() {
        PanelState.resetForTest();
    }

    @Test
    public void setUpdatesCurrentAndFiresListener() {
        Recorder r = new Recorder();
        PanelState.setListener(r);

        PanelState.set("{\"a\":1}");

        assertEquals("{\"a\":1}", PanelState.get());
        assertEquals("{\"a\":1}", r.last);
        assertEquals(1, r.calls);

        PanelState.setListener(null);
    }

    @Test
    public void getReturnsLastSetValueAcrossMultipleSets() {
        PanelState.set("first");
        assertEquals("first", PanelState.get());

        PanelState.set("second");
        assertEquals("second", PanelState.get());

        PanelState.set("third");
        assertEquals("third", PanelState.get());
    }

    @Test
    public void setWithNoListenerDoesNotThrow() {
        PanelState.setListener(null);
        PanelState.set("no listener here"); // must not throw
        assertEquals("no listener here", PanelState.get());
    }

    @Test
    public void nullPayloadPropagatesAsIs() {
        Recorder r = new Recorder();
        PanelState.setListener(r);

        PanelState.set("something");
        assertEquals("something", PanelState.get());

        // PanelState.set has no null-guard (unlike GateState.setState): a null
        // payload must pass straight through to both get() and the listener,
        // not be normalized to "" or silently dropped.
        PanelState.set(null);

        assertNull(PanelState.get());
        assertNull(r.last);
        assertEquals(2, r.calls);

        PanelState.setListener(null);
    }

    @Test
    public void ferryCardWithRefreshingImageAndWaitTimeStaysDismissed() {
        String first = "<h1>Balsa em São Sebastião</h1>"
                + "<p><span class='big'>30</span> min de espera</p>"
                + "<p><span class='dot on'></span>Embarque ativo</p>"
                + "<img src='https://ha.example/local/balsa.jpg?t=1765043520'>"
                + "<small>Atualizado 15:42</small>";
        String refreshed = "<h1>Balsa em São Sebastião</h1>"
                + "<p><span class='big'>45</span> min de espera</p>"
                + "<p><span class='dot off'></span>Fila longa</p>"
                + "<img src='https://ha.example/local/balsa.jpg?t=1765043580'>"
                + "<small>Atualizado 15:43</small>";

        PanelState.set(first);
        assertFalse(PanelState.isDismissed(first));

        PanelState.dismiss(first);
        assertTrue(PanelState.isDismissed(first));

        PanelState.set(refreshed);
        assertTrue("live refresh of the same ferry panel must stay dismissed",
                PanelState.isDismissed(refreshed));
    }

    @Test
    public void headinglessCameraCardStaysDismissedAcrossTokenAndTimestampRefreshes() {
        String first = "<img src=\"https://ha.example/api/camera_proxy/camera.balsa_ilhabela?token=aaa111&t=1001\">";
        String second = "<img src=\"https://ha.example/api/camera_proxy/camera.balsa_ilhabela?token=bbb222&t=1002\">";
        String otherCamera = "<img src=\"https://ha.example/api/camera_proxy/camera.portao?token=ccc333&t=1003\">";

        PanelState.set(first);
        PanelState.dismiss(first);

        PanelState.set(second);
        assertTrue(PanelState.isDismissed(second));

        PanelState.set(otherCamera);
        assertFalse("a different camera URL must appear", PanelState.isDismissed(otherCamera));
    }

    @Test
    public void headinglessTimestampedSnapshotFilenameStaysDismissed() {
        String first = "<p>Fila: 30 min</p><img src='https://ha.example:8123/local/balsa_20261206_154200.jpg'>";
        String second = "<p>Embarque lento</p><img src='https://ha.example:8123/local/balsa_20261206_154300.jpg'>";

        PanelState.set(first);
        PanelState.dismiss(first);

        PanelState.set(second);
        assertTrue(PanelState.isDismissed(second));
    }

    @Test
    public void base64CameraSnapshotStaysDismissedAndHandlesLargePayloads() {
        StringBuilder bigA = new StringBuilder(200_000);
        StringBuilder bigB = new StringBuilder(200_000);
        for (int i = 0; i < 200_000; i++) {
            bigA.append('A');
            bigB.append('B');
        }
        String first = "<img src=\"data:image/jpeg;base64," + bigA + "\"><small>15:42</small>";
        String second = "<img src=\"data:image/jpeg;base64," + bigB + "\"><small>15:43</small>";

        PanelState.set(first);
        PanelState.dismiss(first);

        PanelState.set(second);
        assertTrue(PanelState.isDismissed(second));
    }

    @Test
    public void differentPanelClearsDismissalAndAllowsOriginalPanelLater() {
        String ferry = "<h1>Balsa Ilhabela</h1><img src='https://ha.example/local/balsa.jpg?t=1'>";
        String parking = "<h1>Office Parking</h1><p><span class='big'>12</span> spots free</p>";

        PanelState.set(ferry);
        PanelState.dismiss(ferry);
        assertTrue(PanelState.isDismissed(ferry));

        PanelState.set(parking);
        assertFalse(PanelState.isDismissed(parking));
        assertEquals("", PanelState.dismissedKey());

        PanelState.set(ferry);
        assertFalse("ferry card should reappear after another panel replaced it",
                PanelState.isDismissed(ferry));
    }

    @Test
    public void emptyPayloadClearsDismissalEvenWithNoUiListener() {
        MemoryStore store = new MemoryStore();
        PanelState.initStore(store);

        String ferry = "<h1>Balsa Ilhabela</h1><img src='https://ha.example/local/balsa.jpg?t=1'>";
        PanelState.set(ferry);
        PanelState.dismiss(ferry);
        assertFalse(store.saved.isEmpty());

        // ComfortActivity is paused (no listener), HA clears the topic.
        PanelState.setListener(null);
        PanelState.set("");
        assertEquals("", store.saved);
        assertEquals("", PanelState.dismissedKey());

        // Next trip: HA pushes the ferry panel again.
        PanelState.set(ferry);
        assertFalse(PanelState.isDismissed(ferry));
    }

    @Test
    public void emptyJsonObjectClearsDismissal() {
        String ferry = "<h1>Balsa Ilhabela</h1>";
        PanelState.set(ferry);
        PanelState.dismiss(ferry);
        assertTrue(PanelState.isDismissed(ferry));

        PanelState.set("{}");
        assertEquals("", PanelState.dismissedKey());

        PanelState.set(ferry);
        assertFalse(PanelState.isDismissed(ferry));
    }

    @Test
    public void nullPayloadBeforeConnectPreservesPersistedDismissal() {
        MemoryStore store = new MemoryStore();
        String ferry1 = "<h1>Balsa Ilhabela</h1><img src='https://ha.example/local/balsa.jpg?t=1'>";
        String ferry2 = "<h1>Balsa Ilhabela</h1><img src='https://ha.example/local/balsa.jpg?t=2'>";

        PanelState.initStore(store);
        PanelState.set(ferry1);
        PanelState.dismiss(ferry1);
        String persisted = store.saved;
        assertFalse(persisted.isEmpty());

        // Simulate process restart: state resets, then initStore reloads from Prefs.
        PanelState.resetForTest();
        PanelState.initStore(store);

        // Before MQTT connects, PanelState.get() is null and set(null) must not clear dismissal.
        assertNull(PanelState.get());
        PanelState.set(null);
        assertEquals(persisted, store.saved);

        // Broker reconnects and replays the retained/refreshed ferry card.
        PanelState.set(ferry2);
        assertTrue(PanelState.isDismissed(ferry2));
    }

    @Test
    public void explicitPanelIdOverridesHeadingAndContent() {
        String v1 = "<div data-panel-id=\"ilhabela-ferry\"><h1>Balsa · Livre</h1></div>";
        String v2 = "<div data-panel-id=\"ilhabela-ferry\"><h1>Balsa · Fila parada</h1></div>";
        String newRun = "<!-- panel-id: ilhabela-ferry-2 --><h1>Balsa · Livre</h1>";

        PanelState.set(v1);
        PanelState.dismiss(v1);

        PanelState.set(v2);
        assertTrue(PanelState.isDismissed(v2));

        PanelState.set(newRun);
        assertFalse(PanelState.isDismissed(newRun));
    }

    @Test
    public void numericOnlyHeadingFallsBackToBodySoUnrelatedCountersDoNotCollide() {
        String spots = "<h1>12</h1><p>spots free</p>";
        String wait = "<h1>30</h1><p>min de espera</p>";

        PanelState.set(spots);
        PanelState.dismiss(spots);

        PanelState.set(wait);
        assertFalse(PanelState.isDismissed(wait));
    }

    @Test
    public void dismissNotifiesMqttSenderWithCleanPayload() {
        List<String> sent = new ArrayList<>();
        PanelState.DismissSender sender = sent::add;
        PanelState.setDismissSender(sender);

        PanelState.dismiss("<div data-panel-id='Ilhabela_Ferry'><h1>Balsa</h1></div>");
        PanelState.dismiss("<h1>Balsa em São Sebastião</h1><p>30 min</p>");

        assertEquals(2, sent.size());
        assertEquals("ilhabela_ferry", sent.get(0));
        assertEquals("balsa em são sebastião", sent.get(1));

        PanelState.clearDismissSender(sender);
        PanelState.dismiss("<h1>Outro</h1>");
        assertEquals(2, sent.size());
    }
}
