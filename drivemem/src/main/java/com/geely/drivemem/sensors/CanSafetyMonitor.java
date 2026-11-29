package com.geely.drivemem.sensors;

import android.util.Log;

import com.geely.drivemem.car.CarAccess;
import com.geely.drivemem.car.CarActor;

/** Passive watcher for CAN emergency/safety signals from roadcast:
 * - ESC_HAZActive (0x125): ESC emergency-stop automatic hazard trigger
 * - FRS_AEB_Status / FRS_AEB_WarningType (0x1A2): Front Radar AEB/FCW
 * - ACU_CrashOutputSts (0x380): Airbag ECU crash output
 *
 * Logs value transitions so EX2 baseline & enum semantics are verified on real
 * drives without false-triggering. ESC_HAZActive is also published to the hub
 * ({@link CanHub#ESC_HAZ}) and can trigger emergency-brake capture only when
 * double-gated with speed >= 15 km/h and brake pedal pressed. */
final class CanSafetyMonitor {
    static final String ESC_HAZ = "ESC_HAZActive";
    static final String AEB_STATUS = "FRS_AEB_Status";
    static final String AEB_WARN = "FRS_AEB_WarningType";
    static final String ACU_CRASH = "ACU_CrashOutputSts";
    static final String[] SIGNALS = {ESC_HAZ, AEB_STATUS, AEB_WARN, ACU_CRASH};

    private Long lastHaz, lastAebStatus, lastAebWarn, lastCrash;
    private long lastHazTriggerMs;
    private static final long HAZ_COOLDOWN_MS = 10_000L;

    synchronized CarActor.Reading onSignal(String name, long raw, boolean valid) {
        if (!valid) return null;
        if (ESC_HAZ.equals(name)) {
            if (lastHaz == null || lastHaz != raw) {
                Log.i(CarAccess.TAG, "can safety: ESC_HAZActive=" + raw);
                lastHaz = raw;
            }
            return CarActor.Reading.ok(raw != 0 ? 1 : 0);
        }
        if (AEB_STATUS.equals(name)) {
            if (lastAebStatus == null || lastAebStatus != raw) {
                Log.i(CarAccess.TAG, "can safety: FRS_AEB_Status=" + raw);
                lastAebStatus = raw;
            }
            return null;
        }
        if (AEB_WARN.equals(name)) {
            if (lastAebWarn == null || lastAebWarn != raw) {
                Log.i(CarAccess.TAG, "can safety: FRS_AEB_WarningType=" + raw);
                lastAebWarn = raw;
            }
            return null;
        }
        if (ACU_CRASH.equals(name)) {
            if (lastCrash == null || lastCrash != raw) {
                Log.i(CarAccess.TAG, "can safety: ACU_CrashOutputSts=" + raw);
                lastCrash = raw;
            }
            return null;
        }
        return null;
    }

    /** True when ESC_HAZActive transitions to active while moving >= 15 km/h
     * with the brake pedal pressed, respecting cooldown. Pure. */
    synchronized boolean shouldTriggerEscHaz(long raw, Float speedKmh, Integer brake, long nowMs) {
        if (raw == 0) return false;
        if (speedKmh == null || !Float.isFinite(speedKmh) || speedKmh < ImuHub.EMERG_BRAKE_MIN_SPEED_KMH) return false;
        if (brake == null || brake != 1) return false;
        if (nowMs - lastHazTriggerMs < HAZ_COOLDOWN_MS) return false;
        lastHazTriggerMs = nowMs;
        return true;
    }

    synchronized void reset() {
        lastHaz = null;
        lastAebStatus = null;
        lastAebWarn = null;
        lastCrash = null;
    }
}
