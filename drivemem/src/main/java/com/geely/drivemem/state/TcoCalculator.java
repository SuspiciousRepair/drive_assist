package com.geely.drivemem.state;

import java.util.List;

/**
 * Pure-JVM Total Cost of Ownership calculator extracted from {@link CarDiary}.
 */
public final class TcoCalculator {
    private static final double MS_PER_DAY = 86_400_000.0;

    private TcoCalculator() {}

    /** Computes an entry's prorated or one-off cost contribution within a time window. */
    public static double entryCostForWindow(
            CarDiary.Entry e,
            long periodStartMs,
            long periodEndInclMs,
            long winStartMs,
            long winEndMs,
            boolean allTime) {
        if (e == null || e.parentId != null || e.cost == null || e.cost <= 0.0) {
            return 0.0;
        }
        int covDays = e.category != null ? e.category.coverageDays : 0;
        if (covDays > 0) {
            if (winEndMs <= winStartMs) {
                return 0.0;
            }
            long covStart = e.tsMs;
            long covEnd = CarDiary.coverageEndMs(e);
            double spanMs = covEnd - covStart;
            long ovStart = Math.max(covStart, winStartMs);
            long ovEnd = Math.min(covEnd, winEndMs);
            double overlapMs = Math.max(0L, ovEnd - ovStart);
            if (e.tsMs >= winStartMs && e.tsMs <= winEndMs && overlapMs < MS_PER_DAY) {
                overlapMs = Math.min(MS_PER_DAY, winEndMs - winStartMs);
            }
            if (overlapMs <= 0.0) {
                return 0.0;
            }
            return e.cost * Math.min(1.0, overlapMs / spanMs);
        }
        if (allTime) {
            return e.cost;
        }
        return (e.tsMs >= periodStartMs && e.tsMs <= periodEndInclMs) ? e.cost : 0.0;
    }

    /** Computes TCO over a window using the window itself as period bounds and zero auto-road cost. */
    public static CarDiary.TcoSummary computeTco(
            double chargeCost,
            List<CarDiary.Entry> entries,
            double trackedKm,
            long winStartMs,
            long winEndMs,
            boolean allTime) {
        return computeTco(chargeCost, entries, trackedKm, winStartMs, winEndMs,
            winStartMs, winEndMs, allTime);
    }

    /** Computes TCO with explicit period bounds and zero auto-road cost. */
    public static CarDiary.TcoSummary computeTco(
            double chargeCost,
            List<CarDiary.Entry> entries,
            double trackedKm,
            long periodStartMs,
            long periodEndInclMs,
            long winStartMs,
            long winEndMs,
            boolean allTime) {
        return computeTco(chargeCost, 0.0, entries, trackedKm, periodStartMs, periodEndInclMs,
            winStartMs, winEndMs, allTime);
    }

    /** Computes 4-bucket TCO across charges, automated road fees, and diary entries. */
    public static CarDiary.TcoSummary computeTco(
            double chargeCost,
            double autoTollCost,
            List<CarDiary.Entry> entries,
            double trackedKm,
            long periodStartMs,
            long periodEndInclMs,
            long winStartMs,
            long winEndMs,
            boolean allTime) {
        double maint = 0.0;
        double road = Math.max(0.0, autoTollCost);
        double bureau = 0.0;
        boolean prorated = false;
        if (entries != null) {
            for (CarDiary.Entry e : entries) {
                double contrib = entryCostForWindow(e, periodStartMs, periodEndInclMs,
                    winStartMs, winEndMs, allTime);
                if (contrib <= 0.0) {
                    continue;
                }
                if (e.category != null && e.category.coverageDays > 0 && contrib < e.cost - 0.01) {
                    prorated = true;
                }
                if (e.category != null && e.category.isBureaucracy()) {
                    bureau += contrib;
                } else if (e.category != null && e.category.isRoad()) {
                    road += contrib;
                } else {
                    maint += contrib;
                }
            }
        }
        return CarDiary.TcoSummary.compute(chargeCost, maint, road, bureau, trackedKm, prorated);
    }
}
