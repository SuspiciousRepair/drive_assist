package com.geely.drivemem.net;

import com.geely.drivemem.car.CarAccess;
import com.geely.drivemem.car.Telemetry;
import com.geely.drivemem.state.HaAction;

/**
 * Builds and publishes Home Assistant MQTT discovery payloads for Drive Assist.
 * Pure payload generation separated from broker I/O in {@link MqttReporter}.
 */
public final class MqttDiscovery {

    /** Sink receiving retained discovery config messages as (topic, jsonPayload). */
    public interface Publisher {
        void publish(String topic, String payload);
    }

    private MqttDiscovery() {}

    /** Builds the shared Home Assistant {@code "dev": {...}} JSON fragment. */
    public static String deviceJson(String devId, String deviceName) {
        return "\"dev\":{\"ids\":[\"" + devId + "\"],\"name\":\"" + deviceName
            + "\",\"mf\":\"Geely\",\"mdl\":\"IHU629G\"}";
    }

    /** Publishes every Home Assistant discovery entity for the vehicle. */
    public static void publishAll(String devId, String baseTopic, String deviceJson,
                                  boolean hasAmbientLight, Publisher pub) {
        String stateTopic = baseTopic + "/state";
        String availTopic = baseTopic + "/available";

        publishTelemetryFields(devId, stateTopic, availTopic, deviceJson, pub);
        publishChargeNumber(devId, baseTopic, availTopic, deviceJson, pub);
        publishChargeSwitch(devId, baseTopic, availTopic, deviceJson, pub);
        publishPlug(devId, stateTopic, availTopic, deviceJson, pub);
        publishTires(devId, stateTopic, availTopic, deviceJson, pub);
        publishFrontDefrost(devId, stateTopic, availTopic, deviceJson, pub);
        publishLight(devId, baseTopic, availTopic, deviceJson, hasAmbientLight, pub);
        publishPark(devId, baseTopic, availTopic, deviceJson, pub);
        publishControlsAndUpdate(devId, baseTopic, availTopic, deviceJson, pub);
        publishTracker(devId, baseTopic, deviceJson, pub);
        publishEnergy(devId, stateTopic, availTopic, deviceJson, pub);
    }

    public static void publishTracker(String devId, String baseTopic, String deviceJson, Publisher pub) {
        String cfg = "{"
            + "\"name\":\"Localização\",\"uniq_id\":\"" + devId + "_tracker\","
            + "\"json_attr_t\":\"" + baseTopic + "/tracker/attributes\","
            + "\"source_type\":\"gps\","
            + deviceJson
            + "}";
        pub.publish("homeassistant/device_tracker/" + devId + "/loc/config", cfg);
    }

    private static void publishTelemetryFields(String devId, String stateTopic, String availTopic,
                                               String deviceJson, Publisher pub) {
        for (Telemetry.Field f : Telemetry.FIELDS) {
            String comp = ("ac_on".equals(f.key) || "charging".equals(f.key))
                ? "binary_sensor" : "sensor";
            String topic = "homeassistant/" + comp + "/" + devId + "/" + f.key + "/config";
            StringBuilder j = new StringBuilder("{");
            j.append("\"name\":\"").append(f.name).append("\",");
            j.append("\"uniq_id\":\"").append(devId).append("_").append(f.key).append("\",");
            j.append("\"stat_t\":\"").append(stateTopic).append("\",");
            j.append("\"avty_t\":\"").append(availTopic).append("\",");
            j.append("\"val_tpl\":\"{{ value_json.").append(f.key).append(" }}\",");
            if (f.unit != null) j.append("\"unit_of_meas\":\"").append(f.unit).append("\",");
            if (f.devClass != null) j.append("\"dev_cla\":\"").append(f.devClass).append("\",");
            if ("binary_sensor".equals(comp)) j.append("\"pl_on\":\"1\",\"pl_off\":\"0\",");
            j.append(deviceJson);
            j.append("}");
            pub.publish(topic, j.toString());
        }
    }

