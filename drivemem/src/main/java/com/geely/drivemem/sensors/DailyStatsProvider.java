package com.geely.drivemem.sensors;

import com.geely.drivemem.car.CarDb;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Provides aggregated daily statistics, altimetry (D+/D-),
 * and ABRP-style chronological sessions (trips and charges) for any calendar day.
 */
public final class DailyStatsProvider {

    private static final ThreadLocal<SimpleDateFormat> DAY_FMT =
        ThreadLocal.withInitial(() -> new SimpleDateFormat("yyyy-MM-dd", Locale.US));
    private static final ThreadLocal<SimpleDateFormat> DISPLAY_DAY_FMT =
        ThreadLocal.withInitial(() -> new SimpleDateFormat("EEEE, d 'de' MMMM", new Locale("pt", "BR")));
    private static final ThreadLocal<SimpleDateFormat> TIME_FMT =
        ThreadLocal.withInitial(() -> new SimpleDateFormat("HH:mm", Locale.US));

    // getDayOverview() for a past (non-today) date never changes once
    // computed -- that day is frozen history. Week/Month (recentWeeks/
    // recentMonths) call it for every day of every period in their window,
    // and the SAME days recur across overlapping/adjacent windows (paging,
    // switching Week<->Month<->Day), so this alone turns most repeat window
    // loads from a full DB pass back into a map lookup. Unbounded is fine:
    // one small DayOverview per calendar day the app has ever displayed, for
    // as long as the process lives -- not a real growth risk in practice.
    private static final Map<String, DayOverview> DAY_CACHE = new ConcurrentHashMap<>();

    /** Forget every kept day. A past day is NOT frozen when one of its charges
     * changes after the fact (cost edited, a charge that ends after midnight),
     * so ChargeSession calls this before it announces such a change. */
    public static void forgetDays() {
        DAY_CACHE.clear();
    }

    /** Base session item for the ABRP-style daily chronological log. */
    public static abstract class DaySession {
        public final long startMs, endMs;
        public final String timeLabel;
        public final String durationLabel;

        protected DaySession(long startMs, long endMs) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.timeLabel = TIME_FMT.get().format(new Date(startMs)) + " – "
                    + (endMs > 0 ? TIME_FMT.get().format(new Date(endMs)) : "em andamento");
            this.durationLabel = formatDuration(startMs, endMs > 0 ? endMs : System.currentTimeMillis());
        }

