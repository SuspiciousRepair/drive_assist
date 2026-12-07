package com.geely.drivemem.net;

import org.junit.Test;

import java.util.Locale;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Unit tests for {@link MqttTls} URI classification helpers. */
public class MqttTlsTest {
    @Test public void detectsTlsSchemesCaseInsensitively() {
        assertTrue(MqttTls.isTls("ssl://broker.example:8883"));
        assertTrue(MqttTls.isTls("tls://broker.example:8883"));
        assertTrue(MqttTls.isTls("wss://broker.example/mqtt"));
        assertTrue(MqttTls.isTls("  SSL://broker.example:8883 "));
        assertTrue(MqttTls.isTls("TLS://broker.example:8883"));
    }

    @Test public void rejectsPlainSchemesAndNull() {
        assertFalse(MqttTls.isTls((String) null));
        assertFalse(MqttTls.isTls(""));
        assertFalse(MqttTls.isTls("tcp://broker.local:1883"));
        assertFalse(MqttTls.isTls("ws://broker.local:9001"));
        assertFalse(MqttTls.isTls("http://example.com"));
    }

    @Test public void arrayCheckMatchesAnyTlsEntry() {
        assertFalse(MqttTls.isTls((String[]) null));
        assertFalse(MqttTls.isTls(new String[0]));
        assertFalse(MqttTls.isTls(new String[]{"tcp://broker.local:1883", "ws://broker.local:9001"}));
        assertTrue(MqttTls.isTls(new String[]{"tcp://broker.local:1883", "ssl://remote.example:8883"}));
    }

    @Test public void turkishLocaleDoesNotBreakSchemeMatching() {
        Locale prev = Locale.getDefault();
        try {
            Locale.setDefault(new Locale("tr", "TR"));
            assertTrue(MqttTls.isTls("TLS://broker.example:8883"));
            assertTrue(MqttTls.isTls("WSS://broker.example:443"));
        } finally {
            Locale.setDefault(prev);
        }
    }
}
