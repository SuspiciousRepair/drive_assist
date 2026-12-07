package com.geely.drivemem.sensors;

/** Immutable sensor / dashcam event record with physical IMU/CAN features,
 * tentative classification, optional 3-second 16 Hz waveform snippet,
 * driver ground-truth label, and optional Car Diary link.
 *
 * Pure Java (no Android dependencies) so unit tests exercise it directly. */
public final class SensorEvent {

    public static final String SOURCE_IMU = "IMU";
    public static final String SOURCE_ESC_BRAKE = "ESC_BRAKE";
    public static final String SOURCE_DASHCAM = "DASHCAM";

    /** Tentative, non-definitive classification assigned at capture time
     * (from physics baseline + on-device learner). */
    public enum PredictedLabel {
        POSSIBLE_IMPACT,
        SUDDEN_JOLT,
        SHARP_BUMP,
        SPEED_BUMP,
        CURB_SCRAPE,
        HARD_BRAKE,
        EMERGENCY_BRAKE,
        NORMAL_DRIVING;

        public static PredictedLabel fromName(String name) {
            if (name == null || name.isEmpty()) {
                return SUDDEN_JOLT;
            }
            try {
                return valueOf(name);
            } catch (IllegalArgumentException e) {
                return SUDDEN_JOLT;
            }
        }

        /** True when an unreviewed event of this class should surface in the
         * Diary review strip / attention dot (excludes routine hard braking
         * and learned normal driving / speed bumps). */
        public boolean isAttentionWorthy() {
            switch (this) {
                case POSSIBLE_IMPACT:
                case SUDDEN_JOLT:
                case SHARP_BUMP:
                case CURB_SCRAPE:
                case EMERGENCY_BRAKE:
                    return true;
                default:
                    return false;
            }
        }
    }

    /** 1-tap ground-truth labels chosen by the driver for event correction
     * and on-device pattern learning. */
    public enum UserLabel {
        HARD_BRAKE,
        POTHOLE_BUMP,
        SPEED_BUMP,
        CURB_SCRAPE,
        REAL_IMPACT,
        NORMAL_DRIVING;

        public static UserLabel fromName(String name) {
            if (name == null || name.isEmpty()) {
                return null;
            }
            try {
                return valueOf(name);
            } catch (IllegalArgumentException e) {
                return null;
            }
        }

        public boolean isIncident() {
            return this == REAL_IMPACT || this == CURB_SCRAPE;
        }

        public boolean isBenign() {
            return !isIncident();
        }

        public PredictedLabel toPredictedLabel() {
            switch (this) {
                case HARD_BRAKE:
                    return PredictedLabel.HARD_BRAKE;
                case POTHOLE_BUMP:
                    return PredictedLabel.SHARP_BUMP;
                case SPEED_BUMP:
                    return PredictedLabel.SPEED_BUMP;
                case CURB_SCRAPE:
                    return PredictedLabel.CURB_SCRAPE;
                case REAL_IMPACT:
                    return PredictedLabel.POSSIBLE_IMPACT;
                case NORMAL_DRIVING:
                default:
                    return PredictedLabel.NORMAL_DRIVING;
            }
        }
    }

    /** Normalized physical feature vector captured for one event window. */
    public static final class Features {
        public final float peakZG;
        public final float peakXG;
        public final float peakYG;
        public final float meanXG;
        public final float meanYG;
        public final float rmsZG;
        public final float peakJerkXGs;
        public final float peakJerkZGs;
        public final int pulseSamples;
        public final Integer brakePedal;   // 0, 1, or null
        public final Float canDvDt;        // m/s^2, or null
        public final Float driveKw;        // kW (+ drive, - regen), or null
        public final Float speedKmh;       // km/h, or null

