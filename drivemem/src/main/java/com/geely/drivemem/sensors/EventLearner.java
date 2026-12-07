package com.geely.drivemem.sensors;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** Pure-Java, interpretable on-device pattern learner for IMU / CAN motion events.
 *
 * Uses normalized 13-feature Gaussian-weighted k-NN over driver-labeled ground truth
 * layered on top of the physics baseline, with hard physical safety guardrails that
 * can never be overridden toward a benign class.
 *
 * Designed for small sample regimes (activates at {@link #MIN_SAMPLES_TO_ACTIVATE}
 * labeled events), fast inference (< 0.2 ms for hundreds of examples), and full
 * interpretability via per-class feature prototypes. */
public final class EventLearner {

    /** Minimum driver-labeled events before the learner activates. */
    public static final int MIN_SAMPLES_TO_ACTIVATE = 6;
    /** Minimum weighted-vote confidence required to override the physics baseline. */
    public static final float MIN_CONFIDENCE = 0.60f;
    /** Hard physical safety guardrail: peak G at or above this is never downgraded to benign. */
    public static final float HARD_IMPACT_GUARDRAIL_G = 1.60f;
    /** Sharp horizontal spike guardrail (above dry-tyre limit with high jerk and narrow pulse). */
    public static final float SHARP_HORIZ_GUARDRAIL_G = 1.25f;
    public static final float SHARP_LON_GUARDRAIL_JERK_GS = 18.0f;

    public static final int FEATURE_DIM = 13;
    private static final int K_NEIGHBORS = 5;
    private static final float KERNEL_SIGMA = 1.60f;
    private static final float MAX_NEIGHBOR_DIST = 3.20f;
    private static final float PRIOR_MASS = 0.25f;

    /** One labeled training example with its precomputed normalized vector. */
    public static final class Example {
        public final SensorEvent.Features features;
        public final SensorEvent.UserLabel label;
        public final long tsMs;
        final float[] vec;

        public Example(SensorEvent.Features features, SensorEvent.UserLabel label, long tsMs) {
            this.features = features;
            this.label = label;
            this.tsMs = tsMs;
            this.vec = toNormalizedVector(features);
        }
    }

    /** Classification output from the learner or physics-plus-learner resolver. */
    public static final class Prediction {
        public final SensorEvent.UserLabel userLabel;
        public final SensorEvent.PredictedLabel predictedLabel;
        public final float confidence;
        public final int matchedNeighbors;
        public final float nearestDist;
        public final boolean usedLearner;
        public final boolean guardrailEnforced;

        public Prediction(SensorEvent.UserLabel userLabel, SensorEvent.PredictedLabel predictedLabel,
                          float confidence, int matchedNeighbors, float nearestDist,
                          boolean usedLearner, boolean guardrailEnforced) {
            this.userLabel = userLabel;
            this.predictedLabel = predictedLabel;
            this.confidence = confidence;
            this.matchedNeighbors = matchedNeighbors;
            this.nearestDist = nearestDist;
            this.usedLearner = usedLearner;
            this.guardrailEnforced = guardrailEnforced;
        }
    }

    /** Interpretable centroid summary for one user-labeled event class. */
    public static final class Prototype {
        public final SensorEvent.UserLabel label;
        public final int count;
        public final float meanAbsPeakZG;
        public final float meanPeakXG;
        public final float meanAbsPeakYG;
        public final float meanSpeedKmh;

        public Prototype(SensorEvent.UserLabel label, int count,
                         float meanAbsPeakZG, float meanPeakXG,
                         float meanAbsPeakYG, float meanSpeedKmh) {
            this.label = label;
            this.count = count;
            this.meanAbsPeakZG = meanAbsPeakZG;
            this.meanPeakXG = meanPeakXG;
            this.meanAbsPeakYG = meanAbsPeakYG;
            this.meanSpeedKmh = meanSpeedKmh;
        }
    }

    public static final EventLearner EMPTY = new EventLearner(Collections.emptyList());

    private final List<Example> examples;
    private final Map<SensorEvent.UserLabel, Integer> counts;
    private final List<Prototype> prototypes;

    private EventLearner(List<Example> examples) {
        this.examples = Collections.unmodifiableList(new ArrayList<>(examples));
        Map<SensorEvent.UserLabel, Integer> cMap = new EnumMap<>(SensorEvent.UserLabel.class);
        Map<SensorEvent.UserLabel, double[]> sums = new EnumMap<>(SensorEvent.UserLabel.class);
        for (Example ex : this.examples) {
            cMap.put(ex.label, cMap.getOrDefault(ex.label, 0) + 1);
            double[] acc = sums.get(ex.label);
            if (acc == null) {
                acc = new double[5];
                sums.put(ex.label, acc);
            }
            acc[0] += Math.abs(ex.features.peakZG);
            acc[1] += ex.features.peakXG;
            acc[2] += Math.abs(ex.features.peakYG);
            if (ex.features.speedKmh != null) {
                acc[3] += ex.features.speedKmh;
                acc[4] += 1.0;
            }
        }
        this.counts = Collections.unmodifiableMap(cMap);
        List<Prototype> protos = new ArrayList<>();
        for (SensorEvent.UserLabel lbl : SensorEvent.UserLabel.values()) {
            Integer n = cMap.get(lbl);
            if (n == null || n <= 0) {
                continue;
            }
            double[] acc = sums.get(lbl);
            float avgSpd = acc[4] > 0.0 ? (float) (acc[3] / acc[4]) : 0f;
            protos.add(new Prototype(lbl, n,
                (float) (acc[0] / n),
                (float) (acc[1] / n),
                (float) (acc[2] / n),
                avgSpd));
        }
        this.prototypes = Collections.unmodifiableList(protos);
    }

    /** Trains an immutable learner snapshot from raw labeled examples. */
    public static EventLearner train(List<Example> examples) {
        if (examples == null || examples.isEmpty()) {
            return EMPTY;
        }
        List<Example> clean = new ArrayList<>(examples.size());
        for (Example ex : examples) {
            if (ex != null && ex.features != null && ex.label != null) {
                clean.add(ex);
            }
        }
        return clean.isEmpty() ? EMPTY : new EventLearner(clean);
    }

    /** Trains an immutable learner snapshot from persisted {@link SensorEvent} rows. */
    public static EventLearner fromEvents(List<SensorEvent> events) {
        if (events == null || events.isEmpty()) {
            return EMPTY;
        }
        List<Example> exs = new ArrayList<>();
        for (SensorEvent ev : events) {
            if (ev != null && ev.userLabel != null && ev.features != null) {
                exs.add(new Example(ev.features, ev.userLabel, ev.tsMs));
            }
        }
        return exs.isEmpty() ? EMPTY : new EventLearner(exs);
    }

    public boolean isActive() {
        return examples.size() >= MIN_SAMPLES_TO_ACTIVATE;
    }

    public int sampleCount() {
        return examples.size();
    }

    public Map<SensorEvent.UserLabel, Integer> labelCounts() {
        return counts;
    }

    public List<Prototype> prototypes() {
        return prototypes;
    }

    /** Hard physical safety guardrails for unmistakable high-G impacts / crashes.
     * The on-device learner may NEVER downgrade an event matching these guardrails
     * to a benign class. */
    public static boolean hitsSafetyGuardrail(SensorEvent.Features f) {
        if (f == null) {
            return false;
        }
        if (f.maxG() >= HARD_IMPACT_GUARDRAIL_G) {
            return true;
        }
        if (Math.abs(f.peakXG) >= SHARP_HORIZ_GUARDRAIL_G
                && f.peakJerkXGs >= SHARP_LON_GUARDRAIL_JERK_GS
                && f.pulseSamples > 0 && f.pulseSamples <= 2) {
            return true;
        }
        return Math.abs(f.peakYG) >= SHARP_HORIZ_GUARDRAIL_G
            && f.pulseSamples > 0 && f.pulseSamples <= 2;
    }

    /** Classifies one feature vector using Gaussian-weighted k-NN.
     * Returns null when inactive, out-of-distribution, or below {@link #MIN_CONFIDENCE}. */
    public Prediction classify(SensorEvent.Features f) {
        if (f == null || !isActive()) {
            return null;
        }
        float[] query = toNormalizedVector(f);
        List<Neighbor> neighbors = new ArrayList<>();
        for (Example ex : examples) {
            float dist = euclidean(query, ex.vec);
            if (dist <= MAX_NEIGHBOR_DIST) {
                neighbors.add(new Neighbor(ex.label, dist));
            }
        }
        if (neighbors.isEmpty()) {
            return null;
        }
        neighbors.sort(Comparator.comparingDouble(n -> n.dist));
        int k = Math.min(K_NEIGHBORS, neighbors.size());
        float invTwoSigmaSq = 1.0f / (2.0f * KERNEL_SIGMA * KERNEL_SIGMA);

        Map<SensorEvent.UserLabel, Float> weights = new EnumMap<>(SensorEvent.UserLabel.class);
        float totalW = 0f;
        for (int i = 0; i < k; i++) {
            Neighbor n = neighbors.get(i);
            float w = (float) Math.exp(-(n.dist * n.dist) * invTwoSigmaSq);
            weights.put(n.label, weights.getOrDefault(n.label, 0f) + w);
            totalW += w;
        }
        SensorEvent.UserLabel best = null;
        float bestW = 0f;
        for (Map.Entry<SensorEvent.UserLabel, Float> entry : weights.entrySet()) {
            if (entry.getValue() > bestW) {
                bestW = entry.getValue();
                best = entry.getKey();
            }
        }
        if (best == null || totalW <= 1e-6f) {
            return null;
        }
        float conf = bestW / (totalW + PRIOR_MASS);
        float nearest = neighbors.get(0).dist;
        if (hitsSafetyGuardrail(f) && best.isBenign()) {
            return new Prediction(SensorEvent.UserLabel.REAL_IMPACT,
                SensorEvent.PredictedLabel.POSSIBLE_IMPACT,
                1.0f, k, nearest, false, true);
        }
        if (conf < MIN_CONFIDENCE) {
            return null;
        }
        return new Prediction(best, best.toPredictedLabel(), conf, k, nearest, true, false);
    }

    /** Combines the physics baseline tentative label with the on-device learner
     * while enforcing hard physical safety guardrails. */
    public Prediction resolveWithBaseline(SensorEvent.Features f,
                                          SensorEvent.PredictedLabel physicsLabel) {
        SensorEvent.PredictedLabel base = physicsLabel != null
            ? physicsLabel : SensorEvent.PredictedLabel.SUDDEN_JOLT;
        if (hitsSafetyGuardrail(f)) {
            return new Prediction(SensorEvent.UserLabel.REAL_IMPACT,
                SensorEvent.PredictedLabel.POSSIBLE_IMPACT,
                1.0f, 0, 0f, false, true);
        }
        Prediction learned = classify(f);
        if (learned != null) {
            return learned;
        }
        return new Prediction(null, base, 0f, 0, Float.NaN, false, false);
    }

    /** Maps physical features onto a fixed-scale 13-D vector for distance scoring.
     * Fixed physical scales keep normalization stable even with 6-10 examples. */
    public static float[] toNormalizedVector(SensorEvent.Features f) {
        float[] v = new float[FEATURE_DIM];
        if (f == null) {
            return v;
        }
        v[0] = clamp(Math.abs(f.peakZG) / 0.50f, 0f, 5f);
        v[1] = clamp(f.peakXG / 0.50f, -5f, 5f);
        v[2] = clamp(Math.abs(f.peakYG) / 0.50f, 0f, 5f);
        v[3] = clamp(f.meanXG / 0.30f, -4f, 4f);
        v[4] = clamp(Math.abs(f.meanYG) / 0.30f, 0f, 4f);
        v[5] = clamp(f.rmsZG / 0.25f, 0f, 4f);
        v[6] = clamp(f.peakJerkXGs / 8.0f, 0f, 4f);
        v[7] = clamp(f.peakJerkZGs / 10.0f, 0f, 4f);
        v[8] = clamp(f.pulseSamples / 6.0f, 0f, 3f);
        v[9] = f.brakePedal == null ? 0.35f : (f.brakePedal == 1 ? 1.20f : 0.0f);
        float dvDtG = f.canDvDt != null ? (f.canDvDt / ImuFilter.G) : 0f;
        v[10] = clamp(dvDtG / 0.35f, -4f, 4f);
        float regen = (f.driveKw != null && f.driveKw < 0f) ? Math.min(1f, -f.driveKw / 50f) : 0f;
        v[11] = regen;
        v[12] = f.speedKmh != null ? clamp(f.speedKmh / 40.0f, 0f, 3.5f) : 0.75f;
        return v;
    }

    private static float euclidean(float[] a, float[] b) {
        double sum = 0.0;
        for (int i = 0; i < a.length; i++) {
            double d = a[i] - b[i];
            sum += d * d;
        }
        return (float) Math.sqrt(sum);
    }

    private static float clamp(float v, float lo, float hi) {
        if (!Float.isFinite(v)) {
            return 0f;
        }
        return Math.max(lo, Math.min(hi, v));
    }

    private static final class Neighbor {
        final SensorEvent.UserLabel label;
        final float dist;

        Neighbor(SensorEvent.UserLabel label, float dist) {
            this.label = label;
            this.dist = dist;
        }
    }
}
