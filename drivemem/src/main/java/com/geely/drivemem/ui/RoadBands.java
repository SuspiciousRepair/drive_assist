package com.geely.drivemem.ui;

import com.geely.drivemem.sensors.DriveScorer;
import com.geely.drivemem.util.Style;

/** The road-score colours of a trip's route and height chart: each route
 * point gets the road score of its stretch (DriveScorer.pointRoadScore),
 * in four bands, green for a smooth road to red for a rough one. A point
 * with no motion-sensor data is grey. */
final class RoadBands {
    private RoadBands() {}

    /** Limits of "100 - road score", rising, so band 0 is the best road
     * (RouteGeometry.band). */
    static final double[] LIMITS = {20, 40, 60};

    /** Road score of each band, best first. */
    static final String[] LABELS = {"80–100", "60–80", "40–60", "0–40"};

    /** One colour per band, then the "no data" grey. Call after Style.load. */
    static int[] colors() {
        return Style.LIGHT
                ? new int[]{0xFF15803D, 0xFFA16207, 0xFFC2410C, 0xFFB91C1C, Style.TEXT_DIM}
                : new int[]{0xFF4ADE80, 0xFFFACC15, 0xFFFB923C, 0xFFF87171, Style.TEXT_DIM};
    }

    /** "100 - road score" of each point; NaN where the point has no
     * roughness (rms is NaN). Null when no point has any: the trip cannot
     * be coloured by road. */
    static double[] values(double[] rms, double[] peak, double[] speedKmh) {
        double[] v = new double[rms.length];
        boolean any = false;
        for (int i = 0; i < v.length; i++) {
            if (Double.isNaN(rms[i])) { v[i] = Double.NaN; continue; }
            double pk = Double.isNaN(peak[i]) ? 0 : peak[i];
            v[i] = 100 - DriveScorer.pointRoadScore(rms[i], pk, speedKmh[i]);
            any = true;
        }
        return any ? v : null;
    }
}