        public Features(float peakZG, float peakXG, float peakYG,
                        float meanXG, float meanYG, float rmsZG,
                        float peakJerkXGs, float peakJerkZGs, int pulseSamples,
                        Integer brakePedal, Float canDvDt, Float driveKw, Float speedKmh) {
            this.peakZG = sanitize(peakZG);
            this.peakXG = sanitize(peakXG);
            this.peakYG = sanitize(peakYG);
            this.meanXG = sanitize(meanXG);
            this.meanYG = sanitize(meanYG);
            this.rmsZG = sanitize(rmsZG);
            this.peakJerkXGs = Math.abs(sanitize(peakJerkXGs));
            this.peakJerkZGs = Math.abs(sanitize(peakJerkZGs));
            this.pulseSamples = Math.max(0, pulseSamples);
            this.brakePedal = brakePedal;
            this.canDvDt = (canDvDt != null && Float.isFinite(canDvDt)) ? canDvDt : null;
            this.driveKw = (driveKw != null && Float.isFinite(driveKw)) ? driveKw : null;
            this.speedKmh = (speedKmh != null && Float.isFinite(speedKmh)) ? speedKmh : null;
        }

        public static Features fromSummary(ImuFilter.Summary s, Float speedKmh,
                                           Integer brakePedal, Float driveKw) {
            if (s == null) {
                return new Features(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0,
                    brakePedal, null, driveKw, speedKmh);
            }
            Float dv = Float.isFinite(s.canDvDt) ? s.canDvDt : null;
            return new Features(
                s.peakZ / ImuFilter.G,
                s.peakX / ImuFilter.G,
                s.peakY / ImuFilter.G,
                s.meanX / ImuFilter.G,
                s.meanY / ImuFilter.G,
                s.rmsZ / ImuFilter.G,
                s.peakJerkX / ImuFilter.G,
                s.peakJerkZ / ImuFilter.G,
                s.pulseSamples,
                brakePedal,
                dv,
                driveKw,
                speedKmh
            );
        }

        public float maxG() {
            return Math.max(Math.abs(peakZG), Math.max(Math.abs(peakXG), Math.abs(peakYG)));
        }

        public float horizMaxG() {
            return Math.max(Math.abs(peakXG), Math.abs(peakYG));
        }

        private static float sanitize(float v) {
            return Float.isFinite(v) ? v : 0f;
        }
    }

    public final long id;
    public final String uuid;
    public final long tsMs;
    public final String source;
    public final PredictedLabel predictedLabel;
    public final Float predictedConf;
    public final String direction;
    public final UserLabel userLabel;
    public final boolean reviewed;
    public final Long diaryEntryId;
    public final String sensitivity;
    public final Double odoKm;
    public final Double lat;
    public final Double lon;
    public final Integer cruise;
    public final Features features;
    public final String waveform;
    public final String clipName;
    public final long updatedMs;

    public SensorEvent(long id, String uuid, long tsMs, String source,
                       PredictedLabel predictedLabel, Float predictedConf,
                       String direction, UserLabel userLabel, boolean reviewed,
                       Long diaryEntryId, String sensitivity,
                       Double odoKm, Double lat, Double lon, Integer cruise,
                       Features features, String waveform, String clipName, long updatedMs) {
        this.id = id;
        this.uuid = uuid;
        this.tsMs = tsMs;
        this.source = source != null ? source : SOURCE_IMU;
        this.predictedLabel = predictedLabel != null ? predictedLabel : PredictedLabel.SUDDEN_JOLT;
        this.predictedConf = (predictedConf != null && Float.isFinite(predictedConf)) ? predictedConf : null;
        this.direction = direction;
        this.userLabel = userLabel;
        this.reviewed = reviewed;
        this.diaryEntryId = diaryEntryId;
        this.sensitivity = sensitivity;
        this.odoKm = odoKm;
        this.lat = lat;
        this.lon = lon;
        this.cruise = cruise;
        this.features = features != null
            ? features : new Features(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0, null, null, null, null);
        this.waveform = waveform;
        this.clipName = clipName;
        this.updatedMs = updatedMs;
    }

    public float maxG() {
        return features.maxG();
    }

    public boolean isLabeled() {
        return userLabel != null;
    }

    public boolean isInDiary() {
        return diaryEntryId != null && diaryEntryId > 0L;
    }

    /** True when this event has not been reviewed/labeled/imported yet and is
     * noteworthy enough to surface in the Car Diary review bar. */
    public boolean needsAttention() {
        return !reviewed && !isLabeled() && !isInDiary() && predictedLabel.isAttentionWorthy();
    }

    /** The label to display: user's ground truth once set, else the tentative prediction. */
    public PredictedLabel effectiveLabel() {
        return userLabel != null ? userLabel.toPredictedLabel() : predictedLabel;
    }
}