    private static void publishFrontDefrost(String devId, String stateTopic, String availTopic,
                                            String deviceJson, Publisher pub) {
        String j = "{"
            + "\"name\":\"Desembaçador dianteiro\","
            + "\"uniq_id\":\"" + devId + "_front_defrost\","
            + "\"stat_t\":\"" + stateTopic + "\","
            + "\"avty_t\":\"" + availTopic + "\","
            + "\"val_tpl\":\"{{ value_json.front_defrost }}\","
            + "\"pl_on\":\"1\",\"pl_off\":\"0\",\"ic\":\"mdi:car-defrost-front\","
            + deviceJson
            + "}";
        pub.publish("homeassistant/binary_sensor/" + devId + "/front_defrost/config", j);
    }

    private static void publishTires(String devId, String stateTopic, String availTopic,
                                     String deviceJson, Publisher pub) {
        String[][] entries = {
            {"tire_warn", "Pneu baixo"},
            {"tire_warn_fl", "Pneu baixo: dianteiro esquerdo"},
            {"tire_warn_fr", "Pneu baixo: dianteiro direito"},
            {"tire_warn_rl", "Pneu baixo: traseiro esquerdo"},
            {"tire_warn_rr", "Pneu baixo: traseiro direito"},
        };
        for (String[] x : entries) {
            String j = "{"
                + "\"name\":\"" + x[1] + "\","
                + "\"uniq_id\":\"" + devId + "_" + x[0] + "\","
                + "\"stat_t\":\"" + stateTopic + "\","
                + "\"avty_t\":\"" + availTopic + "\","
                + "\"val_tpl\":\"{{ value_json." + x[0] + " }}\","
                + "\"pl_on\":\"1\",\"pl_off\":\"0\",\"dev_cla\":\"problem\","
                + "\"ic\":\"mdi:car-tire-alert\","
                + deviceJson
                + "}";
            pub.publish("homeassistant/binary_sensor/" + devId + "/" + x[0] + "/config", j);
        }
    }

    private static void publishEnergy(String devId, String stateTopic, String availTopic,
                                      String deviceJson, Publisher pub) {
        publishEnergySensor(devId, stateTopic, availTopic, "energy_spent_kwh", "Energia Gasta", deviceJson, pub);
        publishEnergySensor(devId, stateTopic, availTopic, "energy_regen_kwh", "Energia Recuperada", deviceJson, pub);
        publishEnergySensor(devId, stateTopic, availTopic, "energy_net_kwh", "Energia Líquida", deviceJson, pub);
    }

    private static void publishEnergySensor(String devId, String stateTopic, String availTopic,
                                            String key, String name, String deviceJson, Publisher pub) {
        String cfg = "{"
            + "\"name\":\"" + name + "\","
            + "\"uniq_id\":\"" + devId + "_" + key + "\","
            + "\"stat_t\":\"" + stateTopic + "\","
            + "\"avty_t\":\"" + availTopic + "\","
            + "\"val_tpl\":\"{{ value_json." + key + " }}\","
            + "\"json_attr_t\":\"" + stateTopic + "\","
            + "\"unit_of_meas\":\"kWh\",\"dev_cla\":\"energy\"," + deviceJson
            + "}";
        pub.publish("homeassistant/sensor/" + devId + "/" + key + "/config", cfg);
    }

    private static void publishPark(String devId, String baseTopic, String availTopic,
                                    String deviceJson, Publisher pub) {
        // Removes the old entities (they were a read-only binary_sensor + sensor).
        pub.publish("homeassistant/binary_sensor/" + devId + "/park_mode/config", "");
        pub.publish("homeassistant/sensor/" + devId + "/park_timer/config", "");

        String sw = "{"
            + "\"name\":\"Modo Estacionamento\","
            + "\"uniq_id\":\"" + devId + "_park_sw\","
            + "\"cmd_t\":\"" + baseTopic + "/park/set\","
            + "\"stat_t\":\"" + baseTopic + "/park/state\","
            + "\"avty_t\":\"" + availTopic + "\","
            + "\"ic\":\"mdi:car-clock\"," + deviceJson
            + "}";
        pub.publish("homeassistant/switch/" + devId + "/park/config", sw);
        String sel = "{"
            + "\"name\":\"Timer estacionamento\","
            + "\"uniq_id\":\"" + devId + "_park_timer_sel\","
            + "\"cmd_t\":\"" + baseTopic + "/park_timer/set\","
            + "\"stat_t\":\"" + baseTopic + "/park_timer/state\","
            + "\"avty_t\":\"" + availTopic + "\","
            + "\"options\":[\"30 min\",\"1 h\",\"2 h\",\"3 h\",\"4 h\",\"5 h\",\"Ilimitado\"],"
            + "\"ic\":\"mdi:timer-outline\"," + deviceJson
            + "}";
        pub.publish("homeassistant/select/" + devId + "/park_timer/config", sel);
    }

