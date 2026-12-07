package com.geely.drivemem;

import android.app.Application;

import com.geely.drivemem.car.CarActor;
import com.geely.drivemem.car.HelperEvents;
import com.geely.drivemem.controls.HelperSync;
import com.geely.drivemem.hvac.ComfortHub;
import com.geely.drivemem.net.AbrpUploader;
import com.geely.drivemem.sensors.Aux12vMonitor;
import com.geely.drivemem.sensors.BatteryHealth;
import com.geely.drivemem.sensors.CanEnergyReader;
import com.geely.drivemem.sensors.DashBrake;
import com.geely.drivemem.sensors.DashPower;
import com.geely.drivemem.sensors.EnergyHub;
import com.geely.drivemem.sensors.EnergyIntegrator;
import com.geely.drivemem.sensors.GpsOwner;
import com.geely.drivemem.sensors.ImuHub;
import com.geely.drivemem.sensors.LocationHub;
import com.geely.drivemem.sensors.Obd2Reader;
import com.geely.drivemem.sensors.SohHub;
import com.geely.drivemem.sensors.SpeedLimitHub;
import com.geely.drivemem.sensors.TelemetryRollup;
import com.geely.drivemem.sensors.TelemetrySampler;
import com.geely.drivemem.services.DashcamStatusIcon;
import com.geely.drivemem.state.CarDiary;
import com.geely.drivemem.state.CarState;
import com.geely.drivemem.state.CarplayState;
import com.geely.drivemem.state.ChargeSession;
import com.geely.drivemem.state.DomainConfig;
import com.geely.drivemem.state.PanelState;
import com.geely.drivemem.state.ParkSession;
import com.geely.drivemem.state.ParkingState;
import com.geely.drivemem.state.TollTracker;
import com.geely.drivemem.state.TripSession;
import com.geely.drivemem.state.ValetSession;
import com.geely.drivemem.sync.DriveSyncManager;
import com.geely.drivemem.util.DbMigration;
import com.geely.drivemem.util.Prefs;
import com.geely.drivemem.util.SecurityLock;

/**
 * Explicit startup dependency graph for the main Drive Assist process.
 * Orders initialization into storage -> car core -> state machines -> sensors -> integrations.
 */
public final class AppGraph {
    private AppGraph() {}

    public static void bootstrap(Application app) {
        if (app == null) {
            return;
        }
        bootstrapStorage(app);
        bootstrapCarCore(app);
        bootstrapStateMachines(app);
        bootstrapSensors(app);
        bootstrapIntegrations(app);
    }

    private static void bootstrapStorage(Application app) {
        DbMigration.runOnce(app);
        Prefs.dropRemoved(app);
        DomainConfig.seedFromPrefsIfMissing(app);
        TelemetryRollup.runIfDue(app);
    }

    private static void bootstrapCarCore(Application app) {
        ComfortHub.get(app);
        CarActor.get(app);
        HelperSync.queryAvas(app);
        CarState.ensureSubscribed();
        HelperEvents.ensureRegistered(app);
        com.geely.drivemem.car.CameraLight.ensureRegistered(app);
    }

    private static void bootstrapStateMachines(Application app) {
        ChargeSession.ensureSubscribed(app);
        TripSession.ensureSubscribed(app);
        ParkSession.ensureSubscribed(app);
        ParkingState.ensureSubscribed(app);
        ValetSession.ensureSubscribed(app);
        CarDiary.ensureSubscribed(app);
        TollTracker.ensureSubscribed(app);
        CarplayState.ensureSubscribed(app);
        PanelState.init(app);
        SecurityLock.ensureSubscribed(app);
    }

    private static void bootstrapSensors(Application app) {
        TelemetrySampler.ensureSubscribed(app);
        EnergyIntegrator.ensureSubscribed(app);
        EnergyHub.register(CarActor.get(app));
        LocationHub.register(app, CarActor.get(app));
        GpsOwner.ensure(app);
        SpeedLimitHub.ensureSubscribed(app);
        com.geely.drivemem.car.ClusterText.ensureSubscribed(app);
        Obd2Reader.ensureStarted(app);
        SohHub.register(CarActor.get(app));
        BatteryHealth.ensureSubscribed(app);
        Aux12vMonitor.ensureSubscribed(app);
        com.geely.drivemem.car.ScreenTempHub.ensureSubscribed(app);
        CanEnergyReader.ensureStarted(app);
        com.geely.drivemem.gesture.GestureLink.ensureStarted(app);
        com.geely.drivemem.sensors.SensorEventStore.ensureLoaded(app);
        ImuHub.ensureStarted(app);
        DashBrake.ensureSubscribed(app);
        DashPower.ensureSubscribed(app);
        DashcamStatusIcon.clearStale(app);
    }

    private static void bootstrapIntegrations(Application app) {
        AbrpUploader.ensureSubscribed(app);
        DriveSyncManager.ensureSubscribed(app);
    }
}
