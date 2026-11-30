package com.geely.drivemem.sensors;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.geely.drivemem.car.CarAccess;
import com.geely.drivemem.car.CarActor;
import com.geely.drivemem.car.EntityBus;
import com.geely.drivemem.net.Updater;

/** Tells modehelper's dashcam the battery power, for the subtitle line.
 *
 * The dashcam records in modehelper, a different process, and the power is
 * only known here (CAN, else the OBD2 dongle). So the hub's
 * {@link EnergyHub#POWER_KW} (CLAUDE.md rule 7: consumers read the hub) is
 * passed on with a broadcast, {@link #ACTION} with {@code kw} in whole kW:
 * above zero the car draws power, below zero it regenerates. No {@code kw}
 * means not known.
 *
 * Only out of Park: the number tells how the car was driven, and a parked
 * car is not driven. So nothing is sent while the car stands in Park.
 *
 * Sent when the whole-kW value changes. While there is a value the same
 * message goes again every {@link #REPEAT_MS}: modehelper believes a value
 * only for a few seconds after it last heard it, so a line can never go on
 * showing a power because this app died. "Not known" needs no repeat.
 *
 * Each message carries {@link #EXTRA_FROM}, a PendingIntent this app made,
 * as {@link DashBrake} does: modehelper drops a message from any other app. */
public final class DashPower {
    static final String ACTION = "com.geely.modehelper.DASH_POWER";
    static final String EXTRA = "kw";
    static final String EXTRA_FROM = "from";
    static final long REPEAT_MS = 4_000L;
    /** VHAL GEAR_SELECTION: Park. */
    static final int GEAR_P = 4;

    private DashPower() {}

    /** What the line shows: the hub's power in whole kW while the gear is
     * known and not Park, else null. */
    static Integer shown(CarActor.Reading power, CarActor.Reading gear) {
        if (gear == null || gear.status != CarActor.Reading.Status.OK || !(gear.value instanceof Number)) return null;
        if (((Number) gear.value).intValue() == GEAR_P) return null;
        if (power == null || power.status != CarActor.Reading.Status.OK || !(power.value instanceof Number)) return null;
        double kw = ((Number) power.value).doubleValue();
        if (Double.isNaN(kw) || Double.isInfinite(kw)) return null;
        return (int) Math.round(kw);
    }

    /** What to send and when. No Android in it, so it is unit tested. */
    static final class Core {
        interface Out {
            /** null: not known. */
            void send(Integer kw);
            void repeatIn(long ms);
            void cancelRepeat();
        }

        private boolean sent;
        private Integer last;

        /** The value to show, now. Sends it if it is new. */
        void onValue(Integer kw, Out out) {
            if (sent ? java.util.Objects.equals(kw, last) : kw == null) return;
            sent = true;
            last = kw;
            out.cancelRepeat();
            out.send(kw);
            if (kw != null) out.repeatIn(REPEAT_MS);
        }

        /** The repeat timer fired. */
        void onRepeat(Out out) {
            if (!sent || last == null) return;
            out.send(last);
            out.repeatIn(REPEAT_MS);
        }
    }

    private static boolean started;

    /** Idempotent. Call once from the application; it costs nothing while
     * the car is in Park or the power has no source. */
    public static synchronized void ensureSubscribed(Context ctx) {
        if (started) return;
        started = true;
        final Context app = ctx.getApplicationContext();
        // The hub runs its listeners on its own thread and they must be
        // cheap: the broadcast is sent from the main thread instead.
        final Handler main = new Handler(Looper.getMainLooper());
        final Core core = new Core();
        final Runnable[] repeat = new Runnable[1];
        final PendingIntent[] from = new PendingIntent[1];
        final Core.Out out = new Core.Out() {
            @Override public void send(Integer kw) {
                try {
                    if (from[0] == null) {
                        // Made once. It is never sent, only read for its maker.
                        from[0] = PendingIntent.getBroadcast(app, 0,
                            new Intent(ACTION + ".FROM").setPackage(app.getPackageName()),
                            PendingIntent.FLAG_IMMUTABLE);
                    }
                    Intent it = new Intent(ACTION).setPackage(Updater.HELPER_PKG).putExtra(EXTRA_FROM, from[0]);
                    if (kw != null) it.putExtra(EXTRA, kw.intValue());
                    app.sendBroadcast(it);
                } catch (Throwable t) { Log.w(CarAccess.TAG, "dash power: " + t); }
            }
            @Override public void repeatIn(long ms) { main.postDelayed(repeat[0], ms); }
            @Override public void cancelRepeat() { main.removeCallbacks(repeat[0]); }
        };
        repeat[0] = () -> core.onRepeat(out);
        final CarActor a = CarActor.get(app);
        if (a == null) return;
        // Either key changing can change what is shown; both are read from
        // the hub's cache, so the two listeners cannot disagree.
        final EntityBus.Listener l = (key, reading) -> {
            final Integer kw = shown(a.get(EnergyHub.POWER_KW), a.get("car.gear"));
            main.post(() -> core.onValue(kw, out));
        };
        EntityBus.subscribe(EnergyHub.POWER_KW, l);
        EntityBus.subscribe("car.gear", l);
        // The bus does not replay: a drive already under way when this
        // starts (the app restarted mid-drive) is read from the hub once.
        l.onChange(EnergyHub.POWER_KW, null);
    }
}