        public abstract boolean isTrip();
        public boolean isValet() { return false; }
    }

    /** Driving trip session item. */
    public static final class DriveSession extends DaySession {
        public final long tripId;
        public final double distanceKm;
        public final int socStart, socEnd;
        public final double ascentDPlusM;   // D+
        public final double descentDMinusM; // D-
        public final double regenKwh;       // 3. Regen (kWh recovered >= 0)
        public final double spentKwh;       // 2. Power spent (gross kWh consumed >= 0)
        public final double energyKwh;      // 1. Power as a whole (net kWh = spent - regen)
        public final double efficiencyKwh100km;
        public final EnergySource energySource;
        /** Where this trip's energy went (drive, climate, other), scaled to
         * energyKwh; null when CAN did not measure the trip. Set after
         * construction by queryTrips, like DayOverview's extras. */
        public EnergySplit split;
        /** Automatic/manual toll passages on this trip (0 on ordinary trips). */
        public int tollCount;
        public double tollCost;
        public int tollUnpriced;
        /** The odometer (km) at the trip's start and end, -1 when unknown.
         * Set after construction, like split (issue #210). */
        public double odoStartKm = -1, odoEndKm = -1;
        /** Joined by hand (issue #210): the trips inside, oldest first, and
         * the trip_edit row that joined them (Undo join). Null and 0 for a
         * trip shown as recorded. */
        public List<DriveSession> members;
        public long joinId;
        /** Split by hand (issue #210): the recorded trip this is one part
         * of (Undo split), else 0. tripId is that trip too. */
        public long cutTripId;

        public boolean isJoined() { return members != null && members.size() > 1; }

        public DriveSession(long tripId, long startMs, long endMs, double distanceKm,
                            int socStart, int socEnd, double ascentDPlusM, double descentDMinusM,
                            double regenKwh, double spentKwh, double energyKwh, double efficiencyKwh100km, EnergySource energySource) {
            super(startMs, endMs);
            this.tripId = tripId;
            this.distanceKm = distanceKm;
            this.socStart = socStart;
            this.socEnd = socEnd;
            this.ascentDPlusM = ascentDPlusM;
            this.descentDMinusM = descentDMinusM;
            this.regenKwh = regenKwh;
            this.spentKwh = spentKwh;
            this.energyKwh = energyKwh;
            this.efficiencyKwh100km = efficiencyKwh100km;
            this.energySource = energySource;
        }

        public DriveSession(long tripId, long startMs, long endMs, double distanceKm,
                            int socStart, int socEnd, double ascentDPlusM, double descentDMinusM,
                            double regenKwh, double energyKwh, double efficiencyKwh100km) {
            this(tripId, startMs, endMs, distanceKm, socStart, socEnd, ascentDPlusM, descentDMinusM,
                 regenKwh, energyKwh + regenKwh, energyKwh, efficiencyKwh100km, EnergySource.MEASURED);
        }

        @Override public boolean isTrip() { return true; }
    }

    /** Charging session item. */
    public static final class ChargeSessionItem extends DaySession {
        public final long chargeId;
        public final int socStart, socEnd;
        public final double kwh;
        public final double avgPowerKw;
        public final boolean isDcfc;
        public final Double cost;
        /** The odometer (km) at plug-in, -1 when unknown. Set after
         * construction (issue #210). */
        public double odoKm = -1;

        public ChargeSessionItem(long chargeId, long startMs, long endMs, int socStart, int socEnd,
                                 double kwh, double avgPowerKw, boolean isDcfc) {
            this(chargeId, startMs, endMs, socStart, socEnd, kwh, avgPowerKw, isDcfc, null);
        }

        public ChargeSessionItem(long chargeId, long startMs, long endMs, int socStart, int socEnd,
                                 double kwh, double avgPowerKw, boolean isDcfc, Double cost) {
            super(startMs, endMs);
            this.chargeId = chargeId;
            this.socStart = socStart;
            this.socEnd = socEnd;
            this.kwh = kwh;
            this.avgPowerKw = avgPowerKw;
            this.isDcfc = isDcfc;
            this.cost = cost;
        }

        @Override public boolean isTrip() { return false; }
    }

    // A trip (alias t) that started inside a Valet interval belongs to that
    // Valet session and is hidden from the day list. The end is EXCLUSIVE:
    // turning Valet off mid-drive splits the trip, and the rest of the drive
    // starts at exactly valet end_ms (ValetSession.stop -> splitTrip). With
    // `<=` that drive vanished from the list (2026-09-28).
    static final String TRIP_IN_VALET_SQL =
        "EXISTS (SELECT 1 FROM valet_session v WHERE t.start_ms >= v.start_ms "
        + "AND t.start_ms < COALESCE(v.end_ms, 9223372036854775807))";

    /** One explicit Valet interval; underlying trip rows remain stored but are grouped here. */
    public static final class ValetSessionItem extends DaySession {
        public final long valetId;
        public final double distanceKm, maxSpeedKmh;
        public final Double maxPowerKw;
        public final int startSoc, endSoc;
        public final Integer driverScore, roadScore, roadBumps, hardBrakes, hardAccels, hardCorners;

        public ValetSessionItem(long valetId, long startMs, long endMs, double distanceKm,
                                double maxSpeedKmh, Double maxPowerKw, int startSoc, int endSoc) {
            this(valetId, startMs, endMs, distanceKm, maxSpeedKmh, maxPowerKw, startSoc, endSoc,
                null, null, null, null, null, null);
        }

        public ValetSessionItem(long valetId, long startMs, long endMs, double distanceKm,
                                double maxSpeedKmh, Double maxPowerKw, int startSoc, int endSoc,
                                Integer driverScore, Integer roadScore, Integer roadBumps,
                                Integer hardBrakes, Integer hardAccels, Integer hardCorners) {
            super(startMs, endMs);
            this.valetId = valetId; this.distanceKm = distanceKm; this.maxSpeedKmh = maxSpeedKmh;
            this.maxPowerKw = maxPowerKw; this.startSoc = startSoc; this.endSoc = endSoc;
            this.driverScore = driverScore; this.roadScore = roadScore; this.roadBumps = roadBumps;
            this.hardBrakes = hardBrakes; this.hardAccels = hardAccels; this.hardCorners = hardCorners;
        }
        @Override public boolean isTrip() { return false; }
        @Override public boolean isValet() { return true; }
    }

    /** Complete daily overview for a selected date. */
    public static final class DayOverview {
        public final String date;           // 'YYYY-MM-DD'
        public final String displayDate;    // 'Quarta-feira, 10 de Setembro'
        public final double distanceKm;
        public final double dischargeKwh;   // 2. Power spent (gross kWh consumed >= 0)
        public final double regenKwh;       // 3. Regen (kWh recovered >= 0)
        public final double netKwh;         // 1. Power (net kWh = spent - regen)
        public final double efficiencyKwh100km;
        public final double ascentDPlusM;   // D+ Ganho Acumulado
        public final double descentDMinusM; // D- Perda Acumulada
        public final double netElevationM;  // Saldo líquido
        public final int firstBatteryPct;
        public final int lastBatteryPct;
        public final int minBatteryPct;
        public final int maxBatteryPct;
        public final double drivingMinutes;
        public final double avgSpeedKmh;
        public final double avgTempC;
        public final int chargeCount;
        public final double chargeKwh;
        public final List<DaySession> sessions;
        // Trivial point lookups against telemetry_sample, same as max_speed_kmh
        // (see CarDb's comment on why that one isn't a precomputed column
        // either) -- filled in by getDayOverview() after construction rather
        // than threaded through both constructors below, so neither existing
        // caller has to change.
        public double maxAltitudeM;
        // daily_stat.charge_cost already existed and was already populated by
        // TelemetryRollup on freeze -- this was just never read back out
        // until the 2026-09-13 period-views work. Same after-construction
        // pattern as maxAltitudeM, for the same reason.
        public double chargeCost;
        // Was this day's discharge/regen energy measured (OBD2), estimated
        // (VHAL SoC-delta), a mix, or is there no telemetry at all -- same
        // after-construction idiom as maxAltitudeM/chargeCost above.
        public EnergySource energySource = EnergySource.NO_DATA;
        // Week/Month only (buildPeriodOverview -> applyChargeFallback): when
        // the period has no driving energy at all, kWh/100 km from charges +
        // SoC drop (DrivingConsumption.chargeBasedKwh100km), and the flag
        // that tells the card to show it instead of efficiencyKwh100km.
        public boolean efficiencyFromCharges;
        public double chargeBasedKwh100km;
        // Battery used, percent of the pack, every drop added up
        // (BatteryUse); -1 = no SoC reading. A period sums its days.
        public double usedPct = -1;
        // Time with a speed above zero (MovingTime), and the km of the days
        // that have it, so the moving speed never divides a whole period's
        // km by part of its time. -1 = not known (samples pruned before the
        // day's number was stored).
        public double movingMinutes = -1;
        public double movingKm;
        /** km/h while moving; 0 when not known. */
        public double movingSpeedKmh() { return MovingTime.kmh(movingKm, movingMinutes); }

        public DayOverview(String date, String displayDate, double distanceKm, double dischargeKwh,
                           double regenKwh, double netKwh,
                           double efficiencyKwh100km, double ascentDPlusM, double descentDMinusM,
                           double netElevationM, int firstBatteryPct, int lastBatteryPct,
                           int minBatteryPct, int maxBatteryPct, double drivingMinutes,
                           double avgSpeedKmh, double avgTempC, int chargeCount, double chargeKwh,
                           List<DaySession> sessions) {
            this.date = date;
            this.displayDate = displayDate;
            this.distanceKm = distanceKm;
            this.dischargeKwh = dischargeKwh;
            this.regenKwh = regenKwh;
            this.netKwh = netKwh;
            this.efficiencyKwh100km = efficiencyKwh100km;
            this.ascentDPlusM = ascentDPlusM;
            this.descentDMinusM = descentDMinusM;
            this.netElevationM = netElevationM;
            this.firstBatteryPct = firstBatteryPct;
            this.lastBatteryPct = lastBatteryPct;
            this.minBatteryPct = minBatteryPct;
            this.maxBatteryPct = maxBatteryPct;
            this.drivingMinutes = drivingMinutes;
            this.avgSpeedKmh = avgSpeedKmh;
            this.avgTempC = avgTempC;
            this.chargeCount = chargeCount;
            this.chargeKwh = chargeKwh;
            this.sessions = sessions;
        }

        public DayOverview(String date, String displayDate, double distanceKm, double dischargeKwh,
                           double efficiencyKwh100km, double ascentDPlusM, double descentDMinusM,
                           double netElevationM, int firstBatteryPct, int lastBatteryPct,
                           int minBatteryPct, int maxBatteryPct, double drivingMinutes,
                           double avgSpeedKmh, double avgTempC, int chargeCount, double chargeKwh,
                           List<DaySession> sessions) {
            this(date, displayDate, distanceKm, dischargeKwh, 0.0, dischargeKwh,
                 efficiencyKwh100km, ascentDPlusM, descentDMinusM, netElevationM,
                 firstBatteryPct, lastBatteryPct, minBatteryPct, maxBatteryPct,
                 drivingMinutes, avgSpeedKmh, avgTempC, chargeCount, chargeKwh, sessions);
        }
    }

    /** A Week or Month view: `totals` is a DayOverview-shaped aggregate across
     * the period (see aggregate()), so any rendering code written for a
     * single day already knows how to draw the period's headline numbers.
     * `days` is the underlying daily breakdown, for a day-grouped session
     * log -- see plan/archive/implemented/STATS-PERIOD-VIEWS-ROADMAP.md. */
    public static final class PeriodOverview {
        public final DayOverview totals;
        public final List<DayOverview> days;
        public final String periodLabel;

        public PeriodOverview(DayOverview totals, List<DayOverview> days, String periodLabel) {
            this.totals = totals;
            this.days = days;
            this.periodLabel = periodLabel;
        }
    }

    /** Sums a list of daily overviews into one DayOverview-shaped total.
     * Pure and testable -- no DB access, matching the "query then aggregate"
     * split OdoStats already uses for its own multi-day rollups.
     *
     * avgSpeedKmh is recomputed from summed distance/driving-time rather
     * than averaged day-to-day (a short slow day and a long fast day don't
     * weigh the same). avgTempC is a plain mean of the daily averages that
     * actually have a reading -- a documented approximation, not weighted
     * by sample count. efficiencyKwh100km goes through the same shared
     * DrivingConsumption.efficiencyKwh100km formula every other screen
     * already uses, fed the summed totals -- not a new formula. */
    public static DayOverview aggregate(List<DayOverview> days, String label) {
        double distanceKm = 0, dischargeKwh = 0, regenKwh = 0;
        double ascentDPlus = 0, descentDMinus = 0, drivingMin = 0;
        int chargeCount = 0; double chargeKwh = 0, chargeCost = 0;
        int minBatt = -1, maxBatt = -1, firstBatt = -1, lastBatt = -1;
        double tempSum = 0; int tempDays = 0;
        double maxAlt = 0;
        double usedPct = -1, movingMin = -1, movingKm = 0;
        List<DaySession> allSessions = new ArrayList<>();
        List<EnergySource> sources = new ArrayList<>(days.size());

        for (DayOverview d : days) {
            sources.add(d.energySource);
            distanceKm += d.distanceKm;
            dischargeKwh += d.dischargeKwh;
            regenKwh += d.regenKwh;
            ascentDPlus += d.ascentDPlusM;
            descentDMinus += d.descentDMinusM;
            drivingMin += d.drivingMinutes;
            chargeCount += d.chargeCount;
            chargeKwh += d.chargeKwh;
            chargeCost += d.chargeCost;
            if (d.minBatteryPct >= 0 && (minBatt < 0 || d.minBatteryPct < minBatt)) minBatt = d.minBatteryPct;
            if (d.maxBatteryPct >= 0 && d.maxBatteryPct > maxBatt) maxBatt = d.maxBatteryPct;
            if (firstBatt < 0 && d.firstBatteryPct >= 0) firstBatt = d.firstBatteryPct;
            if (d.lastBatteryPct >= 0) lastBatt = d.lastBatteryPct;
            if (d.avgTempC != 0) { tempSum += d.avgTempC; tempDays++; }
            if (d.maxAltitudeM > maxAlt) maxAlt = d.maxAltitudeM;
            if (d.usedPct >= 0) usedPct = Math.max(0, usedPct) + d.usedPct;
            if (d.movingMinutes >= 0) {
                movingMin = Math.max(0, movingMin) + d.movingMinutes;
                movingKm += d.movingKm;
            }
            allSessions.addAll(d.sessions);
        }

        double netKwh = dischargeKwh - regenKwh;
        double avgSpeed = drivingMin > 0 ? distanceKm / (drivingMin / 60.0) : 0;
        double avgTemp = tempDays > 0 ? tempSum / tempDays : 0;
        double netElevation = ascentDPlus - descentDMinus;
        double efficiency = DrivingConsumption.efficiencyKwh100km(distanceKm, dischargeKwh, regenKwh);

        DayOverview total = new DayOverview(label, label, distanceKm, dischargeKwh, regenKwh, netKwh,
            efficiency, ascentDPlus, descentDMinus, netElevation, firstBatt, lastBatt,
            minBatt, maxBatt, drivingMin, avgSpeed, avgTemp, chargeCount, chargeKwh, allSessions);
        total.chargeCost = chargeCost;
        total.maxAltitudeM = maxAlt;
        total.usedPct = usedPct;
        total.movingMinutes = movingMin;
        total.movingKm = movingKm;
        total.energySource = EnergySource.combine(sources);
        return total;
    }

    /** Monday-start calendar week containing dateStr, oldest first -- a
     * Sunday-start week always splits a weekend across two different weeks
     * (Saturday in one, Sunday in the next), making a normal weekend's trips
     * harder to see as one thing. Monday-start keeps a weekend whole, joined
     * to the workdays right before it (2026-09-21). */
    public static List<String> weekDates(String dateStr) {
        Calendar cal = dayCalendar(dateStr);
        cal.setFirstDayOfWeek(Calendar.MONDAY);
        cal.set(Calendar.DAY_OF_WEEK, Calendar.MONDAY);
        List<String> out = new ArrayList<>(7);
        for (int i = 0; i < 7; i++) {
            out.add(DAY_FMT.get().format(cal.getTime()));
            cal.add(Calendar.DAY_OF_MONTH, 1);
        }
        return out;
    }

    /** Every date in the calendar month containing dateStr, oldest first. */
    public static List<String> monthDates(String dateStr) {
        Calendar cal = dayCalendar(dateStr);
        cal.set(Calendar.DAY_OF_MONTH, 1);
        int daysInMonth = cal.getActualMaximum(Calendar.DAY_OF_MONTH);
        List<String> out = new ArrayList<>(daysInMonth);
        for (int i = 0; i < daysInMonth; i++) {
            out.add(DAY_FMT.get().format(cal.getTime()));
            cal.add(Calendar.DAY_OF_MONTH, 1);
        }
        return out;
    }

    /** Every date in the calendar year containing dateStr up to Dec 31 (or today
     * if it is the current year), oldest first. */
    public static List<String> yearDates(String dateStr) {
        java.time.LocalDate d = java.time.LocalDate.parse(dateStr);
        java.time.LocalDate start = d.withDayOfYear(1);
        java.time.LocalDate end = d.with(java.time.temporal.TemporalAdjusters.lastDayOfYear());
        java.time.LocalDate today = java.time.LocalDate.parse(todayDateStr());
        if (end.isAfter(today)) end = today;
        if (end.isBefore(start)) end = start;
        List<String> out = new ArrayList<>();
        for (java.time.LocalDate cur = start; !cur.isAfter(end); cur = cur.plusDays(1)) {
            out.add(cur.toString());
        }
        return out;
    }

    public static String yearLabel(String anyDateInYear) {
        return anyDateInYear != null && anyDateInYear.length() >= 4
            ? anyDateInYear.substring(0, 4) : "";
    }

    private static Calendar dayCalendar(String dateStr) {
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0);
        try { cal.setTime(DAY_FMT.get().parse(dateStr)); } catch (Exception ignored) { /* keep today */ }
        return cal;
    }

    /** [start, end) epoch-ms bounds of the local calendar day `dateStr` --
     * the index-friendly equivalent of filtering with
     * date(col/1000,'unixepoch','localtime') = dateStr. SQLite can use
     * idx_sample_ts for `col >= ? AND col < ?`; it can't for a date()
     * expression wrapped around the column, which forces a full table scan
     * every time (measured live: ~1.2s on a 90-day/500k-row table, vs.
     * ~0.0004s for the range form -- see the 2026-09-13 session notes).
     * Every per-day query in this file should use this, not date(). */
    private static long[] dayBoundsMs(String dateStr) {
        Calendar cal = dayCalendar(dateStr);
        long startMs = cal.getTimeInMillis();
        cal.add(Calendar.DAY_OF_MONTH, 1);
        return new long[]{startMs, cal.getTimeInMillis()};
    }

    /** Cheap existence check for a calendar day, using the plain ts_ms range
     * idx_sample_ts already indexes -- unlike this class's usual
     * date(ts_ms/1000,'unixepoch','localtime') = ? filter, which SQLite can't
     * satisfy from that index and has to full-scan telemetry_sample for. */
    private static boolean hasAnyTelemetry(SQLiteDatabase db, String dateStr) {
        long[] bounds = dayBoundsMs(dateStr);
        Cursor c = db.rawQuery(
            "SELECT EXISTS(SELECT 1 FROM telemetry_sample WHERE ts_ms >= ? AND ts_ms < ?)",
            new String[]{String.valueOf(bounds[0]), String.valueOf(bounds[1])});
        try { return c.moveToFirst() && c.getInt(0) != 0; } finally { c.close(); }
    }

    private static final ThreadLocal<SimpleDateFormat> WEEK_BOUND_FMT =
        ThreadLocal.withInitial(() -> new SimpleDateFormat("d 'de' MMM", new Locale("pt", "BR")));
    private static final ThreadLocal<SimpleDateFormat> MONTH_LABEL_FMT =
        ThreadLocal.withInitial(() -> new SimpleDateFormat("MMMM 'de' yyyy", new Locale("pt", "BR")));

    private static String weekLabel(List<String> weekDates) {
        try {
            String first = WEEK_BOUND_FMT.get().format(DAY_FMT.get().parse(weekDates.get(0)));
            String last = WEEK_BOUND_FMT.get().format(DAY_FMT.get().parse(weekDates.get(weekDates.size() - 1)));
            return first + " - " + last;
        } catch (Exception e) {
            return weekDates.get(0) + " - " + weekDates.get(weekDates.size() - 1);
        }
    }

    public static String monthLabel(String anyDateInMonth) {
        String s = MONTH_LABEL_FMT.get().format(dayCalendar(anyDateInMonth).getTime());
        return s.substring(0, 1).toUpperCase(new Locale("pt", "BR")) + s.substring(1);
    }

    /** The most recent `count` calendar weeks (Monday-start), oldest first,
     * the last one containing anchorDate -- one bar per week, not one bar per
     * day of a single week (2026-09-13: "aggregate of the months: Aug, Sep,
     * Oct..." -- Week mode is the same idea one grain finer). Each entry
     * aggregates its own 7 days -- see aggregate()'s own header for why
     * that's preferred over a dedicated aggregate SQL path (daily data stays
     * the single source of truth). */
    public static List<PeriodOverview> recentWeeks(Context ctx, String anchorDate, int count) {
        List<PeriodOverview> out = new ArrayList<>(count);
        Calendar cal = dayCalendar(anchorDate);
        for (int i = count - 1; i >= 0; i--) {
            Calendar c2 = (Calendar) cal.clone();
            c2.add(Calendar.DAY_OF_MONTH, -7 * i);
            List<String> dates = weekDates(DAY_FMT.get().format(c2.getTime()));
            out.add(buildPeriodOverview(ctx, dates, weekLabel(dates)));
        }
        return out;
    }

    /** The most recent `count` calendar months, oldest first, the last one
     * containing anchorDate -- see recentWeeks()'s own comment. */
    public static List<PeriodOverview> recentMonths(Context ctx, String anchorDate, int count) {
        List<PeriodOverview> out = new ArrayList<>(count);
        Calendar cal = dayCalendar(anchorDate);
        cal.set(Calendar.DAY_OF_MONTH, 1); // avoid month-length rollover surprises (e.g. Jan 31 -> Mar 3)
        for (int i = count - 1; i >= 0; i--) {
            Calendar c2 = (Calendar) cal.clone();
            c2.add(Calendar.MONTH, -i);
            String d = DAY_FMT.get().format(c2.getTime());
            out.add(buildPeriodOverview(ctx, monthDates(d), monthLabel(d)));
        }
        return out;
    }

    /** The calendar year containing anchorDate. */
    public static PeriodOverview yearOverview(Context ctx, String anchorDate) {
        List<String> dates = yearDates(anchorDate);
        return buildPeriodOverview(ctx, dates, yearLabel(anchorDate));
    }

    private static PeriodOverview buildPeriodOverview(Context ctx, List<String> dates, String label) {
        List<DayOverview> days = new ArrayList<>(dates.size());
        for (String d : dates) days.add(getDayOverview(ctx, d));
        DayOverview total = aggregate(days, label);
        // Never on a single day: a day you charge but barely drive is too
        // noisy for this (issue #21).
        if (dates.size() > 1 && total.efficiencyKwh100km == 0) {
            applyChargeFallback(total, periodBatteryChargeKwh(ctx, dates));
        }
        return new PeriodOverview(total, days, label);
    }

    /** A period with no driving energy at all (no OBD2, no SoC estimate):
     * fill in kWh/100 km from what the charges say. batteryChargeKwh must be
     * the battery-side energy charged inside the period's exact bounds --
     * see periodBatteryChargeKwh. Pure, for tests. */
    public static void applyChargeFallback(DayOverview total, double batteryChargeKwh) {
        if (total.efficiencyKwh100km != 0) return;
        double v = DrivingConsumption.chargeBasedKwh100km(total.distanceKm, batteryChargeKwh,
            total.firstBatteryPct, total.lastBatteryPct);
        total.chargeBasedKwh100km = v;
        total.efficiencyFromCharges = v > 0;
    }

    /** Assumed AC on-board charger efficiency. AC sessions are integrated from
     * the charge port's own voltage (~240 V mains, see ChargeSession.isDcfc),
     * so their kWh is wall-side; this brings it to what reached the battery,
     * which is what the SoC term in chargeBasedKwh100km is measured in. An
     * estimate -- typical OBCs run 88-93%. DC sessions are already at pack
     * voltage and are taken as-is. */
    public static final double AC_CHARGER_EFFICIENCY = 0.90;

    /** One session's battery-side kWh that falls inside [windowStart, windowEnd):
     * split by wall-clock overlap (same overlapFraction getEnergyBalanceDays
     * uses), so a charge that runs across midnight at a period's edge is
     * shared between the two periods instead of landing whole on its start
     * day -- whose own SoC samples stop at midnight, which would otherwise
     * pair 100% of the energy with only part of the SoC rise. */
    public static double batteryKwhInWindow(long windowStart, long windowEnd,
                                     long sessionStart, long sessionEnd, double kwh, double maxChargeV) {
        return batteryKwhInWindow(windowStart, windowEnd, sessionStart, sessionEnd, kwh, maxChargeV, null);
    }

    /** Same, but when the CAN reader measured the battery side of the session
     * (charge_session.kwh_battery, CAN V x I) that number is used as it is:
     * no AC_CHARGER_EFFICIENCY guess needed. Null or <= 0 falls back to the
     * wall-side kwh with the derate. */
    public static double batteryKwhInWindow(long windowStart, long windowEnd,
                                     long sessionStart, long sessionEnd, double kwh, double maxChargeV,
                                     Double measuredBatteryKwh) {
        double share = overlapFraction(windowStart, windowEnd, sessionStart, sessionEnd);
        if (measuredBatteryKwh != null && measuredBatteryKwh > 0) return measuredBatteryKwh * share;
        if (!(kwh > 0)) return 0;
        return kwh * share * (com.geely.drivemem.state.ChargeSession.isDcfc(maxChargeV) ? 1.0 : AC_CHARGER_EFFICIENCY);
    }

    private static double periodBatteryChargeKwh(Context ctx, List<String> dates) {
        long start = dayBoundsMs(dates.get(0))[0];
        long end = dayBoundsMs(dates.get(dates.size() - 1))[1];
        boolean active = com.geely.drivemem.state.ChargeSession.isSessionActive();
        long activeId = active ? com.geely.drivemem.state.ChargeSession.activeRowId() : -1;
        double total = 0;
        try {
            SQLiteDatabase db = CarDb.get(ctx).db();
            Cursor c = db.rawQuery(
                "SELECT id, start_ms, end_ms, kwh, max_charge_v, kwh_battery FROM charge_session "
              + "WHERE start_ms < ? AND end_ms > ?",
                new String[]{String.valueOf(end), String.valueOf(start)});
            try {
                while (c.moveToNext()) {
                    if (activeId > 0 && c.getLong(0) == activeId) continue; // live copy below
                    total += batteryKwhInWindow(start, end, c.getLong(1), c.getLong(2),
                        c.isNull(3) ? 0 : c.getDouble(3), c.isNull(4) ? Double.NaN : c.getDouble(4),
                        c.isNull(5) ? null : c.getDouble(5));
                }
            } finally { c.close(); }
        } catch (Exception e) {
            android.util.Log.w("DailyStatsProvider", "period charge kWh failed: " + e);
            return 0;
        }
        if (active) {
            com.geely.drivemem.state.ChargeSession.SessionSnapshot snap =
                com.geely.drivemem.state.ChargeSession.captureSnapshot(System.currentTimeMillis());
            total += batteryKwhInWindow(start, end, snap.startWallMs, snap.endWallMs, snap.kwh, snap.maxChargeV,
                com.geely.drivemem.state.ChargeSession.currentBatteryKwh());
        }
        return total;
    }

    /** Which grain of the stats screen is being shown -- the whole reason
     * {@link #getStatsDetail} exists: the view passes one of these plus an
     * anchor date and gets back everything it needs to render, instead of
     * building date ranges or picking between per-day/per-period query
     * overloads itself. */
    public enum Granularity { DAY, WEEK, MONTH, YEAR }

    /** Everything the stats screen needs to render one period's detail cards
     * and charts, for any {@link Granularity}: the summed totals, the day(s)
     * making it up, the nav label, and the two charts that used to be
     * fetched separately by view code deciding which date(s) to pass. Day is
     * simply the one-day-long period -- not a special case -- so there is
     * exactly one path from "what period is on screen" to "what data does it
     * need," instead of one for Day and a different one for Week/Month.
     *
     * That split is what caused the 2026-09-16 bug: the Month card's speed
     * chart was fetched with the aggregate's own `.date`, which for a period
     * is a display label ("Setembro de 2026"), not a real date -- it failed
     * to parse and silently fell back to today, so "Month" quietly showed
     * one day. Centralizing the date bookkeeping here removes the chance for
     * a view to reach for the wrong field. */
    public static final class StatsDetail {
        public final PeriodOverview overview;
        public final HourlySpeedData hourly;
        public final SpeedBucket[] speedBuckets;

        StatsDetail(PeriodOverview overview, HourlySpeedData hourly, SpeedBucket[] speedBuckets) {
            this.overview = overview;
            this.hourly = hourly;
            this.speedBuckets = speedBuckets;
        }
    }

    /** The dates a period covers, oldest first -- the exact decision that used
     * to live (wrongly) in the view. Package-visible, no DB access, so the
     * 2026-09-16 bug's fix is directly testable: DAY must return exactly
     * `[anchorDate]`, never something derived from a label. */
    public static List<String> datesForGranularity(Granularity granularity, String anchorDate) {
        switch (granularity) {
            case WEEK: return weekDates(anchorDate);
            case MONTH: return monthDates(anchorDate);
            case YEAR: return yearDates(anchorDate);
            default: return java.util.Collections.singletonList(anchorDate);
        }
    }

    private static String labelForGranularity(Granularity granularity, String anchorDate, List<String> dates) {
        switch (granularity) {
            case WEEK: return weekLabel(dates);
            case MONTH: return monthLabel(anchorDate);
            case YEAR: return yearLabel(anchorDate);
            default: return formatDisplayDate(anchorDate);
        }
    }

    public static StatsDetail getStatsDetail(Context ctx, Granularity granularity, String anchorDate) {
        List<String> dates = datesForGranularity(granularity, anchorDate);
        String label = labelForGranularity(granularity, anchorDate, dates);
        PeriodOverview overview = buildPeriodOverview(ctx, dates, label);
        return new StatsDetail(overview,
                getHourlySpeedData(ctx, dates),
                getSpeedBucketEfficiency(ctx, dates));
    }

    /** Average efficiency (kWh/100km) grouped by driving speed for a day. */
    public static final class SpeedBucket {
        public final double kwh100km;   // 0 when there's no qualifying distance in this bucket
        public final double distanceKm;
        SpeedBucket(double kwh100km, double distanceKm) { this.kwh100km = kwh100km; this.distanceKm = distanceKm; }
    }

    /** Distance per hour, split into the same four speed buckets used by efficiency. */
    public static final class HourlySpeedData {
        public final double[][] km = new double[24][SpeedBuckets.COUNT];
        public double maxHourlyTotalKm;
    }

    public static HourlySpeedData getHourlySpeedData(Context ctx, String dateStr) {
        HourlySpeedData out = new HourlySpeedData();
        long[] bounds = dayBoundsMs(dateStr);
        // Gear wins whenever it's known — same reasoning as DrivingConsumption
        // .isDriving(): is_charging is derived from a car property observed
        // to latch for hours, including through a real drive (2026-09-14),
        // and excluding on it alone emptied this whole chart for the day.
        // is_charging is only the decider when gear itself is missing.
        Cursor c = CarDb.get(ctx).db().rawQuery(
                "SELECT odo_km, speed_kmh, ts_ms FROM telemetry_sample "
              + "WHERE ts_ms >= ? AND ts_ms < ? "
              + "AND " + CarDb.DRIVING_ROW_SQL + " "
              + "ORDER BY id ASC",
                new String[]{String.valueOf(bounds[0]), String.valueOf(bounds[1])});
        try {
            double previousOdo = -1;
            Calendar calendar = Calendar.getInstance();
            while (c.moveToNext()) {
                if (c.isNull(0) || c.isNull(1)) continue;
                double odo = c.getDouble(0);
                double speed = c.getDouble(1);
                if (odo <= 0 || speed < 0) continue;
                if (previousOdo >= 0 && odo >= previousOdo && odo - previousOdo < 50) {
                    calendar.setTimeInMillis(c.getLong(2));
                    int hour = calendar.get(Calendar.HOUR_OF_DAY);
                    int bucket = SpeedBuckets.of(speed);
                    out.km[hour][bucket] += odo - previousOdo;
                }
                previousOdo = odo;
            }
        } finally { c.close(); }
        for (int h = 0; h < 24; h++) {
            double total = 0;
            for (double value : out.km[h]) total += value;
            if (total > out.maxHourlyTotalKm) out.maxHourlyTotalKm = total;
        }
        return out;
    }

    /** Same hour-of-day/speed-bucket breakdown, summed across every date in
     * a Week/Month period instead of just one day -- a single date's own
     * "hour of day" doesn't mean anything once the period spans several of
     * them, but the days making it up can still be summed into one chart,
     * same shape as {@link #aggregate} does for the other daily totals. */
    public static HourlySpeedData getHourlySpeedData(Context ctx, List<String> dates) {
        HourlySpeedData out = new HourlySpeedData();
        for (String d : dates) {
            HourlySpeedData day = getHourlySpeedData(ctx, d);
            for (int h = 0; h < 24; h++)
                for (int b = 0; b < day.km[h].length; b++)
                    out.km[h][b] += day.km[h][b];
        }
        for (int h = 0; h < 24; h++) {
            double total = 0;
            for (double value : out.km[h]) total += value;
            if (total > out.maxHourlyTotalKm) out.maxHourlyTotalKm = total;
        }
        return out;
    }

    /**
     * Buckets telemetry_sample by each row's own speed_kmh (0-40 / 40-80 /
     * 80-120 / 120+), same as the day's overall efficiency: energy_spent_kwh/
     * energy_regen_kwh are already per-sample increments (see the day-total
     * energy query below), so they sum directly per bucket with no diffing.
     * Distance is NOT a per-sample increment (odo_km is cumulative), so each
     * bucket's distance is the odometer delta since the previous sample,
     * attributed to whichever bucket the CURRENT sample's speed falls into --
     * SQLite here has no window functions (see TelemetryRollup's note on
     * LAG()), so this is a sequential Java-side pass, same idea as the
     * legacy-sample piecewise integration in getDayOverview() below.
     *
     * energy_spent_kwh/energy_regen_kwh can be NULL for a stretch after the
     * telemetry service restarts (observed ~53 minutes on 2026-09-10, id
     * 2067-2269) even though odo_km/speed_kmh are already reporting fine --
     * instant_power_kw_est is populated during that stretch, though, so it is
     * integrated the same way getDayOverview() does for legacy rows. Treating
     * a NULL energy pair as zero (instead of falling back) would keep
     * crediting that distance to a bucket while starving it of energy,
     * understating that bucket's kWh/100km.
     */
    public static SpeedBucket[] getSpeedBucketEfficiency(Context ctx, String dateStr) {
        return getSpeedBucketEfficiency(ctx, dayBoundsMs(dateStr));
    }

    /** Same speed-bucket breakdown, over the full period spanned by `dates`
     * (oldest first, as returned by {@link #weekDates} / {@link #monthDates})
     * instead of a single day. `dates` is always contiguous, so unlike
     * {@link #getHourlySpeedData(Context, List)} this doesn't need a per-day
     * loop -- one range query from the first date's start to the last date's
     * end covers the whole period.
     *
     * Fixes a bug where the Week/Month cards called the single-day overload
     * with the period's aggregate DayOverview -- whose `date` is a display
     * label like "Setembro de 2026", not a real date -- which failed to
     * parse and silently fell back to today (see dayCalendar()), so the
     * chart showed only today's single day of driving under a "Month"
     * label. */
    public static SpeedBucket[] getSpeedBucketEfficiency(Context ctx, List<String> dates) {
        if (dates.isEmpty()) return getSpeedBucketEfficiency(ctx, todayDateStr());
        long startMs = dayBoundsMs(dates.get(0))[0];
        long endMs = dayBoundsMs(dates.get(dates.size() - 1))[1];
        return getSpeedBucketEfficiency(ctx, new long[]{startMs, endMs});
    }

    private static SpeedBucket[] getSpeedBucketEfficiency(Context ctx, long[] bounds) {
        SQLiteDatabase db = CarDb.get(ctx).db();
        DrivingConsumption totals = queryDrivingConsumption(db,
            "ts_ms >= ? AND ts_ms < ?",
            new String[]{String.valueOf(bounds[0]), String.valueOf(bounds[1])});

        SpeedBucket[] out = new SpeedBucket[SpeedBuckets.COUNT];
        for (int i = 0; i < SpeedBuckets.COUNT; i++) {
            double kwh100 = DrivingConsumption.per100km(
                totals.spent[i], totals.regen[i], totals.distance[i]);
            out[i] = new SpeedBucket(kwh100, totals.distance[i]);
        }
        return out;
    }

    /** One calendar day's driving energy (while not charging) plus any AC/DC
     * charging apportioned to it, for the rolling energy-balance chart. */
    public static final class DayEnergyBalance {
        public final String date;   // 'YYYY-MM-DD'
        public double spentKwh, regenKwh, acKwh, dcKwh;
        public EnergySource energySource = EnergySource.NO_DATA;
        DayEnergyBalance(String date) { this.date = date; }
    }

    /** Rolling calendar-day energy balance for the last `days` days ending
     * `days`-1 ago (i.e. yesterday for days=30) -- same window ChargeStatsView
     * used to build itself, moved here. Charging sessions are apportioned
     * across the calendar days their wall-clock start/end overlaps, same as
     * before; only the per-day driving-energy query changed.
     *
     * That query used to be `date(ts_ms/1000,'unixepoch','localtime') = ?`,
     * run once per day in a loop. SQLite can't use idx_sample_ts for a date()
     * expression wrapped around the column -- see dayBoundsMs()'s own comment
     * above -- so this was a full table scan of telemetry_sample, paid `days`
     * times (30, by ChargeStatsView's own call), on every chart render.
     * Rewritten to the same indexed `ts_ms >= ? AND ts_ms < ?` range form
     * every other per-day query in this file already uses. */
    public static List<DayEnergyBalance> getEnergyBalanceDays(
            Context ctx, List<com.geely.drivemem.state.ChargeSession.Summary> sessions, int days) {
        List<DayEnergyBalance> out = new ArrayList<>(days);
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(firstBalanceDayStart(System.currentTimeMillis(), days));

        SQLiteDatabase db = CarDb.get(ctx).db();
        for (int i = 0; i < days; i++) {
            long start = cal.getTimeInMillis();
            cal.add(Calendar.DAY_OF_MONTH, 1);
            long end = cal.getTimeInMillis();

            DayEnergyBalance item = new DayEnergyBalance(DAY_FMT.get().format(new Date(start)));
            Cursor c = db.rawQuery(
                "SELECT COALESCE(SUM(energy_spent_kwh),0), COALESCE(SUM(energy_regen_kwh),0), "
              // battery_temp_c is OBD2-exclusive (see CarDb's v22 migration
              // comment) -- checked directly here, not just via the stored
              // energy_measured flag, so a row wrongly flagged "estimated" by
              // a live-path bug reads correctly on every query, not only for
              // rows a one-time migration happened to reach.
              + "       SUM(CASE WHEN " + CarDb.MEASURED_ROW_SQL + " THEN 1 ELSE 0 END), "
              + "       SUM(CASE WHEN " + CarDb.ESTIMATED_ENERGY_ROW_SQL + " THEN 1 ELSE 0 END) "
              + "FROM telemetry_sample WHERE ts_ms >= ? AND ts_ms < ? "
              + "AND (is_charging IS NULL OR is_charging = 0)",
                new String[]{String.valueOf(start), String.valueOf(end)});
            try {
                if (c.moveToFirst()) {
                    item.spentKwh = c.getDouble(0); item.regenKwh = c.getDouble(1);
                    item.energySource = EnergySource.resolve(c.getLong(2), c.getLong(3));
                }
            } finally { c.close(); }

            for (com.geely.drivemem.state.ChargeSession.Summary s : sessions) {
                double share = overlapFraction(start, end, s.startWallMs, s.endWallMs);
                if (s.isDcfc()) item.dcKwh += s.kwh * share;
                else item.acKwh += s.kwh * share;
            }
            out.add(item);
        }
        return out;
    }

    /**
     * Midnight that starts the first of the {@code days} chart days, so that
     * the LAST one is today. It used to start one day earlier and end
     * yesterday: an overnight charge that ended this morning showed only its
     * evening share, and today's driving and charging were missing until
     * tomorrow (seen 2026-11-17: 32.6 kWh from 21:04 to 07:00, the chart
     * showed ~9.5 kWh on the 16th and nothing for the 17th).
     */
    public static long firstBalanceDayStart(long nowMs, int days) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(nowMs);
        cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0);
        cal.add(Calendar.DAY_OF_MONTH, -(days - 1));
        return cal.getTimeInMillis();
    }

    /** Fraction of a charge session's wall-clock duration that falls within
     * [dayStart, dayEnd) -- how getEnergyBalanceDays splits one session's kWh
     * across the calendar days it spans. 0 for a session with no overlap, or
     * one with zero/negative duration (can't take a fraction of nothing). */
    public static double overlapFraction(long dayStart, long dayEnd, long sessionStart, long sessionEnd) {
        if (sessionEnd <= sessionStart) return 0;
        long overlapStart = Math.max(dayStart, sessionStart);
        long overlapEnd = Math.min(dayEnd, sessionEnd);
        if (overlapEnd <= overlapStart) return 0;
        return (overlapEnd - overlapStart) / (double) (sessionEnd - sessionStart);
    }

    /** Reads every row in the interval so a Park or charging row can reset legacy
     * integration. Filtering those rows in SQL would incorrectly bridge energy
     * across short parked gaps. Zero-speed rows in a driving gear remain included. */
    static DrivingConsumption queryDrivingConsumption(SQLiteDatabase db, String where,
                                                       String[] args) {
        return DrivingConsumption.fromSamples(db, where, args);
    }

    public static String todayDateStr() {
        return DAY_FMT.get().format(new Date());
    }

    /** Every calendar day from `from` to today (inclusive), oldest first,
     * for the stats navigator: km and charge count per day, 0 for a day with
     * no record at all. See StatsCalendar for why every day is listed. */
    public static List<StatsCalendar.Cell> getCalendarDays(Context ctx, java.time.LocalDate from) {
        SQLiteDatabase db = CarDb.get(ctx).db();
        java.util.Map<String, double[]> rows = new java.util.HashMap<>();

        // 1. Frozen days (TelemetryRollup).
        Cursor c1 = db.rawQuery(
            "SELECT date, MAX(0, last_odo_km - first_odo_km), charge_count FROM daily_stat "
          + "WHERE date >= ?", new String[]{from.toString()});
        try {
            while (c1.moveToNext()) {
                rows.put(c1.getString(0), new double[]{c1.getDouble(1), c1.getInt(2)});
            }
        } finally { c1.close(); }

        // 2. Days not frozen yet (today, maybe yesterday): km from the samples,
        // charges from charge_session. Bounded to the last week, as before, so
        // the GROUP BY never walks the whole 90-day table.
        long recentCutoffMs = dayBoundsMs(todayDateStr())[0] - 7L * 24 * 3600 * 1000;
        String[] recentArgs = new String[]{String.valueOf(recentCutoffMs)};
        Cursor c2 = db.rawQuery(
            "SELECT grp.day, MAX(0, last.odo_km - first.odo_km) AS km FROM "
          + "(SELECT date(ts_ms/1000,'unixepoch','localtime') AS day, "
          + "        MIN(id) AS first_id, MAX(id) AS last_id "
          + " FROM telemetry_sample WHERE odo_km > 0 AND ts_ms >= ? GROUP BY day) grp "
          + "JOIN telemetry_sample first ON first.id = grp.first_id "
          + "JOIN telemetry_sample last ON last.id = grp.last_id", recentArgs);
        try {
            while (c2.moveToNext()) {
                if (!rows.containsKey(c2.getString(0))) {
                    rows.put(c2.getString(0), new double[]{c2.getDouble(1), 0});
                }
            }
        } finally { c2.close(); }
        // Charges over the whole grid, for AC/DC: daily_stat only keeps a
        // count. charge_session is small (one row per charge), so the full
        // window is cheap. A day is DC when any of its charges peaked above
        // the DC voltage cut (ChargeSession.isDcfc); no voltage = not DC.
        long fromMs = dayBoundsMs(from.toString())[0];
        Cursor c3 = db.rawQuery(
            "SELECT date(start_ms/1000,'unixepoch','localtime') AS day, COUNT(*), MAX(max_charge_v) "
          + "FROM charge_session WHERE start_ms >= ? GROUP BY day", new String[]{String.valueOf(fromMs)});
        try {
            while (c3.moveToNext()) {
                boolean dc = !c3.isNull(2)
                    && com.geely.drivemem.state.ChargeSession.isDcfc(c3.getDouble(2));
                double[] r = rows.get(c3.getString(0));
                if (r == null) {
                    rows.put(c3.getString(0), new double[]{0, c3.getInt(1), dc ? 1 : 0});
                } else {
                    if (r[1] == 0) r[1] = c3.getInt(1);
                    if (dc) rows.put(c3.getString(0), new double[]{r[0], r[1], 1});
                }
            }
        } finally { c3.close(); }

        // 3. Today's km from the live odometer, when the car is on.
        String today = todayDateStr();
        long[] todayBounds = dayBoundsMs(today);
        Cursor todayFirstC = db.rawQuery(
            "SELECT odo_km FROM telemetry_sample WHERE ts_ms >= ? AND ts_ms < ? "
          + "  AND odo_km > 0 ORDER BY id ASC LIMIT 1",
            new String[]{String.valueOf(todayBounds[0]), String.valueOf(todayBounds[1])});
        try {
            if (todayFirstC.moveToFirst()) {
                double firstOdo = todayFirstC.getDouble(0);
                com.geely.drivemem.car.CarActor.Reading odoR = com.geely.drivemem.car.CarActor.get(ctx).get("telemetry.odometer");
                if (odoR.status == com.geely.drivemem.car.CarActor.Reading.Status.OK && odoR.value instanceof Number) {
                    double liveOdo = ((Number) odoR.value).doubleValue();
                    if (liveOdo >= firstOdo) {
                        double[] r = rows.get(today);
                        rows.put(today, new double[]{liveOdo - firstOdo, r == null ? 0 : r[1],
                                                     r != null && r.length > 2 ? r[2] : 0});
                    }
                }
            }
        } finally { todayFirstC.close(); }

        return StatsCalendar.fill(rows, from, java.time.LocalDate.parse(today));
    }

    /** The oldest day with any record, or null when there is none. */
    public static java.time.LocalDate firstRecordedDay(Context ctx) {
        SQLiteDatabase db = CarDb.get(ctx).db();
        Cursor c = db.rawQuery("SELECT MIN(date) FROM daily_stat", null);
        try {
            if (c.moveToFirst() && !c.isNull(0)) return java.time.LocalDate.parse(c.getString(0));
        } finally { c.close(); }
        return null;
    }

    /** Returns the comprehensive overview and session log for a selected day. */
    /** Parses a daily_stat.energy_source value, tolerant of null/unrecognized
     * (older rows frozen before this column existed). */
    private static EnergySource parseEnergySource(String s) {
        if (s == null) return EnergySource.NO_DATA;
        try { return EnergySource.valueOf(s); }
        catch (IllegalArgumentException e) { return EnergySource.NO_DATA; }
    }

    /** Parses a trip.energy_source value ("OBD_MEASURED"/"MIXED"/"SOC_ESTIMATED",
     * a different vocabulary from daily_stat's plain enum names -- see
     * TripSession.finalizeTrip()). Null covers legacy pre-v19 trips, which
     * predate any estimate mechanism and were always fully measured. */
    private static EnergySource parseTripEnergySource(String s) {
        if ("SOC_ESTIMATED".equals(s)) return EnergySource.ESTIMATED;
        if ("MIXED".equals(s)) return EnergySource.MIXED;
        return EnergySource.MEASURED;
    }

    public static DayOverview getDayOverview(Context ctx, String dateStr) {
        SQLiteDatabase db = CarDb.get(ctx).db();
        String displayDate = formatDisplayDate(dateStr);

        double distKm = 0;
        double dischargeKwh = 0;
        double regenKwh = 0;
        double netKwh = 0;
        double ascentDPlus = 0, descentDMinus = 0;
        int firstBatt = -1, lastBatt = -1, minBatt = -1, maxBatt = -1;
        double drivingMin = 0, avgSpeed = 0, avgTemp = 0;
        int chargeCount = 0; double chargeKwh = 0; double chargeCost = 0;
        EnergySource daySource = EnergySource.NO_DATA;
        long movingMs = -1;

        String today = todayDateStr();
        boolean isToday = dateStr.equals(today);
        // Week/Month ask for every day of the period, future days too; those
        // must not be kept as "empty" (they showed 0 km once they happened).
        boolean frozen = StatsCalendar.isFrozen(
            java.time.LocalDate.parse(dateStr), java.time.LocalDate.parse(today));

        if (!isToday) {
            DayOverview cached = DAY_CACHE.get(dateStr);
            if (cached != null) return cached;
        }

        // Check if precomputed in daily_stat (only for past frozen days)
        boolean foundInStat = false;
        if (!isToday) {
            Cursor c = db.rawQuery(
                "SELECT first_odo_km, last_odo_km, first_battery_pct, last_battery_pct, "
              + "       min_battery_pct, max_battery_pct, avg_speed_kmh, avg_temp_c, "
              + "       ascent_m, descent_m, driving_minutes, charge_count, charge_kwh, "
              + "       discharge_kwh, regen_kwh, net_kwh, charge_cost, energy_source, moving_ms "
              + "FROM daily_stat WHERE date = ?", new String[]{dateStr});
            try {
                if (c.moveToFirst()) {
                    foundInStat = true;
                    distKm = Math.max(0, c.getDouble(1) - c.getDouble(0));
                    firstBatt = c.isNull(2) ? -1 : c.getInt(2);
                    lastBatt = c.isNull(3) ? -1 : c.getInt(3);
                    minBatt = c.isNull(4) ? -1 : c.getInt(4);
                    maxBatt = c.isNull(5) ? -1 : c.getInt(5);
                    avgSpeed = c.getDouble(6);
                    avgTemp = c.getDouble(7);
                    ascentDPlus = c.getDouble(8);
                    descentDMinus = c.getDouble(9);
                    drivingMin = c.getDouble(10);
                    chargeCount = c.getInt(11);
                    chargeKwh = c.getDouble(12);
                    dischargeKwh = c.getDouble(13);
                    regenKwh = c.isNull(14) ? 0 : c.getDouble(14);
                    netKwh = c.isNull(15) ? (dischargeKwh - regenKwh) : c.getDouble(15);
                    chargeCost = c.getDouble(16);
                    daySource = parseEnergySource(c.isNull(17) ? null : c.getString(17));
                    if (!c.isNull(18)) movingMs = c.getLong(18);
                }
            } finally { c.close(); }
        }

        // A day with zero telemetry rows can't have any distance, battery
        // reading, trip, or charge either (every one of those is sampled
        // into telemetry_sample too, including while charging) -- so once
        // this cheap, INDEXED (idx_sample_ts) check comes back empty, skip
        // straight past the ~8 date()-filtered queries below entirely. Those
        // filter on date(ts_ms/1000,'unixepoch','localtime'), an expression
        // SQLite can't use idx_sample_ts for, so each one is a full table
        // scan -- fine once for Day mode's single date, ruinous once
        // Week/Month (recentWeeks/recentMonths) call this for every day of
        // an 8-week or 12-month window, most of which predate the car
        // having any data at all (found live: this was "basically halting
        // the app" on switching to Week/Month, 2026-09-13).
        if (!foundInStat && !isToday && !hasAnyTelemetry(db, dateStr)) {
            DayOverview empty = new DayOverview(dateStr, displayDate, 0, 0, 0, 0,
                0, 0, 0, 0, -1, -1, -1, -1, 0, 0, 0, 0, 0, new ArrayList<>());
            if (frozen) DAY_CACHE.put(dateStr, empty);
            return empty;
        }

        // If today or unfrozen, compute on the fly
        if (!foundInStat) {
            long[] bounds = dayBoundsMs(dateStr);
            String boundStart = String.valueOf(bounds[0]), boundEnd = String.valueOf(bounds[1]);

            // Distance & battery
            double firstOdo = -1;
            Cursor odoC = db.rawQuery(
                "SELECT first.odo_km, last.odo_km, first.battery_pct, last.battery_pct FROM "
              + "(SELECT MIN(id) as first_id, MAX(id) as last_id FROM telemetry_sample "
              + " WHERE ts_ms >= ? AND ts_ms < ? AND odo_km > 0) grp "
              + "JOIN telemetry_sample first ON first.id = grp.first_id "
              + "JOIN telemetry_sample last ON last.id = grp.last_id",
                new String[]{boundStart, boundEnd});
            try {
                if (odoC.moveToFirst()) {
                    firstOdo = odoC.isNull(0) ? -1 : odoC.getDouble(0);
                    distKm = Math.max(0, odoC.getDouble(1) - odoC.getDouble(0));
                    firstBatt = odoC.isNull(2) ? -1 : odoC.getInt(2);
                    lastBatt = odoC.isNull(3) ? -1 : odoC.getInt(3);
                }
            } finally { odoC.close(); }

            if (isToday) {
                com.geely.drivemem.car.CarActor.Reading odoR = com.geely.drivemem.car.CarActor.get(ctx).get("telemetry.odometer");
                if (odoR.status == com.geely.drivemem.car.CarActor.Reading.Status.OK && odoR.value instanceof Number) {
                    double liveOdo = ((Number) odoR.value).doubleValue();
                    if (firstOdo >= 0 && liveOdo >= firstOdo) {
                        distKm = liveOdo - firstOdo;
                    }
                }
                com.geely.drivemem.car.CarActor.Reading battR = com.geely.drivemem.car.CarActor.get(ctx).get("telemetry.battery");
                if (battR.status == com.geely.drivemem.car.CarActor.Reading.Status.OK && battR.value instanceof Integer) {
                    int liveBatt = (Integer) battR.value;
                    if (firstBatt < 0) firstBatt = liveBatt;
                    lastBatt = liveBatt;
                }
            }

            Cursor minMaxC = db.rawQuery(
                "SELECT MIN(battery_pct), MAX(battery_pct), AVG(outside_temp_c) "
              + "FROM telemetry_sample WHERE ts_ms >= ? AND ts_ms < ?",
                new String[]{boundStart, boundEnd});
            try {
                if (minMaxC.moveToFirst()) {
                    minBatt = minMaxC.isNull(0) ? -1 : minMaxC.getInt(0);
                    maxBatt = minMaxC.isNull(1) ? -1 : minMaxC.getInt(1);
                    avgTemp = minMaxC.isNull(2) ? 0 : minMaxC.getDouble(2);
                }
            } finally { minMaxC.close(); }

            if (isToday) {
                if (lastBatt >= 0) {
                    if (minBatt < 0 || lastBatt < minBatt) minBatt = lastBatt;
                    if (maxBatt < 0 || lastBatt > maxBatt) maxBatt = lastBatt;
                }
                com.geely.drivemem.car.CarActor.Reading tempR = com.geely.drivemem.car.CarActor.get(ctx).get("telemetry.outside_temp");
                if (tempR.status == com.geely.drivemem.car.CarActor.Reading.Status.OK && tempR.value instanceof Number) {
                    double liveTemp = ((Number) tempR.value).doubleValue();
                    if (avgTemp == 0) avgTemp = liveTemp;
                }
            }

            Cursor tripC = db.rawQuery(
                "SELECT COALESCE(SUM(ascent_m),0), COALESCE(SUM(descent_m),0), "
              + "       COALESCE(SUM(end_ms - start_ms),0) FROM trip "
              + "WHERE start_ms >= ? AND start_ms < ? AND end_ms IS NOT NULL",
                new String[]{boundStart, boundEnd});
            try {
                if (tripC.moveToFirst()) {
                    ascentDPlus = tripC.getDouble(0);
                    descentDMinus = tripC.getDouble(1);
                    drivingMin = tripC.getDouble(2) / 60000.0;
                }
            } finally { tripC.close(); }

            if (isToday && com.geely.drivemem.state.TripSession.isTripActive()) {
                ascentDPlus += com.geely.drivemem.state.TripSession.getActiveTripAscentM();
                descentDMinus += com.geely.drivemem.state.TripSession.getActiveTripDescentM();
                long activeTripMs = System.currentTimeMillis() - com.geely.drivemem.state.TripSession.getActiveTripStartMs();
                if (activeTripMs > 0) {
                    drivingMin += (activeTripMs / 60000.0);
                }
            }

            // Avg speed = distance over driving duration, not a per-sample
            // average -- sampling gaps and idle jitter don't skew it.
            avgSpeed = drivingMin > 0 ? distKm / (drivingMin / 60.0) : 0;

            long activeId = com.geely.drivemem.state.ChargeSession.activeRowId();
            boolean excludeActive = activeId > 0 && com.geely.drivemem.state.ChargeSession.isCharging();
            String activeFilter = excludeActive ? " AND id != ?" : "";
            String[] chArgs = excludeActive
                ? new String[]{boundStart, boundEnd, String.valueOf(activeId)}
                : new String[]{boundStart, boundEnd};
            Cursor chC = db.rawQuery(
                "SELECT COUNT(*), COALESCE(SUM(kwh),0), COALESCE(SUM(cost),0) FROM charge_session "
              + "WHERE start_ms >= ? AND start_ms < ?" + activeFilter, chArgs);
            try {
                if (chC.moveToFirst()) {
                    chargeCount = chC.getInt(0);
                    chargeKwh = chC.getDouble(1);
                    chargeCost = chC.getDouble(2);
                }
            } finally { chC.close(); }

            if (isToday && com.geely.drivemem.state.ChargeSession.isCharging()) {
                chargeCount += 1;
                chargeKwh += com.geely.drivemem.state.ChargeSession.currentKwh();
            }

            // Read all rows so Park and charging samples reset legacy integration.
            // Driving-gear samples at 0 km/h remain included for stopped traffic.
            DrivingConsumption energy = queryDrivingConsumption(db,
                "ts_ms >= ? AND ts_ms < ?", new String[]{boundStart, boundEnd});
            dischargeKwh = energy.totalSpent;
            regenKwh = energy.totalRegen;
            netKwh = dischargeKwh - regenKwh;
            daySource = energy.energySource();
        } // end if (!foundInStat)

        double efficiencyKwh100km = DrivingConsumption.efficiencyKwh100km(distKm, dischargeKwh, regenKwh);
        double netElevation = ascentDPlus - descentDMinus;

        // Fetch ABRP-style sessions (trips & charges)
        List<DaySession> sessions = queryDaySessions(ctx, db, dateStr);

        DayOverview ov = new DayOverview(dateStr, displayDate, distKm, dischargeKwh, regenKwh, netKwh,
                efficiencyKwh100km, ascentDPlus, descentDMinus, netElevation, firstBatt, lastBatt,
                minBatt, maxBatt, drivingMin, avgSpeed, avgTemp, chargeCount, chargeKwh, sessions);
        ov.chargeCost = chargeCost;
        ov.energySource = daySource;

        // Trivial point lookup against raw telemetry_sample -- works for both
        // today and already-frozen days, since freezing only summarizes into
        // daily_stat, it never deletes the raw rows (pruning is 90 days out,
        // see TelemetryRollup, far past the 14-day window this screen shows).
        // Runs even for an already-frozen day (unlike everything above,
        // which foundInStat skips), so this was the one full-scan Week/Month
        // paid on every single day of its window even after that skip.
        // The highest height that is not a GPS jump (AltitudeGate): a plain
        // MAX showed a 933 m spike, taken at 0 km/h, as the day's top.
        long[] altBounds = dayBoundsMs(dateStr);
        Cursor altC = db.rawQuery(
            "SELECT altitude_m, odo_km FROM telemetry_sample "
          + "WHERE ts_ms >= ? AND ts_ms < ? AND altitude_m IS NOT NULL ORDER BY ts_ms",
            new String[]{String.valueOf(altBounds[0]), String.valueOf(altBounds[1])});
        try {
            int n = altC.getCount();
            double[] alts = new double[n], odos = new double[n];
            for (int i = 0; altC.moveToNext(); i++) {
                alts[i] = altC.getDouble(0);
                odos[i] = altC.isNull(1) ? Double.NaN : altC.getDouble(1);
            }
            double top = AltitudeGate.maxHeight(alts, odos,
                com.geely.drivemem.state.TripSession.ALTITUDE_NOISE_M);
            if (!Double.isNaN(top)) ov.maxAltitudeM = top;
        } finally { altC.close(); }

        // Not stored yet (today, a day frozen before v35): from the samples,
        // which are indexed on ts_ms. -1 when they are gone too.
        if (movingMs < 0) movingMs = MovingTime.ofRange(db, altBounds[0], altBounds[1]);
        if (movingMs >= 0) {
            ov.movingMinutes = movingMs / 60000.0;
            ov.movingKm = distKm;
        }
        ov.usedPct = BatteryUse.ofDay(db, dateStr, altBounds[0], altBounds[1], firstBatt, lastBatt);

        if (frozen) DAY_CACHE.put(dateStr, ov);
        return ov;
    }

    /** The still-open trip's live stats right now, or null if not currently driving
     * (parked, no active trip, or in Valet). Same accounting queryDaySessions' own
     * in-progress branch used to inline, so the home-screen journey card and the
     * daily-stats "session in progress" row can never disagree. */
    public static DriveSession getActiveDriveSession(Context ctx, SQLiteDatabase db) {
        if (!com.geely.drivemem.state.TripSession.isTripActive()
                || com.geely.drivemem.state.ValetSession.isActive(ctx)) {
            return null;
        }
        long startMs = com.geely.drivemem.state.TripSession.getActiveTripStartMs();
        long startSampleId = com.geely.drivemem.state.TripSession.getActiveTripStartSampleId();
        double odoStart = com.geely.drivemem.state.TripSession.getActiveTripStartOdoKm();
        int socStart = com.geely.drivemem.state.TripSession.getActiveTripStartSoc();

        if (odoStart < 0 || socStart < 0) {
            if (startSampleId > 0) {
                Cursor sc = db.rawQuery(
                    "SELECT odo_km, battery_pct FROM telemetry_sample WHERE id = ?",
                    new String[]{String.valueOf(startSampleId)});
                try {
                    if (sc.moveToFirst()) {
                        if (odoStart < 0 && !sc.isNull(0)) odoStart = sc.getDouble(0);
                        if (socStart < 0 && !sc.isNull(1)) socStart = sc.getInt(1);
                    }
                } finally { sc.close(); }
            }
            if ((odoStart < 0 || socStart < 0) && startMs > 0) {
                Cursor sc = db.rawQuery(
                    "SELECT odo_km, battery_pct FROM telemetry_sample WHERE ts_ms >= ? ORDER BY id ASC LIMIT 1",
                    new String[]{String.valueOf(startMs)});
                try {
                    if (sc.moveToFirst()) {
                        if (odoStart < 0 && !sc.isNull(0)) odoStart = sc.getDouble(0);
                        if (socStart < 0 && !sc.isNull(1)) socStart = sc.getInt(1);
                    }
                } finally { sc.close(); }
            }
        }

        double odoEnd = -1;
        int socEnd = -1;
        com.geely.drivemem.car.CarActor.Reading odoR = com.geely.drivemem.car.CarActor.get(ctx).get("telemetry.odometer");
        if (odoR.status == com.geely.drivemem.car.CarActor.Reading.Status.OK && odoR.value instanceof Number) {
            odoEnd = ((Number) odoR.value).doubleValue();
        }
        com.geely.drivemem.car.CarActor.Reading battR = com.geely.drivemem.car.CarActor.get(ctx).get("telemetry.battery");
        if (battR.status == com.geely.drivemem.car.CarActor.Reading.Status.OK && battR.value instanceof Integer) {
            socEnd = (Integer) battR.value;
        }

        if (odoEnd < 0 || socEnd < 0) {
            Cursor lastC = db.rawQuery(
                "SELECT odo_km, battery_pct FROM telemetry_sample ORDER BY id DESC LIMIT 1", null);
            try {
                if (lastC.moveToFirst()) {
                    if (odoEnd < 0 && !lastC.isNull(0)) odoEnd = lastC.getDouble(0);
                    if (socEnd < 0 && !lastC.isNull(1)) socEnd = lastC.getInt(1);
                }
            } finally { lastC.close(); }
        }

        double distanceKm = (odoStart > 0 && odoEnd >= odoStart) ? (odoEnd - odoStart) : 0;
        double ascent = com.geely.drivemem.state.TripSession.getActiveTripAscentM();
        double descent = com.geely.drivemem.state.TripSession.getActiveTripDescentM();
        // Recompute from timestamped rows instead of EnergyIntegrator's live
        // trip accumulator. The trip remains open during the Park grace period,
        // while its displayed driving energy must stop immediately in Park.
        DrivingConsumption activeEnergy = queryDrivingConsumption(db,
            "ts_ms >= ?", new String[]{String.valueOf(startMs)});
        double spent = activeEnergy.totalSpent;
        double regen = activeEnergy.totalRegen;
        double net = spent - regen;
        double eff = DrivingConsumption.efficiencyKwh100km(distanceKm, spent, regen);

        // endMs = 0 indicates active session ("em andamento")
        DriveSession ds = new DriveSession(0, startMs, 0, distanceKm, socStart, socEnd,
                ascent, descent, regen, spent, net, eff, activeEnergy.energySource());
        ds.odoStartKm = odoStart;
        ds.odoEndKm = odoEnd;
        // Where the energy went so far: the live trip split, the same numbers
        // the trip will save when it ends, scaled to this net like a saved one.
        EnergyIntegrator.TripSnapshot live = EnergyIntegrator.currentTrip();
        if (live.splitValid && ds.energySource != EnergySource.ESTIMATED) {
            ds.split = EnergySplit.of(net, live.canNetKwh, live.driveSpentKwh, live.driveRegenKwh,
                live.climateRawKwh, live.climateOnSeconds, live.fanKwh);
        }
        return ds;
    }

    /** Convenience overload for callers without an already-open db handle. */
    public static DriveSession getActiveDriveSession(Context ctx) {
        return getActiveDriveSession(ctx, CarDb.get(ctx).db());
    }

    /** Every trip of all time, oldest first, with the same per-trip numbers
     * the daily timeline shows (energy recomputed from samples, Valet trips
     * left out). For the CSV export: one query per trip, so call it off the
     * UI thread. */
    public static List<DriveSession> readAllTrips(Context ctx) {
        List<DriveSession> out = new ArrayList<>();
        queryRawTrips(CarDb.get(ctx).db(), 0, Long.MAX_VALUE, out);
        return out;
    }

    /** The trips that START in [fromMs, toMs), oldest first, as the stats
     * page shows them: with the hand-made joins and splits of trip_edit
     * (issue #210, TripEdits). The trip rows are read from a wider window
     * when a join or a split reaches outside this one, so a trip joined
     * across midnight shows once, on the day it starts. */
    private static void queryTrips(SQLiteDatabase db, long fromMs, long toMs, List<? super DriveSession> out) {
        List<TripEdits.Join> joins = new ArrayList<>();
        long qFrom = fromMs, qTo = toMs;
        try (Cursor jc = db.rawQuery("SELECT id, start_ms, end_ms FROM trip_edit "
                + "WHERE kind = ? AND start_ms < ? AND end_ms >= ?",
                new String[]{TripEdits.KIND_JOIN, String.valueOf(toMs), String.valueOf(fromMs)})) {
            while (jc.moveToNext()) {
                TripEdits.Join j = new TripEdits.Join(jc.getLong(0), jc.getLong(1), jc.getLong(2));
                joins.add(j);
                qFrom = Math.min(qFrom, j.startMs);
                qTo = Math.max(qTo, j.endMs == Long.MAX_VALUE ? j.endMs : j.endMs + 1);
            }
        } catch (Throwable e) {
            // No trip_edit table (a db not yet upgraded): trips as recorded.
            joins.clear();
        }
        // A part that starts in the window can belong to a trip that started
        // before it.
        try (Cursor cc = db.rawQuery("SELECT MIN(t.start_ms) FROM trip_edit e JOIN trip t ON t.id = e.trip_id "
                + "WHERE e.kind = ? AND e.end_ms >= ? AND e.end_ms < ?",
                new String[]{TripEdits.KIND_CUT, String.valueOf(qFrom), String.valueOf(qTo)})) {
            if (cc.moveToFirst() && !cc.isNull(0)) qFrom = Math.min(qFrom, cc.getLong(0));
        } catch (Throwable ignored) {}

        List<DriveSession> raw = new ArrayList<>();
        queryRawTrips(db, qFrom, qTo, raw);

        java.util.Map<Long, List<long[]>> cuts = new java.util.HashMap<>();
        if (!raw.isEmpty()) {
            try (Cursor cc = db.rawQuery("SELECT trip_id, start_ms, end_ms FROM trip_edit "
                    + "WHERE kind = ? AND start_ms >= ? AND start_ms < ?",
                    new String[]{TripEdits.KIND_CUT, String.valueOf(raw.get(0).startMs), String.valueOf(qTo)})) {
                while (cc.moveToNext()) {
                    cuts.computeIfAbsent(cc.getLong(0), k -> new ArrayList<>())
                        .add(new long[]{cc.getLong(1), cc.getLong(2)});
                }
            } catch (Throwable ignored) {}
        }
        List<DriveSession> shown = new ArrayList<>();
        for (DriveSession t : raw) {
            List<long[]> tc = cuts.get(t.tripId);
            if (tc == null || t.endMs <= t.startMs) { shown.add(t); continue; }
            List<long[]> w = TripEdits.windows(t.startMs, t.endMs, tc);
            if (w.size() < 2) { shown.add(t); continue; }
            List<DriveSession> parts = cutParts(db, t, w);
            if (parts == null) shown.add(t); else shown.addAll(parts);
        }
        shown = TripEdits.applyJoins(shown, joins);
        for (DriveSession t : shown) {
            if (t.startMs >= fromMs && t.startMs < toMs) out.add(t);
        }
    }

    /** The parts of one recorded trip split at windows (TripEdits.windows),
     * or null when a reading at a cut is missing (then the trip shows
     * whole). Odometer and battery come from the 30 s samples at each cut,
     * looked for inside the trip only; km, energy and climb from the samples
     * inside each part, capped at what is left, and the last part gets the
     * rest. So the parts always add up to the trip. CAN's split follows each
     * part's share of the energy used (TripEdits.shares); a toll goes to the
     * part it falls in, a stop's tolls to the part before it. */
    private static List<DriveSession> cutParts(SQLiteDatabase db, DriveSession t, List<long[]> w) {
        int n = w.size();
        boolean est = t.energySource == EnergySource.ESTIMATED;
        double[] odoS = new double[n], odoE = new double[n];
        int[] socS = new int[n], socE = new int[n];
        for (int i = 0; i < n; i++) {
            odoS[i] = i == 0 ? t.odoStartKm : sampleAt(db, "odo_km", w.get(i)[0], true, t.startMs, t.endMs);
            odoE[i] = i == n - 1 ? t.odoEndKm : sampleAt(db, "odo_km", w.get(i)[1], false, t.startMs, t.endMs);
            socS[i] = i == 0 ? t.socStart : (int) Math.round(sampleAt(db, "battery_pct", w.get(i)[0], true, t.startMs, t.endMs));
            socE[i] = i == n - 1 ? t.socEnd : (int) Math.round(sampleAt(db, "battery_pct", w.get(i)[1], false, t.startMs, t.endMs));
            if ((i > 0 && !(odoS[i] > 0)) || (i < n - 1 && !(odoE[i] > 0))) return null;
        }
        double[] km = new double[n], spent = new double[n], regen = new double[n];
        double[] up = new double[n], down = new double[n];
        double kmLeft = t.distanceKm, spentLeft = t.spentKwh, regenLeft = t.regenKwh;
        double upLeft = t.ascentDPlusM, downLeft = t.descentDMinusM;
        for (int i = 0; i < n - 1; i++) {
            long s = w.get(i)[0], e = w.get(i)[1];
            km[i] = Math.min(Math.max(0, odoE[i] - odoS[i]), Math.max(0, kmLeft));
            if (!est) {
                DrivingConsumption energy = queryDrivingConsumption(db, "ts_ms BETWEEN ? AND ?",
                    new String[]{String.valueOf(s), String.valueOf(e)});
                spent[i] = Math.min(Math.max(0, energy.totalSpent), Math.max(0, spentLeft));
                regen[i] = Math.min(Math.max(0, energy.totalRegen), Math.max(0, regenLeft));
            }
            double[] ad = climb(db, s, e, t.startMs);
            up[i] = Math.min(ad[0], Math.max(0, upLeft));
            down[i] = Math.min(ad[1], Math.max(0, downLeft));
            kmLeft -= km[i]; spentLeft -= spent[i]; regenLeft -= regen[i];
            upLeft -= up[i]; downLeft -= down[i];
        }
        km[n - 1] = Math.max(0, kmLeft);
        spent[n - 1] = Math.max(0, spentLeft);
        regen[n - 1] = Math.max(0, regenLeft);
        up[n - 1] = Math.max(0, upLeft);
        down[n - 1] = Math.max(0, downLeft);

        // An estimated trip has one net and no spent: shared by km.
        double[] kmShare = TripEdits.shares(km, t.distanceKm);
        boolean bySpent = t.spentKwh > 0.01;
        double[] splitShare = TripEdits.shares(bySpent ? spent : km, bySpent ? t.spentKwh : t.distanceKm);

        List<DriveSession> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            long s = w.get(i)[0], e = w.get(i)[1];
            double net = est ? t.energyKwh * kmShare[i] : spent[i] - regen[i];
            double eff = est ? (km[i] > 0.2 ? Math.max(0, net) * 100 / km[i] : 0)
                             : DrivingConsumption.efficiencyKwh100km(km[i], spent[i], regen[i]);
            DriveSession p = new DriveSession(t.tripId, s, e, km[i], socS[i] < 0 ? -1 : socS[i],
                socE[i] < 0 ? -1 : socE[i], up[i], down[i], regen[i], spent[i], net, eff, t.energySource);
            p.odoStartKm = odoS[i];
            p.odoEndKm = odoE[i];
            p.cutTripId = t.tripId;
            if (t.split != null) p.split = t.split.scaled(splitShare[i]);
            // Half-open, so a toll is never in two parts: up to the next
            // part's start; the last part to the trip's end.
            long tollTo = i < n - 1 ? w.get(i + 1)[0] - 1 : t.endMs;
            long tollFrom = i == 0 ? t.startMs : s;
            int[] tolls = tollsIn(db, t.tripId, tollFrom, tollTo);
            p.tollCount = tolls[0];
            p.tollUnpriced = tolls[1];
            p.tollCost = tollCostIn(db, t.tripId, tollFrom, tollTo);
            out.add(p);
        }
        return out;
    }

    /** A sample column at a cut: the first reading at or after ms (after =
     * true, a part's start) or the last at or before it, looked for in
     * [lo, hi] only (the trip), so old pruned samples never lend another
     * day's reading; -1 when none. */
    private static double sampleAt(SQLiteDatabase db, String col, long ms, boolean after, long lo, long hi) {
        String sql = "SELECT " + col + " FROM telemetry_sample WHERE " + col + " IS NOT NULL "
            + "AND ts_ms BETWEEN ? AND ? AND ts_ms "
            + (after ? ">= ? ORDER BY ts_ms ASC" : "<= ? ORDER BY ts_ms DESC") + " LIMIT 1";
        try (Cursor c = db.rawQuery(sql, new String[]{String.valueOf(lo), String.valueOf(hi), String.valueOf(ms)})) {
            return c.moveToFirst() ? c.getDouble(0) : -1;
        } catch (Throwable e) { return -1; }
    }

    /** Climb and descent of [fromMs, toMs], the way TripSession counts a trip. */
    private static double[] climb(SQLiteDatabase db, long fromMs, long toMs, long tripStartMs) {
        List<Object[]> rows = new ArrayList<>();
        try (Cursor c = db.rawQuery("SELECT gear, altitude_m, odo_km, ts_ms FROM telemetry_sample "
                + "WHERE ts_ms BETWEEN ? AND ? ORDER BY ts_ms",
                new String[]{String.valueOf(fromMs), String.valueOf(toMs)})) {
            while (c.moveToNext()) {
                rows.add(new Object[]{c.isNull(0) ? null : c.getInt(0), c.isNull(1) ? null : c.getDouble(1),
                    c.isNull(2) ? null : c.getDouble(2), c.getLong(3)});
            }
        } catch (Throwable e) { return new double[]{0, 0}; }
        return com.geely.drivemem.state.TripSession.replayAscentDescent(
            rows.toArray(new Object[0][]), tripStartMs);
    }

    /** {count, unpriced} of one trip's toll passages in [fromMs, toMs]. */
    private static int[] tollsIn(SQLiteDatabase db, long tripId, long fromMs, long toMs) {
        try (Cursor c = db.rawQuery("SELECT COUNT(*), SUM(CASE WHEN cost IS NULL THEN 1 ELSE 0 END) "
                + "FROM toll_passage WHERE dismissed = 0 AND trip_id = ? AND ts_ms BETWEEN ? AND ?",
                new String[]{String.valueOf(tripId), String.valueOf(fromMs), String.valueOf(toMs)})) {
            return c.moveToFirst() ? new int[]{c.getInt(0), c.isNull(1) ? 0 : c.getInt(1)} : new int[]{0, 0};
        } catch (Throwable e) { return new int[]{0, 0}; }
    }

    private static double tollCostIn(SQLiteDatabase db, long tripId, long fromMs, long toMs) {
        try (Cursor c = db.rawQuery("SELECT COALESCE(SUM(CASE WHEN cost > 0 THEN cost ELSE 0 END), 0) "
                + "FROM toll_passage WHERE dismissed = 0 AND trip_id = ? AND ts_ms BETWEEN ? AND ?",
                new String[]{String.valueOf(tripId), String.valueOf(fromMs), String.valueOf(toMs)})) {
            return c.moveToFirst() ? c.getDouble(0) : 0;
        } catch (Throwable e) { return 0; }
    }

    // Completed and open trips that START in [fromMs, toMs), oldest first,
    // as recorded (no joins or splits).
    private static void queryRawTrips(SQLiteDatabase db, long fromMs, long toMs, List<? super DriveSession> out) {
        Cursor tc = db.rawQuery(
            "SELECT t.id, t.start_ms, t.end_ms, t.ascent_m, t.descent_m, t.regen_kwh, "
          + "       s1.odo_km, s2.odo_km, s1.battery_pct, s2.battery_pct, "
          + "       t.spent_kwh, t.net_kwh, t.energy_source, t.estimated_net_kwh, "
          + "       t.can_net_kwh, t.drive_spent_kwh, t.drive_regen_kwh, t.climate_raw_kwh, t.climate_on_s, "
          + "       t.fan_kwh FROM trip t "
          + "LEFT JOIN telemetry_sample s1 ON t.start_sample_id = s1.id "
          + "LEFT JOIN telemetry_sample s2 ON t.end_sample_id = s2.id "
          + "WHERE t.start_ms >= ? AND t.start_ms < ? "
          + "AND NOT " + TRIP_IN_VALET_SQL + " "
          + "ORDER BY t.start_ms ASC", new String[]{String.valueOf(fromMs), String.valueOf(toMs)});
        try {
            while (tc.moveToNext()) {
                long id = tc.getLong(0);
                long startMs = tc.getLong(1);
                long endMs = tc.isNull(2) ? 0 : tc.getLong(2);
                double ascent = tc.getDouble(3);
                double descent = tc.getDouble(4);
                double regen = tc.isNull(5) ? 0 : tc.getDouble(5);
                double odoStart = tc.isNull(6) ? -1 : tc.getDouble(6);
                double odoEnd = tc.isNull(7) ? -1 : tc.getDouble(7);
                int socStart = tc.isNull(8) ? -1 : tc.getInt(8);
                int socEnd = tc.isNull(9) ? -1 : tc.getInt(9);
                EnergySource tripSource = parseTripEnergySource(tc.isNull(12) ? null : tc.getString(12));
                double storedEstimate = tc.isNull(13) ? Double.NaN : tc.getDouble(13);
                // trip.spent_kwh is NOT used for display — always recompute from
                // telemetry_sample so every trip is consistent regardless of era:
                //   • Legacy trips (pre-v8): spent_kwh = NULL, energy only in instant_power_kw_est
                //   • Modern trips: spent_kwh populated, but may be a partial sum if trips were
                //     manually merged (one leg NULL + one leg non-NULL → only partial kwh stored)
                // Recomputing from raw samples handles all cases uniformly.
                // Gear=P (4) excluded: parked standby during a trip window is not driving energy.
                double tripSpent = 0, tripNet = 0;
                double distanceKm = (odoStart > 0 && odoEnd >= odoStart) ? (odoEnd - odoStart) : 0;

                if (tripSource == EnergySource.ESTIMATED && Double.isFinite(storedEstimate)) {
                    tripNet = storedEstimate;
                    tripSpent = 0;
                    regen = 0;
                } else if (endMs > startMs) {
                    DrivingConsumption energy = queryDrivingConsumption(db,
                        "ts_ms BETWEEN ? AND ?",
                        new String[]{String.valueOf(startMs), String.valueOf(endMs)});
                    tripSpent = energy.totalSpent;
                    regen = energy.totalRegen;
                    tripNet = tripSpent - regen;
                }

                double eff = tripSource == EnergySource.ESTIMATED
                    ? (distanceKm > 0.2 ? Math.max(0, tripNet) * 100 / distanceKm : 0)
                    : DrivingConsumption.efficiencyKwh100km(distanceKm, tripSpent, regen);
                DriveSession ds = new DriveSession(id, startMs, endMs, distanceKm, socStart, socEnd,
                        ascent, descent, regen, tripSpent, tripNet, eff, tripSource);
                ds.odoStartKm = odoStart;
                ds.odoEndKm = odoEnd;
                if (!tc.isNull(14) && tripSource != EnergySource.ESTIMATED) {
                    ds.split = EnergySplit.of(tripNet, tc.getDouble(14), d(tc, 15), d(tc, 16), d(tc, 17),
                        d(tc, 18), d(tc, 19));
                }
                out.add(ds);
            }
        } finally { tc.close(); }
        if (!out.isEmpty()) {
            List<Long> tids = new ArrayList<>(out.size());
            for (Object o : out) {
                if (o instanceof DriveSession && ((DriveSession) o).tripId > 0) {
                    tids.add(((DriveSession) o).tripId);
                }
            }
            java.util.Map<Long, com.geely.drivemem.state.TollTracker.TripSummary> tolls =
                com.geely.drivemem.state.TollTracker.summariesForTrips(db, tids);
            for (Object o : out) {
                if (!(o instanceof DriveSession)) continue;
                DriveSession ds = (DriveSession) o;
                com.geely.drivemem.state.TollTracker.TripSummary ts = tolls.get(ds.tripId);
                if (ts != null) {
                    ds.tollCount = ts.count;
                    ds.tollCost = ts.totalCost;
                    ds.tollUnpriced = ts.unpricedCount;
                }
            }
        }
    }

    private static double d(Cursor c, int i) { return c.isNull(i) ? 0 : c.getDouble(i); }

    /** The split summed over the measured trips in `sessions`, for the
     * Sankey: {motor out, climate, other, km, battery, motor regen} kWh.
     * km is what those trips covered (the right divisor for Wh/km, since
     * older trips have no split). battery + motor regen = motor out +
     * climate + other. Null when none has one. */
    public static double[] splitTotals(List<? extends DaySession> sessions) {
        double out = 0, climate = 0, other = 0, km = 0, battery = 0, regen = 0;
        boolean any = false;
        List<DriveSession> trips = new ArrayList<>();
        for (DaySession s : sessions) {
            if (!(s instanceof DriveSession)) continue;
            DriveSession t = (DriveSession) s;
            // A joined trip with a member CAN did not measure has no split
            // of its own: its measured members still count.
            if (t.split == null && t.isJoined()) trips.addAll(t.members); else trips.add(t);
        }
        for (DriveSession t : trips) {
            if (t.split == null) continue;
            any = true;
            out += t.split.motorOutKwh;
            climate += t.split.climateKwh;
            other += t.split.otherKwh;
            km += t.distanceKm;
            battery += t.split.batteryKwh();
            regen += t.split.motorRegenKwh;
        }
        return any ? new double[]{out, climate, other, km, battery, regen} : null;
    }

    private static List<DaySession> queryDaySessions(Context ctx, SQLiteDatabase db, String dateStr) {
        List<DaySession> out = new ArrayList<>();
        long[] bounds = dayBoundsMs(dateStr);
        String boundStart = String.valueOf(bounds[0]), boundEnd = String.valueOf(bounds[1]);

        // 1. Driving trips
        queryTrips(db, bounds[0], bounds[1], out);

        // 2. Active in-progress trip (if driving today)
        String today = todayDateStr();
        if (dateStr.equals(today)) {
            DriveSession active = getActiveDriveSession(ctx, db);
            if (active != null) out.add(active);
        }

        // 3. Explicit Valet intervals. Their original trips remain in the DB,
        // but the daily timeline presents the interval as one session.
        // "Started on or before this day AND (still open OR ended on or
        // after this day)" -- date(start_ms)<=dateStr is start_ms before
        // this day's exclusive end; date(end_ms)>=dateStr is end_ms at/after
        // this day's start. Same overlap test, index-friendly form.
        Cursor vc = db.rawQuery(
            "SELECT id, start_ms, end_ms, start_odo_km, end_odo_km, max_speed_kmh, max_power_kw, start_soc, end_soc, "
          + "driver_score, road_score, road_bumps, hard_brakes, hard_accels, hard_corners "
          + "FROM valet_session WHERE start_ms < ? "
          + "AND (end_ms IS NULL OR end_ms >= ?) ORDER BY start_ms ASC",
            new String[]{boundEnd, boundStart});
        try {
            while (vc.moveToNext()) {
                double startOdo = vc.isNull(3) ? -1 : vc.getDouble(3);
                double endOdo = vc.isNull(4) ? -1 : vc.getDouble(4);
                double distance = startOdo >= 0 && endOdo >= startOdo ? endOdo - startOdo : 0;
                out.add(new ValetSessionItem(vc.getLong(0), vc.getLong(1), vc.isNull(2) ? 0 : vc.getLong(2), distance,
                    vc.isNull(5) ? 0 : vc.getDouble(5), vc.isNull(6) ? null : vc.getDouble(6),
                    vc.isNull(7) ? -1 : vc.getInt(7), vc.isNull(8) ? -1 : vc.getInt(8),
                    vc.isNull(9) ? null : vc.getInt(9), vc.isNull(10) ? null : vc.getInt(10),
                    vc.isNull(11) ? null : vc.getInt(11), vc.isNull(12) ? null : vc.getInt(12),
                    vc.isNull(13) ? null : vc.getInt(13), vc.isNull(14) ? null : vc.getInt(14)));
            }
        } finally { vc.close(); }

        // 4. Charges
        long activeId = com.geely.drivemem.state.ChargeSession.activeRowId();
        boolean excludeActive = activeId > 0 && com.geely.drivemem.state.ChargeSession.isCharging();
        String activeFilter = excludeActive ? " AND c.id != ? " : "";
        String[] ccArgs = excludeActive
            ? new String[]{boundStart, boundEnd, String.valueOf(activeId)}
            : new String[]{boundStart, boundEnd};
        Cursor cc = db.rawQuery(
            "SELECT c.id, c.start_ms, c.end_ms, c.soc_start, c.soc_end, c.kwh, c.avg_power_w, "
          + "       c.max_charge_v, c.cost, c.odo_start_km FROM charge_session c "
          + "LEFT JOIN telemetry_sample s1 ON c.start_sample_id = s1.id "
          + "WHERE c.start_ms >= ? AND c.start_ms < ?" + activeFilter
          + "ORDER BY c.start_ms ASC", ccArgs);
        try {
            while (cc.moveToNext()) {
                long id = cc.getLong(0);
                long startMs = cc.getLong(1);
                long endMs = cc.getLong(2);
                int socStart = cc.getInt(3);
                int socEnd = cc.getInt(4);
                double kwh = cc.getDouble(5);
                double avgPowerKw = cc.getDouble(6) / 1000.0;
                Float v = cc.isNull(7) ? null : cc.getFloat(7);
                boolean isDcfc = v != null && com.geely.drivemem.state.ChargeSession.isDcfc(v);
                Double cost = cc.isNull(8) ? null : cc.getDouble(8);
                ChargeSessionItem item = new ChargeSessionItem(id, startMs, endMs, socStart, socEnd, kwh, avgPowerKw, isDcfc, cost);
                item.odoKm = cc.isNull(9) ? -1 : cc.getDouble(9);
                out.add(item);
            }
        } finally { cc.close(); }

        // 5. Active in-progress charge (if charging today)
        if (dateStr.equals(today) && com.geely.drivemem.state.ChargeSession.isCharging()) {
            long startMs = com.geely.drivemem.state.ChargeSession.currentStartWallMs();
            int socStart = com.geely.drivemem.state.ChargeSession.currentSocStart();
            int socEnd = com.geely.drivemem.state.ChargeSession.currentSocEnd();
            double kwh = com.geely.drivemem.state.ChargeSession.currentKwh();
            long durMs = System.currentTimeMillis() - startMs;
            double avgPowerKw = (durMs > 0) ? (kwh / (durMs / 3_600_000.0)) : 0.0;
            Float v = null;
            com.geely.drivemem.car.CarActor.Reading vR = com.geely.drivemem.car.CarActor.get(ctx).get("telemetry.charge_v");
            if (vR.status == com.geely.drivemem.car.CarActor.Reading.Status.OK && vR.value instanceof Float) {
                v = (Float) vR.value;
            }
            boolean isDcfc = v != null && com.geely.drivemem.state.ChargeSession.isDcfc(v);
            ChargeSessionItem item = new ChargeSessionItem(0, startMs, 0, socStart, socEnd, kwh, avgPowerKw, isDcfc);
            item.odoKm = com.geely.drivemem.state.ChargeSession.currentOdoStart();
            out.add(item);
        }

        // Sort interleaved sessions chronologically
        out.sort((a, b) -> Long.compare(a.startMs, b.startMs));
        return out;
    }

    private static String formatDisplayDate(String dateStr) {
        try {
            String s = DISPLAY_DAY_FMT.get().format(DAY_FMT.get().parse(dateStr));
            if (s.length() > 0) return Character.toUpperCase(s.charAt(0)) + s.substring(1);
            return s;
        } catch (Exception e) { return dateStr; }
    }

    private static String formatDuration(long startMs, long endMs) {
        long s = Math.max(0, (endMs - startMs) / 1000);
        long h = s / 3600, m = (s % 3600) / 60;
        if (h > 0) return h + "h " + (m < 10 ? "0" : "") + m + "m";
        return m + "m";
    }

    private DailyStatsProvider() {}
}
