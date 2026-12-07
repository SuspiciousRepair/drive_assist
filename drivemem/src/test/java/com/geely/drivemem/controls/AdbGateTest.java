package com.geely.drivemem.controls;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** Security default tests for {@link AdbGate}. */
public class AdbGateTest {
    @Test public void trustedWifiAndHomeGatewayDefaultToOptInEmpty() {
        assertEquals("Trusted Wi-Fi SSID must be opt-in empty by default",
            "", AdbGate.DEFAULT_TRUSTED_SSID);
        assertEquals("Home gateway IP must be opt-in empty by default",
            "", AdbGate.DEFAULT_HOME_GW);
    }
}
