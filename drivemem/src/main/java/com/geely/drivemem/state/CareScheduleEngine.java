package com.geely.drivemem.state;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-JVM maintenance due-status engine extracted from {@link CarDiary}.
 * Has no Android runtime dependencies so unit tests and companion tools can run directly.
 */
public final class CareScheduleEngine {
    private static final double MS_PER_DAY = 86_400_000.0;

    private CareScheduleEngine() {}

    /** Computes due status for every enabled tracked category. */
    public static List<CarDiary.DueStatus> computeDueStatuses(
            List<CarDiary.Entry> entries,
            Double currentOdoKm,
            long nowMs,
            Double currentOutTempC,
            CarDiary.ScheduleConfig config) {
        CarDiary.ScheduleConfig cfg =
            config != null ? config : CarDiary.ScheduleConfig.defaults();
        Map<CarDiary.Category, CarDiary.Entry> latestByCat = new HashMap<>();
        Map<CarDiary.Category, CarDiary.Entry> postponedByCat = new HashMap<>();
        if (entries != null) {
            for (CarDiary.Entry e : entries) {
                if (e.parentId != null) {
                    continue;
                }
                if (e.category == CarDiary.Category.COOLANT && CarDiary.isTopUp(e.metaJson)) {
                    continue;
                }
                if (CarDiary.isPostponed(e.metaJson)) {
                    considerLatest(postponedByCat, e.category, e);
                    continue;
                }
                considerLatest(latestByCat, e.category, e);
                if (e.category == CarDiary.Category.SERVICE) {
                    for (CarDiary.Category bundled : CarDiary.parseBundled(e.metaJson)) {
                        considerLatest(latestByCat, bundled, e);
                    }
                }
            }
        }

        List<CarDiary.DueStatus> out = new ArrayList<>();
        for (CarDiary.Category cat : CarDiary.Category.values()) {
            boolean owner = cfg.extras.containsKey(cat) && !cat.hasInterval();
            if (!cat.userPickable || (!cat.hasInterval() && !owner)) {
                continue;
            }
            Double kmLimit = cfg.kmInterval(cat);
            Integer dayLimit = cfg.dayInterval(cat);
            if (kmLimit == null && dayLimit == null) {
                continue;
            }

            CarDiary.Entry last = latestByCat.get(cat);
            if (last == null) {
                Double kmSince = (currentOdoKm != null && currentOdoKm > 0)
                    ? Math.max(0.0, currentOdoKm - cfg.pickupKm) : null;
                boolean byTime = cfg.pickupMs > 0 && cfg.pickupMs <= nowMs
                    && dayLimit != null && dayLimit >= CarDiary.PICKUP_MIN_INTERVAL_DAYS;
                if (byTime) {
                    Double kmRem = (kmLimit != null && kmSince != null) ? (kmLimit - kmSince) : null;
                    int daysSince = (int) Math.floor((nowMs - cfg.pickupMs) / MS_PER_DAY);
                    int daysRem = dayLimit - daysSince;
                    boolean overdue = (kmRem != null && kmRem <= 0.0) || daysRem <= 0;
                    boolean soon = !overdue && ((kmRem != null && kmRem <= kmLimit * 0.10)
                        || daysRem <= Math.max(3, (int) Math.round(dayLimit * 0.10)));
                    out.add(new CarDiary.DueStatus(cat, null, kmSince, kmRem, daysSince, daysRem,
                        overdue, soon, false));
                } else if (kmSince != null && kmLimit != null && kmSince < kmLimit) {
                    double kmRem = kmLimit - kmSince;
                    boolean soonKm = kmRem <= kmLimit * 0.10;
                    out.add(new CarDiary.DueStatus(cat, null, kmSince, kmRem, null, null,
                        false, soonKm, false));
                } else {
                    out.add(new CarDiary.DueStatus(cat, null, null, null, null, null,
                        false, false, false));
                }
                continue;
            }

            Double lastOdo = CarDiary.odoForReminder(last.odoKm, last.estOdoKm, currentOdoKm);
            Double kmSince = (currentOdoKm != null && lastOdo != null)
                ? (currentOdoKm - lastOdo) : null;
            Double kmRem = (kmLimit != null && kmSince != null)
                ? (kmLimit - kmSince) : null;

            int daysSince = (int) Math.max(0, Math.floor((nowMs - last.tsMs) / MS_PER_DAY));
            Integer daysRem = dayLimit != null ? (dayLimit - daysSince) : null;
            Long validUntil = CarDiary.parseValidUntilMs(last.metaJson);
            if (daysRem != null && validUntil != null && validUntil > last.tsMs) {
                daysRem = (int) Math.ceil((validUntil - nowMs) / MS_PER_DAY);
            }

            boolean overdueKm = kmRem != null && kmRem <= 0.0;
            boolean overdueTime = daysRem != null && daysRem <= 0;
            boolean overdue = overdueKm || overdueTime;

            boolean soonKm = !overdue && kmLimit != null && kmRem != null
                && kmRem <= kmLimit * 0.10;
            boolean soonTime = !overdue && dayLimit != null && daysRem != null
                && daysRem <= Math.max(3, (int) Math.round(dayLimit * 0.10));

            boolean coldSnap = cfg.coldSnapEnabled && cat == CarDiary.Category.TIRE_PRESSURE
                && !overdue
                && currentOutTempC != null && last.outsideTempC != null
                && (last.outsideTempC - currentOutTempC) >= CarDiary.COLD_SNAP_DROP_C;

            out.add(new CarDiary.DueStatus(cat, last, kmSince, kmRem, daysSince, daysRem,
                overdue, soonKm || soonTime || coldSnap, coldSnap));
        }

        for (int i = 0; i < out.size(); i++) {
            CarDiary.DueStatus d = out.get(i);
            CarDiary.Entry p = postponedByCat.get(d.category);
            if (p != null && (d.lastEntry == null || d.lastEntry.tsMs < p.tsMs)) {
                d = postponed(d, p, currentOdoKm, nowMs,
                    cfg.kmInterval(d.category), cfg.dayInterval(d.category));
                out.set(i, d);
            }
            d.ownerScheduled = cfg.extras.containsKey(d.category) && !d.category.hasInterval();
        }
        return out;
    }

