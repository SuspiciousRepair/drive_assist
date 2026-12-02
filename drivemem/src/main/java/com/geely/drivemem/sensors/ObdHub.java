package com.geely.drivemem.sensors;

import com.geely.drivemem.car.CarActor;

/** Puts the OBD2 dongle's values into the hub, like CanHub does for CAN
 * (CLAUDE.md rule 7). Same rules: a 2 s in-memory read per key, quantized,
 * and only while the OBD2 switch is on.
 *
 * The dongle answers about every 2 s, but a full poll cycle can take longer
 * on a slow Bluetooth link, so a value counts as current for
 * {@link #FRESH_MS}; after that its key becomes NOT_AVAILABLE.
 *
 * EnergyIntegrator still gets every reading straight from Obd2Reader's
 * listener: it integrates each sample, and the hub delivers changes only. */
public final class ObdHub {
    public static final String CONNECTED = "obd.connected";     // 1/0
    public static final String SOC = "obd.soc";                 // %, 0.1 steps
    public static final String PACK_V = "obd.pack_v";           // V, 0.1 steps
    public static final String PACK_A = "obd.pack_a";           // A, 0.1 steps; + = discharge
    public static final String POWER_KW = "obd.power_kw";       // kW, 0.01 steps; + = discharge
    public static final String BATT_TEMP_C = "obd.batt_temp_c"; // C, 1 step
    public static final String SOH = "obd.soh";                 // %, 0.1 steps; read every 10 min
    // Battery details, read in turn (one per poll round), valid while connected.
    public static final String SOC_REAL = "obd.soc_real";                 // %, 0.1 steps; the BMS's own SoC
    public static final String CHARGE_LIMIT_KW = "obd.charge_limit_kw";   // kW the BMS allows in
    public static final String DISCHARGE_LIMIT_KW = "obd.discharge_limit_kw"; // kW the BMS allows out
    public static final String CELL_V_MAX = "obd.cell_v_max";             // V, 0.001 steps
    public static final String CELL_V_MIN = "obd.cell_v_min";             // V, 0.001 steps
    public static final String CELL_V_MAX_NO = "obd.cell_v_max_no";       // cell number, 1..120
    public static final String CELL_V_MIN_NO = "obd.cell_v_min_no";       // cell number, 1..120
    public static final String CELL_TEMP_MAX_C = "obd.cell_temp_max_c";   // C
    public static final String CELL_TEMP_MIN_C = "obd.cell_temp_min_c";   // C
    public static final String SOCKET_TEMP_C = "obd.socket_temp_c";       // C, charge socket
    public static final String AH_CHARGED = "obd.ah_charged";             // Ah, battery lifetime
    public static final String AH_DISCHARGED = "obd.ah_discharged";       // Ah, battery lifetime
    public static final String[] KEYS = {CONNECTED, SOC, PACK_V, PACK_A, POWER_KW, BATT_TEMP_C, SOH,
        SOC_REAL, CHARGE_LIMIT_KW, DISCHARGE_LIMIT_KW, CELL_V_MAX, CELL_V_MIN, CELL_V_MAX_NO,
        CELL_V_MIN_NO, CELL_TEMP_MAX_C, CELL_TEMP_MIN_C, SOCKET_TEMP_C, AH_CHARGED, AH_DISCHARGED};

    public static final long FRESH_MS = 15_000;

    public interface Source {
        boolean connected();
        Float soc();
        Float packV();
        Float packA();
        Float powerKw();
        Float battTempC();
        /** State of health, %; null when not read. Valid while connected
         * (it is read every 10 min, so FRESH_MS does not apply). */
        default Float soh() { return null; }
        /** A battery detail by its hub key; null when not read. Valid while connected. */
        default Float slow(String key) { return null; }
    }

    static final Source READER = new Source() {
        @Override public boolean connected() { return Obd2Reader.isConnected(); }
        @Override public Float soc() { return Obd2Reader.freshSoc(FRESH_MS); }
        @Override public Float packV() { return Obd2Reader.freshVoltage(FRESH_MS); }
        @Override public Float packA() { return Obd2Reader.freshCurrent(FRESH_MS); }
        @Override public Float powerKw() { return Obd2Reader.freshPowerKw(FRESH_MS); }
        @Override public Float battTempC() { return Obd2Reader.freshBattTempC(FRESH_MS); }
        @Override public Float soh() { return Obd2Reader.connectedSoh(); }
        @Override public Float slow(String key) { return Obd2Reader.connectedSlow(key); }
    };

    private ObdHub() {}

    public static void register(CarActor a) { register(a, READER); }

    public static void register(CarActor a, Source s) {
        if (a == null) return;
        a.registerPoll(CONNECTED, CanHub.POLL_MS, c -> CarActor.Reading.ok(s.connected() ? 1 : 0));
        a.registerPoll(SOC, CanHub.POLL_MS, c -> CanHub.reading(CanHub.quantize(s.soc(), 0.1)));
        a.registerPoll(PACK_V, CanHub.POLL_MS, c -> CanHub.reading(CanHub.quantize(s.packV(), 0.1)));
        a.registerPoll(PACK_A, CanHub.POLL_MS, c -> CanHub.reading(CanHub.quantize(s.packA(), 0.1)));
        a.registerPoll(POWER_KW, CanHub.POLL_MS, c -> CanHub.reading(CanHub.quantize(s.powerKw(), 0.01)));
        a.registerPoll(BATT_TEMP_C, CanHub.POLL_MS, c -> CanHub.reading(CanHub.quantize(s.battTempC(), 1)));
        a.registerPoll(SOH, CanHub.POLL_MS, c -> CanHub.reading(CanHub.quantize(s.soh(), 0.1)));
        for (Obd2Reader.Slow d : Obd2Reader.SLOW) {
            final String key = d.key;
            final double step = d.scale;
            a.registerPoll(key, CanHub.POLL_MS, c -> CanHub.reading(CanHub.quantize(s.slow(key), step)));
        }
    }

    public static void unregister(CarActor a) {
        if (a == null) return;
        for (String k : KEYS) {
            a.unregisterPoll(k);
            a.injectReading(k, CarActor.Reading.NOT_AVAILABLE);
        }
    }

    public static boolean connected(CarActor a) {
        if (a == null) return false;
        CarActor.Reading r = a.get(CONNECTED);
        return r.status == CarActor.Reading.Status.OK && r.value instanceof Number && ((Number) r.value).intValue() == 1;
    }

    public static Float get(String key) { return CanHub.get(key); }
}