    private static void publishControlsAndUpdate(String devId, String baseTopic, String availTopic,
                                                 String deviceJson, Publisher pub) {
        String btn = "{"
            + "\"name\":\"Atualizar Drive Assist\","
            + "\"uniq_id\":\"" + devId + "_update\","
            + "\"cmd_t\":\"" + baseTopic + "/update/set\","
            + "\"payload_press\":\"go\","
            + "\"avty_t\":\"" + availTopic + "\","
            + "\"ic\":\"mdi:download\"," + deviceJson
            + "}";
        pub.publish("homeassistant/button/" + devId + "/update/config", btn);
        String sen = "{"
            + "\"name\":\"Atualização Drive Assist\","
            + "\"uniq_id\":\"" + devId + "_update_state\","
            + "\"stat_t\":\"" + baseTopic + "/update/state\","
            + "\"avty_t\":\"" + availTopic + "\","
            + "\"ic\":\"mdi:sync\"," + deviceJson
            + "}";
        pub.publish("homeassistant/sensor/" + devId + "/update_state/config", sen);
        // No avty_t on purpose: readable while the car is asleep.
        String ver = "{"
            + "\"name\":\"Versão Drive Assist\","
            + "\"uniq_id\":\"" + devId + "_version\","
            + "\"stat_t\":\"" + baseTopic + "/version\","
            + "\"val_tpl\":\"{{ value_json.name }}\","
            + "\"json_attr_t\":\"" + baseTopic + "/version\","
            + "\"ic\":\"mdi:tag-outline\"," + deviceJson
            + "}";
        pub.publish("homeassistant/sensor/" + devId + "/version/config", ver);

        String adb = "{"
            + "\"name\":\"adb\","
            + "\"uniq_id\":\"" + devId + "_adb\","
            + "\"cmd_t\":\"" + baseTopic + "/adb/set\","
            + "\"stat_t\":\"" + baseTopic + "/adb/state\","
            + "\"pl_on\":\"on\",\"pl_off\":\"off\","
            + "\"stat_on\":\"ON\",\"stat_off\":\"OFF\","
            + "\"avty_t\":\"" + availTopic + "\","
            + "\"ic\":\"mdi:usb-flash-drive\"," + deviceJson
            + "}";
        pub.publish("homeassistant/switch/" + devId + "/adb/config", adb);

        for (String[] b : new String[][]{
                {"cool", "Mais frio",   "mdi:snowflake"},
                {"warm", "Mais quente", "mdi:fire"}}) {
            String j = "{"
                + "\"name\":\"" + b[1] + "\","
                + "\"uniq_id\":\"" + devId + "_act_" + b[0] + "\","
                + "\"cmd_t\":\"" + baseTopic + "/action/set\","
                + "\"payload_press\":\"" + b[0] + "\","
                + "\"avty_t\":\"" + availTopic + "\","
                + "\"ic\":\"" + b[2] + "\"," + deviceJson
                + "}";
            pub.publish("homeassistant/button/" + devId + "/act_" + b[0] + "/config", j);
        }
        for (int n = 1; n <= HaAction.SLOTS; n++) {
            for (String[] t : new String[][]{
                    {"press", "button_short_press", String.valueOf(n)},
                    {"up",    "swipe up or right",  n + "_up"},
                    {"down",  "swipe down or left", n + "_down"}}) {
                String j = "{"
                    + "\"atype\":\"trigger\","
                    + "\"t\":\"" + baseTopic + "/ha_action\","
                    + "\"type\":\"" + t[1] + "\","
                    + "\"stype\":\"button_" + n + "\","
                    + "\"pl\":\"" + t[2] + "\"," + deviceJson
                    + "}";
                pub.publish("homeassistant/device_automation/" + devId + "/ha" + n + "_" + t[0] + "/config", j);
            }
        }
        String cmf = "{"
            + "\"name\":\"Conforto\","
            + "\"uniq_id\":\"" + devId + "_comfort\","
            + "\"stat_t\":\"" + baseTopic + "/comfort/state\","
            + "\"val_tpl\":\"{{ value_json.status }}\","
            + "\"json_attr_t\":\"" + baseTopic + "/comfort/state\","
            + "\"ic\":\"mdi:thermostat\"," + deviceJson
            + "}";
        pub.publish("homeassistant/sensor/" + devId + "/comfort/config", cmf);
    }

