package com.geely.drivemem;

import com.geely.drivemem.car.CarActor;
import com.geely.drivemem.controls.HelperSync;
import com.geely.drivemem.hvac.ComfortHub;
import com.geely.drivemem.net.AbrpUploader;
import com.geely.drivemem.sensors.CanEnergyReader;
import com.geely.drivemem.sensors.EnergyIntegrator;
import com.geely.drivemem.sensors.Obd2Reader;
import com.geely.drivemem.sensors.TelemetryRollup;
import com.geely.drivemem.sensors.TelemetrySampler;
import com.geely.drivemem.state.CarState;
import com.geely.drivemem.state.CarplayState;
import com.geely.drivemem.state.ChargeSession;
import com.geely.drivemem.state.ParkSession;
import com.geely.drivemem.state.ParkingState;
import com.geely.drivemem.state.TripSession;
import com.geely.drivemem.state.ValetSession;
import com.geely.drivemem.util.AppForeground;
import com.geely.drivemem.util.DbMigration;

import android.app.Application;

/** Only reason this class exists: AppForeground.ensureTracking() has to run
 * before ANY Activity in the process gets a chance to start, or that
 * Activity's own onActivityStarted callback is missed forever (Application
 * .ActivityLifecycleCallbacks only fires for events after registration).
 * Registering it lazily from OverlayService — whenever it happened to first
 * start — left a real race: if the overlay started at roughly the same
 * moment as ComfortActivity (both can happen off the same boot/wake), the
 * Activity's start could win that race, and the overlay would never learn
 * the app was already in front of it — both showing on screen together.
 * Application.onCreate() is the one place guaranteed to run first.
 *
 * Rule: bootstrap all shared vehicle state tracking in Application.onCreate(),
 * never inside TelemetryService.
 * Invariant: core car tracking must survive background service restarts and
 * run even when MQTT telemetry is toggled off.
 * See docs/incidents.md#2026-09-14-core-state-lifecycle
 */
public final class DriveMemApplication extends Application {
    @Override public void onCreate() {
        super.onCreate();
        // ClipRecoveryService runs in its own ":cliprecovery" process (MediaMuxer
        // can abort native code). Android runs this onCreate there too, and
        // without this guard that process started a SECOND CarActor, trip and
        // charge state machines, sampler, ABRP and OBD2 reader — double rows in
        // car.db and two readers fighting for the dongle. Recovery needs none of it.
        if (!isMainProcess(Application.getProcessName(), getPackageName())) return;
        AppForeground.ensureTracking(this);

        ComfortHub.get(this);
        CarActor.get(this);
        // modehelper reports AVAS only when it changes or when asked, so a
        // fresh process asks once: the hub then knows it before any screen
        // (Config -> Drive's switch, the Home AVAS button) needs it.
        HelperSync.queryAvas(this);
        DbMigration.runOnce(this);
        // The Spotify sign-in was removed: its stored tokens go. Writes only
        // the first time; after that it finds nothing.
        com.geely.drivemem.util.Prefs.dropRemoved(this);
        TelemetryRollup.runIfDue(this);
        CarState.ensureSubscribed();
        ChargeSession.ensureSubscribed(this);
        TelemetrySampler.ensureSubscribed(this);
        TripSession.ensureSubscribed(this);
        ParkSession.ensureSubscribed(this);
        ParkingState.ensureSubscribed(this);
        ValetSession.ensureSubscribed(this);
        EnergyIntegrator.ensureSubscribed(this);
        // Battery power/V/A from the best measured source (CAN, else OBD2),
        // derived in the hub: CLAUDE.md rule 7.
        com.geely.drivemem.sensors.EnergyHub.register(CarActor.get(this));
        com.geely.drivemem.sensors.LocationHub.register(this, CarActor.get(this));
        // Keeps the GPS producing fixes for that key, MQTT or not.
        com.geely.drivemem.sensors.GpsOwner.ensure(this);
        Obd2Reader.ensureStarted(this);   // no-ops unless obd2_enabled is set
        com.geely.drivemem.sensors.BatteryHealth.ensureSubscribed(this);   // keeps obd.soh
        com.geely.drivemem.state.CarDiary.ensureSubscribed(this);          // auto iTPMS diary events
        com.geely.drivemem.sensors.Aux12vMonitor.ensureSubscribed(this);   // keeps car.aux_12v_v history
        CanEnergyReader.ensureStarted(this);   // no-ops unless can_energy is set
        com.geely.drivemem.sensors.ImuHub.ensureStarted(this);
        // The brake pedal (can.brake) for the dashcam's subtitle line.
        com.geely.drivemem.sensors.DashBrake.ensureSubscribed(this);
        // Clean up any stale dashcam status-bar notification from earlier builds.
        com.geely.drivemem.services.DashcamStatusIcon.clearStale(this);
        AbrpUploader.ensureSubscribed(this);
        CarplayState.ensureSubscribed(this);
        com.geely.drivemem.util.SecurityLock.ensureSubscribed(this);
        com.geely.drivemem.state.TollTracker.ensureSubscribed(this);
        // ModeHelper's lines (the cluster's day/night after a start) for car-events.log.
        com.geely.drivemem.car.HelperEvents.ensureRegistered(this);
    }

    /** True for the app's main process (no ":suffix"). An unknown name counts
     * as main, so a failed lookup never switches the app off. */
    static boolean isMainProcess(String processName, String packageName) {
        return processName == null || processName.equals(packageName);
    }
}
