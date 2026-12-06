package com.geely.drivemem.ui;

import android.content.Context;

import com.geely.drivemem.car.CarActor;
import com.geely.drivemem.car.EntityBus;
import com.geely.drivemem.sensors.DailyStatsProvider;
import com.geely.drivemem.state.ParkingCost;
import com.geely.drivemem.state.TripEditStore;
import com.geely.drivemem.state.TripSession;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Today's Stats page in the hub, one key per part of the page.
 *
 * The database is the only truth. One function reads it
 * ({@link DailyStatsView#loadToday}, the same one the page uses for every
 * other day), and these keys carry its result, nothing else writes them.
 * The hub sends a key only when its value changed, so a card that listens
 * to its key is touched only when its own data changed.
 *
 * The read runs on this class's own thread, never on the hub thread, and
 * only while a page is on the screen ({@link #watch}): on each
 * telemetry.tick and on each event that changes a trip, a charge or a cost. */
final class StatsHub {
    /** Day totals: the header, the Driving card and the Consumption card. */
    static final String DAY = "stats.today.day";
    /** The Charging card. */
    static final String CHARGING = "stats.today.charging";
    /** The sessions list: trips, charges, Valet stays and parking prices. */
    static final String SESSIONS = "stats.today.sessions";
    /** The map: the routes and the charge places. */
    static final String MAP = "stats.today.map";
    /** In the order of {@link #parts}. */
    static final String[] KEYS = {DAY, CHARGING, SESSIONS, MAP};

    /** What wakes the read. */
    private static final String[] TRIGGERS = {
        "telemetry.tick", "charge.cost_updated", "charge.completed", "toll.changed",
        ParkingCost.CHANGED, TripEditStore.CHANGED, TripSession.CHANGED,
    };

    /** One part of one load. Equal when its own data is equal, which is
     * what makes the hub's change-only delivery work per part. data is the
     * whole load the part came from. */
    static final class Part {
        final DailyStatsView.Loaded data;
        final long sig;
        Part(DailyStatsView.Loaded data, long sig) { this.data = data; this.sig = sig; }
        @Override public boolean equals(Object o) { return o instanceof Part && ((Part) o).sig == sig; }
        @Override public int hashCode() { return Long.hashCode(sig); }
    }

    /** The four parts of a Day load, in the order of {@link #KEYS}. The
     * date is in each, so a new day changes them all. */
    static Part[] parts(DailyStatsView.Loaded l) {
        return new Part[] {
            // The two cards read two things from the sessions: how many
            // trips, and where the energy went. No more of the list counts.
            new Part(l, Fingerprint.ofSkipping(l.ov.sessions, l.date, l.ov, trips(l.ov.sessions),
                DailyStatsProvider.splitTotals(l.ov.sessions))),
            new Part(l, Fingerprint.of(l.date, l.chargeSummary)),
            new Part(l, Fingerprint.of(l.date, l.ov.sessions, l.parking)),
            new Part(l, Fingerprint.of(l.date, l.routeSet, l.routeChargeSpots, l.chargePlaces)),
        };
    }

    private static int trips(List<DailyStatsProvider.DaySession> sessions) {
        int n = 0;
        for (DailyStatsProvider.DaySession s : sessions) if (s.isTrip() && !s.isValet()) n++;
        return n;
    }

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "stats-hub");
        t.setDaemon(true);
        return t;
    });
    private static final Set<Object> watchers = Collections.newSetFromMap(new WeakHashMap<>());
    private static final AtomicBoolean queued = new AtomicBoolean();
    private static final EntityBus.Listener trigger = (key, reading) -> refresh();
    private static volatile Context app;
    private static volatile Part[] latest;

    private StatsHub() {}

    /** The parts of the last read; null before the first one. */
    static Part[] latest() { return latest; }

    /** A page says it is on the screen (on) or gone. The keys update only
     * while at least one page watches. */
    static void watch(Context c, Object who, boolean on) {
        boolean start, stop;
        synchronized (watchers) {
            boolean was = !watchers.isEmpty();
            boolean changed = on ? watchers.add(who) : watchers.remove(who);
            boolean is = !watchers.isEmpty();
            start = !was && is;
            stop = was && !is;
            if (on && c != null) app = c.getApplicationContext();
            if (start) for (String k : TRIGGERS) EntityBus.subscribe(k, trigger);
            if (stop) for (String k : TRIGGERS) EntityBus.unsubscribe(k, trigger);
            if (!on || !changed) return;
        }
        refresh();
    }

    /** Reads today again, soon. Calls made while one waits count as one. */
    static void refresh() {
        final Context c = app;
        if (c == null || !queued.compareAndSet(false, true)) return;
        WORKER.execute(() -> {
            queued.set(false);
            synchronized (watchers) { if (watchers.isEmpty()) return; }
            try {
                publish(CarActor.get(c), parts(DailyStatsView.loadToday(c)));
            } catch (Throwable t) {
                android.util.Log.w("StatsHub", "today: " + t);
            }
        });
    }

    static void publish(CarActor actor, Part[] p) {
        latest = p;
        if (actor == null) return;
        for (int i = 0; i < KEYS.length; i++) actor.inject(KEYS[i], p[i]);
    }
}
