package com.geely.drivemem;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

/**
 * In-memory SQLite database for unit tests. Uses sqlite-jdbc to provide
 * real SQL execution without Android dependencies.
 */
public final class SqliteTestDb {

    private Connection connection;

    public SqliteTestDb() throws SQLException {
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException e) {
            throw new SQLException("SQLite JDBC driver not found", e);
        }
        connection = DriverManager.getConnection("jdbc:sqlite::memory:");
    }

    public Connection getConnection() {
        return connection;
    }

    public void createCarDbSchema() throws SQLException {
        String[] createStatements = {
            "CREATE TABLE telemetry_sample (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "ts_ms INTEGER NOT NULL," +
                "odo_km REAL," +
                "battery_pct INTEGER, battery_raw_pct REAL," +
                "speed_kmh REAL," +
                "gear INTEGER," +
                "is_charging INTEGER," +
                "charge_a REAL, charge_v REAL," +
                "park_mode INTEGER," +
                "outside_temp_c REAL," +
                "altitude_m REAL," +
                "instant_power_kw_est REAL," +
                "drive_energy_pct REAL," +
                "battery_energy_pct REAL," +
                "other_energy_pct REAL," +
                "power_spent_kw REAL," +
                "power_regen_kw REAL," +
                "energy_spent_kwh REAL," +
                "energy_regen_kwh REAL," +
                "energy_net_kwh REAL," +
                "battery_temp_c REAL," +
                "energy_measured INTEGER," +
                "energy_spent_est_kwh REAL, energy_regen_est_kwh REAL)",

            "CREATE INDEX idx_sample_ts ON telemetry_sample(ts_ms)",
            "CREATE INDEX idx_sample_odo ON telemetry_sample(odo_km)",

            "CREATE TABLE charge_session (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL," +
                "start_sample_id INTEGER, end_sample_id INTEGER," +
                "soc_start INTEGER, soc_end INTEGER," +
                "kwh REAL, avg_power_w REAL," +
                "max_charge_v REAL," +
                "samples INTEGER," +
                "odo_start_km REAL," +
                "cost REAL," +
                "dismissed INTEGER NOT NULL DEFAULT 0," +
                "kwh_battery REAL, lat REAL, lon REAL, " +
                com.geely.drivemem.car.CarDb.SYNC_META_COLUMNS_V41 + ", " +
                com.geely.drivemem.car.CarDb.CHARGE_CURVE_COLUMN_V41 + ")",

            com.geely.drivemem.car.CarDb.TRIP_POINT_DDL,

            "CREATE TABLE park_session (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "start_ms INTEGER NOT NULL, end_ms INTEGER," +
                "start_sample_id INTEGER, end_sample_id INTEGER)",

            "CREATE TABLE trip (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "start_ms INTEGER NOT NULL, end_ms INTEGER," +
                "start_sample_id INTEGER, end_sample_id INTEGER," +
                "ascent_m REAL, descent_m REAL," +
                "regen_kwh REAL," +
                "spent_kwh REAL," +
                "net_kwh REAL," +
                "energy_source TEXT, estimated_net_kwh REAL," +
                "can_net_kwh REAL, drive_spent_kwh REAL, drive_regen_kwh REAL, climate_raw_kwh REAL, climate_on_s REAL, fan_kwh REAL, " +
                com.geely.drivemem.car.CarDb.TRIP_SCORE_COLUMNS_V37 + ", " +
                com.geely.drivemem.car.CarDb.TRIP_SUMMARY_COLUMNS_V41 + ", " +
                com.geely.drivemem.car.CarDb.SYNC_META_COLUMNS_V41 + ")",

            "CREATE TABLE trip_energy_segment (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, trip_id INTEGER," +
                "start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL," +
                "source TEXT NOT NULL, net_kwh REAL NOT NULL)",
            "CREATE INDEX idx_trip_energy_segment_trip ON trip_energy_segment(trip_id)",

            "CREATE TABLE comfort_event (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "ts_ms INTEGER NOT NULL," +
                "event TEXT NOT NULL," +
                "pointer INTEGER, out_c REAL, setpoint REAL, fan INTEGER," +
                "ac INTEGER, recirc INTEGER, power INTEGER," +
                "detail TEXT, direction INTEGER, rear_defrost INTEGER)",

            "CREATE TABLE battery_health_reading (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "ts_ms INTEGER NOT NULL," +
                "odo_km REAL," +
                "soh_pct REAL NOT NULL," +
                "source TEXT NOT NULL, " +
                com.geely.drivemem.car.CarDb.SYNC_META_COLUMNS_V41 + ")",

            "CREATE TABLE valet_session (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "start_ms INTEGER NOT NULL, end_ms INTEGER," +
                "start_odo_km REAL, end_odo_km REAL," +
                "start_soc INTEGER, end_soc INTEGER," +
                "max_speed_kmh REAL, max_power_kw REAL, " +
                com.geely.drivemem.car.CarDb.VALET_SCORE_COLUMNS_V37 + ", " +
                com.geely.drivemem.car.CarDb.SYNC_META_COLUMNS_V41 + ")",

            "CREATE TABLE charge_stop_event (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, session_id INTEGER NOT NULL," +
                "occurred_ms INTEGER NOT NULL, soc INTEGER, kwh REAL, published INTEGER NOT NULL DEFAULT 0," +
                "UNIQUE(session_id, occurred_ms))",

            com.geely.drivemem.car.CarDb.DIARY_EVENT_DDL,
            com.geely.drivemem.car.CarDb.AUX_12V_READING_DDL,
            com.geely.drivemem.car.CarDb.TOLL_BOOTH_DDL,
            com.geely.drivemem.car.CarDb.TOLL_PASSAGE_DDL,
            com.geely.drivemem.car.CarDb.TOLL_REGION_DDL,
            com.geely.drivemem.car.CarDb.PARKING_COST_DDL,
            com.geely.drivemem.car.CarDb.TRIP_EDIT_DDL,
            com.geely.drivemem.car.CarDb.SENSOR_EVENT_DDL,

            "CREATE TABLE daily_stat (" +
                "date TEXT PRIMARY KEY," +
                "first_odo_km REAL NOT NULL, last_odo_km REAL NOT NULL," +
                "first_battery_pct INTEGER, last_battery_pct INTEGER," +
                "min_battery_pct INTEGER, max_battery_pct INTEGER," +
                "avg_speed_kmh REAL, max_speed_kmh REAL," +
                "min_temp_c REAL, avg_temp_c REAL, max_temp_c REAL," +
                "ascent_m REAL NOT NULL DEFAULT 0, descent_m REAL NOT NULL DEFAULT 0," +
                "trip_count INTEGER NOT NULL DEFAULT 0, driving_minutes REAL NOT NULL DEFAULT 0," +
                "charge_count INTEGER NOT NULL DEFAULT 0, charge_kwh REAL NOT NULL DEFAULT 0," +
                "charge_cost REAL NOT NULL DEFAULT 0," +
                "discharge_kwh REAL NOT NULL DEFAULT 0," +
                "regen_kwh REAL NOT NULL DEFAULT 0," +
                "net_kwh REAL NOT NULL DEFAULT 0," +
                "energy_source TEXT," +
                "moving_ms INTEGER, " +
                com.geely.drivemem.car.CarDb.UPDATED_MS_COLUMN_V41 + ")",

            com.geely.drivemem.car.SyncJournal.SYNC_CHANGE_DDL,
            com.geely.drivemem.car.SyncJournal.SYNC_CHANGE_IDX_DDL,
            com.geely.drivemem.car.SyncJournal.DIRTY_DATE_DDL,
            com.geely.drivemem.car.SyncJournal.DOMAIN_CONFIG_DDL,
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_trip_uid ON trip(uid) WHERE uid IS NOT NULL",
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_charge_session_uid ON charge_session(uid) WHERE uid IS NOT NULL",
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_valet_session_uid ON valet_session(uid) WHERE uid IS NOT NULL",
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_trip_edit_uid ON trip_edit(uid) WHERE uid IS NOT NULL",
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_battery_health_uid ON battery_health_reading(uid) WHERE uid IS NOT NULL",
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_aux_12v_uid ON aux_12v_reading(uid) WHERE uid IS NOT NULL"
        };

        for (String sql : createStatements) {
            connection.createStatement().execute(sql);
        }
    }

    public void close() throws SQLException {
        if (connection != null) {
            connection.close();
        }
    }
}