    private static void publishChargeNumber(String devId, String baseTopic, String availTopic,
                                            String deviceJson, Publisher pub) {
        String j = "{"
            + "\"name\":\"Limite de corrente de carga\","
            + "\"uniq_id\":\"" + devId + "_charge_limit\","
            + "\"cmd_t\":\"" + baseTopic + "/charge_limit/set\","
            + "\"stat_t\":\"" + baseTopic + "/charge_limit/state\","
            + "\"avty_t\":\"" + availTopic + "\","
            + "\"min\":" + CarAccess.CHARGE_MIN_A + ",\"max\":" + CarAccess.CHARGE_MAX_A + ","
            + "\"step\":1,\"unit_of_meas\":\"A\",\"mode\":\"slider\","
            + deviceJson
            + "}";
        pub.publish("homeassistant/number/" + devId + "/charge_limit/config", j);
    }

    private static void publishChargeSwitch(String devId, String baseTopic, String availTopic,
                                            String deviceJson, Publisher pub) {
        String j = "{"
            + "\"name\":\"Carregamento\","
            + "\"uniq_id\":\"" + devId + "_charging\","
            + "\"cmd_t\":\"" + baseTopic + "/charging/set\","
            + "\"stat_t\":\"" + baseTopic + "/charging/state\","
            + "\"avty_t\":\"" + availTopic + "\","
            + "\"pl_on\":\"ON\",\"pl_off\":\"OFF\",\"ic\":\"mdi:ev-station\","
            + deviceJson
            + "}";
        pub.publish("homeassistant/switch/" + devId + "/charging/config", j);
    }

    private static void publishPlug(String devId, String stateTopic, String availTopic,
                                    String deviceJson, Publisher pub) {
        String j = "{"
            + "\"name\":\"Cabo conectado\","
            + "\"uniq_id\":\"" + devId + "_plug_connected\","
            + "\"stat_t\":\"" + stateTopic + "\","
            + "\"avty_t\":\"" + availTopic + "\","
            + "\"val_tpl\":\"{{ value_json.plug_connected }}\","
            + "\"pl_on\":\"1\",\"pl_off\":\"0\",\"ic\":\"mdi:ev-plug-type2\","
            + deviceJson
            + "}";
        pub.publish("homeassistant/binary_sensor/" + devId + "/plug_connected/config", j);
    }

    private static void publishLight(String devId, String baseTopic, String availTopic,
                                     String deviceJson, boolean hasAmbientLight, Publisher pub) {
        if (!hasAmbientLight) {
            pub.publish("homeassistant/light/" + devId + "/ambient/config", "");
            return;
        }
        String cfg = "{"
            + "\"name\":\"Luz ambiente\",\"uniq_id\":\"" + devId + "_light\","
            + "\"schema\":\"json\",\"supported_color_modes\":[\"rgb\"],\"brightness\":true,"
            + "\"cmd_t\":\"" + baseTopic + "/light/set\","
            + "\"stat_t\":\"" + baseTopic + "/light/state\","
            + "\"avty_t\":\"" + availTopic + "\","
            + deviceJson
            + "}";
        pub.publish("homeassistant/light/" + devId + "/ambient/config", cfg);
    }
}