    /** Computes the due status of a postponed item from its target km/date. */
    public static CarDiary.DueStatus postponed(
            CarDiary.DueStatus base,
            CarDiary.Entry p,
            Double currentOdoKm,
            long nowMs,
            Double kmLimit,
            Integer dayLimit) {
        Double untilKm = CarDiary.parsePostponedKm(p.metaJson);
        Long untilDay = CarDiary.parsePostponedDay(p.metaJson);
        Double kmRem = (untilKm != null && currentOdoKm != null) ? (untilKm - currentOdoKm) : null;
        Integer daysRem = null;
        if (untilDay != null) {
            long untilMs = LocalDate.ofEpochDay(untilDay)
                .atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
            daysRem = (int) Math.ceil((untilMs - nowMs) / MS_PER_DAY);
        }
        if (kmRem == null && daysRem == null) {
            return base;
        }
        boolean overdue = (kmRem != null && kmRem <= 0.0) || (daysRem != null && daysRem <= 0);
        double soonKm = kmLimit != null ? kmLimit * 0.10 : 1_000.0;
        int soonDays = dayLimit != null ? Math.max(3, (int) Math.round(dayLimit * 0.10)) : 14;
        boolean soon = !overdue && ((kmRem != null && kmRem <= soonKm)
            || (daysRem != null && daysRem <= soonDays));
        CarDiary.DueStatus d = new CarDiary.DueStatus(base.category, base.lastEntry,
            base.kmSinceLast, kmRem, base.daysSinceLast, daysRem, overdue, soon, false);
        d.postponedBy = p;
        return d;
    }

    /** Estimated days until due combining calendar and odometer pace. */
    public static double estimatedDaysUntilDue(CarDiary.DueStatus d, double avgDailyKm) {
        if (d == null) {
            return Double.POSITIVE_INFINITY;
        }
        double pace = Math.max(1.0, avgDailyKm);
        double est = Double.POSITIVE_INFINITY;
        if (d.daysRemaining != null) {
            est = Math.min(est, d.daysRemaining.doubleValue());
        }
        if (d.kmRemaining != null) {
            est = Math.min(est, d.kmRemaining / pace);
        }
        if (d.coldSnapNudge && est > 2.0) {
            est = 2.0;
        }
        return est;
    }

    /** Picks the single most urgent schedule item. */
    public static CarDiary.DueStatus mostUrgent(List<CarDiary.DueStatus> list, double avgDailyKm) {
        if (list == null || list.isEmpty()) {
            return null;
        }
        CarDiary.DueStatus best = null;
        double bestDays = Double.POSITIVE_INFINITY;
        for (CarDiary.DueStatus d : list) {
            if (!isScheduleCandidate(d)) {
                continue;
            }
            double est = estimatedDaysUntilDue(d, avgDailyKm);
            if (Double.isInfinite(est)) {
                continue;
            }
            if (best == null || est < bestDays) {
                best = d;
                bestDays = est;
            }
        }
        return best;
    }

    /** Selects up to {@code limit} schedule rows ordered by urgency. */
    public static List<CarDiary.DueStatus> scheduleRows(
            List<CarDiary.DueStatus> all,
            double avgDailyKm,
            int limit) {
        if (all == null || all.isEmpty()) {
            return Collections.emptyList();
        }
        List<CarDiary.DueStatus> candidates = new ArrayList<>();
        for (CarDiary.DueStatus d : all) {
            if (isScheduleCandidate(d)) {
                candidates.add(d);
            }
        }
        candidates.sort((a, b) -> {
            double da = estimatedDaysUntilDue(a, avgDailyKm);
            double db = estimatedDaysUntilDue(b, avgDailyKm);
            int cmp = Double.compare(da, db);
            if (cmp != 0) {
                return cmp;
            }
            return Integer.compare(coreRank(a.category), coreRank(b.category));
        });
        if (candidates.size() <= limit) {
            return candidates;
        }
        return new ArrayList<>(candidates.subList(0, limit));
    }

    private static boolean isScheduleCandidate(CarDiary.DueStatus d) {
        return d.lastEntry != null || d.overdue || d.dueSoon || d.ownerScheduled
            || coreRank(d.category) < CarDiary.SCHEDULE_CORE.length;
    }

    private static int coreRank(CarDiary.Category c) {
        for (int i = 0; i < CarDiary.SCHEDULE_CORE.length; i++) {
            if (CarDiary.SCHEDULE_CORE[i] == c) {
                return i;
            }
        }
        return CarDiary.SCHEDULE_CORE.length;
    }

    private static void considerLatest(Map<CarDiary.Category, CarDiary.Entry> map,
                                       CarDiary.Category cat,
                                       CarDiary.Entry e) {
        if (cat == null) {
            return;
        }
        CarDiary.Entry prev = map.get(cat);
        if (prev == null || e.tsMs > prev.tsMs) {
            map.put(cat, e);
        }
    }
}
