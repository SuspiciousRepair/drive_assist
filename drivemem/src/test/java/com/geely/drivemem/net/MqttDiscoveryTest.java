package com.geely.drivemem.net;

import com.geely.drivemem.car.Telemetry;
import com.geely.drivemem.state.HaAction;

import org.json.JSONObject;
import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** Unit tests for Home Assistant MQTT discovery payload generation. */
public class MqttDiscoveryTest {
    private static final String DEV_ID = "drivemem_test";
    private static final String BASE = "drivemem/test";

    @Test public void publishAllProducesValidJsonForEveryNonEmptyTopic() throws Exception {
        Map<String, String> published = new LinkedHashMap<>();
        String devJson = MqttDiscovery.deviceJson(DEV_ID, "Geely EX2 (test)");
        MqttDiscovery.publishAll(DEV_ID, BASE, devJson, true, published::put);

        // Every Telemetry.FIELD gets an entity under homeassistant/(binary_)?sensor/
        for (Telemetry.Field f : Telemetry.FIELDS) {
            String comp = ("ac_on".equals(f.key) || "charging".equals(f.key))
                ? "binary_sensor" : "sensor";
            String topic = "homeassistant/" + comp + "/" + DEV_ID + "/" + f.key + "/config";
            assertTrue("missing topic " + topic, published.containsKey(topic));
        }

        // Old park entities are explicitly cleared with empty retained payloads
        assertEquals("", published.get("homeassistant/binary_sensor/" + DEV_ID + "/park_mode/config"));
        assertEquals("", published.get("homeassistant/sensor/" + DEV_ID + "/park_timer/config"));

        // HA button automation triggers: 3 triggers per slot
        for (int n = 1; n <= HaAction.SLOTS; n++) {
            assertNotNull(published.get("homeassistant/device_automation/" + DEV_ID + "/ha" + n + "_press/config"));
            assertNotNull(published.get("homeassistant/device_automation/" + DEV_ID + "/ha" + n + "_up/config"));
            assertNotNull(published.get("homeassistant/device_automation/" + DEV_ID + "/ha" + n + "_down/config"));
        }

        // Every non-empty payload must parse as valid JSON and embed our device id
        int jsonCount = 0;
        for (Map.Entry<String, String> e : published.entrySet()) {
            if (e.getValue().isEmpty()) continue;
            JSONObject obj = new JSONObject(e.getValue());
            JSONObject dev = obj.getJSONObject("dev");
            assertEquals(DEV_ID, dev.getJSONArray("ids").getString(0));
            assertEquals("Geely", dev.getString("mf"));
            jsonCount++;
        }
        assertTrue("expected discovery entities", jsonCount >= Telemetry.FIELDS.length + 25);

        // Ambient light config published when vehicle supports it
        String lightPayload = published.get("homeassistant/light/" + DEV_ID + "/ambient/config");
        assertNotNull(lightPayload);
        assertFalse(lightPayload.isEmpty());
        JSONObject light = new JSONObject(lightPayload);
        assertEquals(BASE + "/light/set", light.getString("cmd_t"));
        assertEquals(BASE + "/light/state", light.getString("stat_t"));
    }

    @Test public void publishAllClearsAmbientLightWhenCarLacksIt() {
        Map<String, String> published = new LinkedHashMap<>();
        String devJson = MqttDiscovery.deviceJson(DEV_ID, "Geely EX2");
        MqttDiscovery.publishAll(DEV_ID, BASE, devJson, false, published::put);

        assertEquals("", published.get("homeassistant/light/" + DEV_ID + "/ambient/config"));
    }

    @Test public void versionSensorOmitsAvailabilityTopicSoItReadsWhileAsleep() throws Exception {
        Map<String, String> published = new LinkedHashMap<>();
        String devJson = MqttDiscovery.deviceJson(DEV_ID, "Geely EX2");
        MqttDiscovery.publishAll(DEV_ID, BASE, devJson, true, published::put);

        JSONObject ver = new JSONObject(published.get("homeassistant/sensor/" + DEV_ID + "/version/config"));
        assertFalse(ver.has("avty_t"));
        assertEquals(BASE + "/version", ver.getString("stat_t"));
    }

    @Test public void publishTrackerTargetsGpsAttributesTopic() throws Exception {
        Map<String, String> published = new LinkedHashMap<>();
        MqttDiscovery.publishTracker(DEV_ID, BASE, MqttDiscovery.deviceJson(DEV_ID, "Geely EX2"), published::put);

        assertEquals(1, published.size());
        JSONObject tracker = new JSONObject(published.get("homeassistant/device_tracker/" + DEV_ID + "/loc/config"));
        assertEquals(BASE + "/tracker/attributes", tracker.getString("json_attr_t"));
        assertEquals("gps", tracker.getString("source_type"));
    }
}
