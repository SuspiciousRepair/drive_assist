package com.geely.drivemem.sensors;

/** Pure-Java accelerometer processor for the head-unit IMU.
 *
 * Separates gravity in software (MTK's TYPE_LINEAR_ACCELERATION registers as
 * active on the IHU629G but delivers zero events), auto-calibrates the head
 * unit's mounting orientation into car axes (up / forward / right), and
 * accumulates 1-second window statistics without per-sample heap allocations.
 *
 * Sign conventions (car frame):
 * - az (+): upward jolt (bump compression)
 * - ax (+): forward acceleration; (-) braking
 * - ay (+): rightward acceleration (centripetal during a right turn)
 */
public final class ImuFilter {
    public static final float G = 9.80665f;
    /** Rolling 3-second 16 Hz waveform buffer capacity (48 samples * ~62.5 ms = 3.0 s). */
    public static final int WAVEFORM_CAP = 48;
    /** Per-sample thresholds for pulse-width counting (matches High sensitivity floor). */
    public static final float PULSE_HORIZ_MPS2 = 0.55f * G;
    public static final float PULSE_VERT_MPS2 = 0.65f * G;
    private static final float GRAV_TAU_REST_S = 1.0f;
    // The head unit is rigidly bolted to the dash, so gravity only shifts slowly
    // with road grade/banking. An 8 s time constant tracks hills without washing
    // out 2-4 s launches, stops, or sustained corners.
    private static final float GRAV_TAU_MOVING_S = 8.0f;
    private static final float REST_SPEED_KMH = 0.5f;
    private static final float REST_MIN_G = 8.4f;
    private static final float REST_MAX_G = 11.2f;
    private static final float REST_MAX_STEP = 0.25f;
    private static final int CAL_Z_SAMPLES = 15;
    private static final float CAL_FWD_WEIGHT_TARGET = 10.0f; // ~36 km/h of confirmed straight dv
    private static final float MIN_CAL_DVDT = 1.1f;      // m/s^2 straight accel/brake
    private static final float MIN_CAL_HORIZ = 0.55f;    // m/s^2 horizontal linear accel
    private static final float MAX_CAL_HORIZ = 12.0f;    // reject impact spikes

    // Orthonormal basis in sensor coordinates for the MTK IHU629G HAL (g - a
    // passenger-feel convention: stationary raw points along gravity DOWN,
    // forward launch pushes +Z, left turn pushes +X).
    // - up:    aligned with stationary raw (+az = upward bump)
    // - fwd:   aligned with +sign(dv/dt) * horiz (+ax = forward accel, -ax = brake)
    // - right: up x fwd (+ay = right turn, -ay = left turn)
    private float upX = 0f, upY = -0.986f, upZ = -0.164f;
    private float fwdX = 0f, fwdY = -0.164f, fwdZ = 0.986f;
    private float rightX = -1f, rightY = 0f, rightZ = 0f;

    // Rest-gravity calibration accumulator.
    private double restX, restY, restZ;
    private int restCount;
    private boolean calZ;

    // Forward-axis calibration accumulator (weighted sum of horizontal vectors aligned with +dv/dt).
    private double fwdAccX, fwdAccY, fwdAccZ;
    private float fwdWeight;
    private boolean calXy;

    // IIR gravity estimate in sensor coordinates.
    private boolean gravInit;
    private float gravX, gravY, gravZ;

    // Previous raw sample & previous linear accel for rest check and jerk.
    private float prevRawX, prevRawY, prevRawZ;
    private boolean hasPrevRaw;
    private float prevAx, prevAy, prevAz;
    private boolean hasPrevHoriz;
    private long prevSampleNs;

    // Speed derivative tracking for forward-axis calibration and event cross-check.
    private float lastSpeedMps = Float.NaN;
    private long lastSpeedNs;
    private float lastDvDt;
    private long lastDvDtNs;
    private float winFirstSpeedMps = Float.NaN;
    private long winFirstSpeedNs;
    private float winLastSpeedMps = Float.NaN;
    private long winLastSpeedNs;

    // Latest instantaneous calibrated linear acceleration (m/s^2).
    private float curAx, curAy, curAz;

    // Compact rolling 3-second 16 Hz waveform ring buffer (zero per-sample allocations).
    private final float[] ringAx = new float[WAVEFORM_CAP];
    private final float[] ringAy = new float[WAVEFORM_CAP];
    private final float[] ringAz = new float[WAVEFORM_CAP];
    private int ringHead;
    private int ringLen;

    // 1-second summary bucket accumulators (primitive-only, zero allocations).
    private int winCount;
    private int winJerkCount;
    private double sumRx, sumRy, sumRz;
    private double sumAx, sumAy, sumAz;
    private double sumSqZ;
    private float peakZ;          // signed value with largest |az|
    private float peakX;          // signed value with largest |ax|
    private float peakY;          // signed value with largest |ay|
    private float minX;           // most negative ax in window (braking peak)
    private float maxX;           // most positive ax in window (forward accel / rebound peak)
    private float peakMagSq;      // largest (ax^2 + ay^2 + az^2) sample in window
    private float peakVecX, peakVecY, peakVecZ; // simultaneous vector at peakMagSq
    private float peakJerkX;      // max |d(ax)/dt| in m/s^3 (longitudinal shock sharpness)
    private float peakJerkZ;      // max |d(az)/dt| in m/s^3 (sharpness of vertical impact)
    private int pulseSamples;     // samples exceeding notable accel floor in window
    private double sumSqJerk;

    public ImuFilter() {
        rebuildHorizontalFromUp();
    }

    /** Restores a previously saved calibration string from {@link #serializeBasis()}. */
    public boolean restoreBasis(String s) {
        if (s == null || s.isEmpty()) return false;
        String[] p = s.split(",");
        if (p.length != 8) return false;
        try {
            float ux = Float.parseFloat(p[0]), uy = Float.parseFloat(p[1]), uz = Float.parseFloat(p[2]);
            float fx = Float.parseFloat(p[3]), fy = Float.parseFloat(p[4]), fz = Float.parseFloat(p[5]);
            boolean cz = "1".equals(p[6]);
            boolean cxy = "1".equals(p[7]);
            float un = len(ux, uy, uz);
            if (un < 0.5f) return false;
            upX = ux / un; upY = uy / un; upZ = uz / un;
            calZ = cz;
            if (cxy) {
                if (!applyForwardVector(fx, fy, fz)) return false;
                calXy = true;
                fwdWeight = CAL_FWD_WEIGHT_TARGET;
                fwdAccX = fwdX * fwdWeight; fwdAccY = fwdY * fwdWeight; fwdAccZ = fwdZ * fwdWeight;
            } else {
                rebuildHorizontalFromUp();
                calXy = false;
            }
            if (cz) {
                restCount = CAL_Z_SAMPLES;
                restX = upX * G * restCount;
                restY = upY * G * restCount;
                restZ = upZ * G * restCount;
            }
            return true;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    /** Compact CSV of the current basis for SharedPreferences persistence. */
    public String serializeBasis() {
        return String.format(java.util.Locale.US,
            "%.5f,%.5f,%.5f,%.5f,%.5f,%.5f,%d,%d",
            upX, upY, upZ, fwdX, fwdY, fwdZ, calZ ? 1 : 0, calXy ? 1 : 0);
    }

    public boolean isCalibratedZ() { return calZ; }
    public boolean isCalibratedXy() { return calXy; }

    public float ax() { return curAx; }
    public float ay() { return curAy; }
    public float az() { return curAz; }

    public float axG() { return curAx / G; }
    public float ayG() { return curAy / G; }
    public float azG() { return curAz / G; }

    /** Feeds vehicle speed (km/h) to estimate longitudinal dv/dt for forward-axis calibration
     * and event cross-checking. */
    public void onSpeedKmh(float speedKmh, long nowNs) {
        if (!Float.isFinite(speedKmh) || speedKmh < 0f) {
            return;
        }
        float v = speedKmh / 3.6f;
        if (Float.isNaN(winFirstSpeedMps)) {
            winFirstSpeedMps = v;
            winFirstSpeedNs = nowNs;
        }
        winLastSpeedMps = v;
        winLastSpeedNs = nowNs;

        if (!Float.isNaN(lastSpeedMps) && nowNs > lastSpeedNs) {
            float dt = (nowNs - lastSpeedNs) * 1e-9f;
            if (dt >= 0.35f && dt <= 2.5f) {
                lastDvDt = (v - lastSpeedMps) / dt;
                lastDvDtNs = nowNs;
                lastSpeedMps = v;
                lastSpeedNs = nowNs;
            } else if (dt > 2.5f) {
                lastSpeedMps = v;
                lastSpeedNs = nowNs;
                lastDvDt = 0f;
            }
        } else {
            lastSpeedMps = v;
            lastSpeedNs = nowNs;
        }
    }

    /** Processes one raw TYPE_ACCELEROMETER sample (m/s^2). Zero heap allocations. */
    public void onAccel(float rx, float ry, float rz, long timestampNs, float speedKmh) {
        float dt = 0f;
        if (prevSampleNs > 0L && timestampNs > prevSampleNs) {
            dt = (timestampNs - prevSampleNs) * 1e-9f;
            if (dt > 0.5f) dt = 0.5f;
        }
        prevSampleNs = timestampNs;

        // 1. Update gravity IIR (seeded on first sample to avoid startup spike).
        if (!gravInit) {
            gravX = rx; gravY = ry; gravZ = rz;
            gravInit = true;
        } else if (dt > 0f) {
            float tau = (speedKmh >= REST_SPEED_KMH) ? GRAV_TAU_MOVING_S : GRAV_TAU_REST_S;
            float alpha = dt / (tau + dt);
            gravX += alpha * (rx - gravX);
            gravY += alpha * (ry - gravY);
            gravZ += alpha * (rz - gravZ);
        }

        // 2. Stationary gravity calibration for Z_up.
        boolean quiet = false;
        if (hasPrevRaw) {
            float dx = rx - prevRawX, dy = ry - prevRawY, dz = rz - prevRawZ;
            quiet = (dx * dx + dy * dy + dz * dz) < (REST_MAX_STEP * REST_MAX_STEP);
        }
        prevRawX = rx; prevRawY = ry; prevRawZ = rz;
        hasPrevRaw = true;

        float rawMagSq = rx * rx + ry * ry + rz * rz;
        if (speedKmh >= 0f && speedKmh < REST_SPEED_KMH && quiet
                && rawMagSq >= REST_MIN_G * REST_MIN_G && rawMagSq <= REST_MAX_G * REST_MAX_G) {
            if (restCount < 200) {
                restX += rx; restY += ry; restZ += rz;
                restCount++;
            } else {
                // Slow EMA once settled so minor thermal drift tracks cleanly.
                restX = restX * 0.995 + rx;
                restY = restY * 0.995 + ry;
                restZ = restZ * 0.995 + rz;
            }
            if (restCount >= CAL_Z_SAMPLES) {
                float mx = (float) (restX / restCount);
                float my = (float) (restY / restCount);
                float mz = (float) (restZ / restCount);
                float n = len(mx, my, mz);
                if (n > 5f) {
                    upX = mx / n; upY = my / n; upZ = mz / n;
                    calZ = true;
                    if (calXy) {
                        applyForwardVector((float) fwdAccX, (float) fwdAccY, (float) fwdAccZ);
                    } else {
                        rebuildHorizontalFromUp();
                    }
                }
            }
        }

        // 3. Linear acceleration in sensor frame.
        float lx = rx - gravX;
        float ly = ry - gravY;
        float lz = rz - gravZ;

        // 4. Straight-line forward-axis calibration when CAN/VHAL speed shows clear accel/brake.
        // Reject accelerating/braking turns by requiring |h| to stay close to |dv/dt|
        // (a turn adds lateral G, inflating |h| well above |dv/dt|).
        if (calZ && speedKmh > 7.2f && (timestampNs - lastDvDtNs) < 1_000_000_000L
                && Math.abs(lastDvDt) >= MIN_CAL_DVDT) {
            float lDotUp = lx * upX + ly * upY + lz * upZ;
            float hx = lx - lDotUp * upX;
            float hy = ly - lDotUp * upY;
            float hz = lz - lDotUp * upZ;
            float hMagSq = hx * hx + hy * hy + hz * hz;
            float absDv = Math.abs(lastDvDt);
            float maxStraight = Math.min(MAX_CAL_HORIZ, absDv * 1.25f + 0.25f);
            float minStraight = Math.max(MIN_CAL_HORIZ, absDv * 0.55f);
            if (hMagSq >= minStraight * minStraight && hMagSq <= maxStraight * maxStraight) {
                float sgn = lastDvDt > 0f ? 1f : -1f;
                float w = Math.min(3f, absDv) * (dt > 0f ? dt : 0.0625f);
                if (fwdWeight < 60f) {
                    fwdAccX += sgn * hx * w;
                    fwdAccY += sgn * hy * w;
                    fwdAccZ += sgn * hz * w;
                    fwdWeight += w;
                } else {
                    float decay = 0.995f;
                    fwdAccX = fwdAccX * decay + sgn * hx * w;
                    fwdAccY = fwdAccY * decay + sgn * hy * w;
                    fwdAccZ = fwdAccZ * decay + sgn * hz * w;
                }
                if (fwdWeight >= CAL_FWD_WEIGHT_TARGET
                        && applyForwardVector((float) fwdAccX, (float) fwdAccY, (float) fwdAccZ)) {
                    calXy = true;
                }
            }
        }

        // 5. Project into car frame: ax (fwd), ay (right), az (up).
        float ax = lx * fwdX + ly * fwdY + lz * fwdZ;
        float ay = lx * rightX + ly * rightY + lz * rightZ;
        float az = lx * upX + ly * upY + lz * upZ;
        curAx = ax; curAy = ay; curAz = az;

        // 6. Store sample in 3-second rolling waveform ring buffer (zero allocations).
        ringAx[ringHead] = ax;
        ringAy[ringHead] = ay;
        ringAz[ringHead] = az;
        ringHead = (ringHead + 1) % WAVEFORM_CAP;
        if (ringLen < WAVEFORM_CAP) {
            ringLen++;
        }

        // 7. Accumulate 1-second window stats.
        winCount++;
        sumRx += rx; sumRy += ry; sumRz += rz;
        sumAx += ax; sumAy += ay; sumAz += az;
        sumSqZ += (double) az * az;
        if (Math.abs(az) > Math.abs(peakZ)) peakZ = az;
        if (Math.abs(ax) > Math.abs(peakX)) peakX = ax;
        if (Math.abs(ay) > Math.abs(peakY)) peakY = ay;
        if (ax < minX) minX = ax;
        if (ax > maxX) maxX = ax;
        if (Math.abs(ax) >= PULSE_HORIZ_MPS2
                || Math.abs(ay) >= PULSE_HORIZ_MPS2
                || Math.abs(az) >= PULSE_VERT_MPS2) {
            pulseSamples++;
        }
        float magSq = ax * ax + ay * ay + az * az;
        if (magSq > peakMagSq) {
            peakMagSq = magSq;
            peakVecX = ax;
            peakVecY = ay;
            peakVecZ = az;
        }

        if (hasPrevHoriz && dt > 0.005f) {
            float jx = (ax - prevAx) / dt;
            float jy = (ay - prevAy) / dt;
            float absJx = Math.abs(jx);
            float jz = Math.abs(az - prevAz) / dt;
            if (absJx > peakJerkX) peakJerkX = absJx;
            if (jz > peakJerkZ) peakJerkZ = jz;
            sumSqJerk += (double) jx * jx + (double) jy * jy;
            winJerkCount++;
        }
        prevAx = ax; prevAy = ay; prevAz = az;
        hasPrevHoriz = true;
    }

    /** Captures the rolling 3-second 16 Hz waveform snippet as compact centi-g triples
     * ("ax,ay,az;...") ordered oldest to newest. Called only on notable events. */
    public String snapshotWaveform() {
        if (ringLen <= 0) {
            return null;
        }
        StringBuilder sb = new StringBuilder(ringLen * 11);
        int start = (ringHead - ringLen + WAVEFORM_CAP) % WAVEFORM_CAP;
        for (int i = 0; i < ringLen; i++) {
            int idx = (start + i) % WAVEFORM_CAP;
            if (i > 0) {
                sb.append(';');
            }
            sb.append(Math.round((ringAx[idx] / G) * 100f))
              .append(',')
              .append(Math.round((ringAy[idx] / G) * 100f))
              .append(',')
              .append(Math.round((ringAz[idx] / G) * 100f));
        }
        return sb.toString();
    }

    /** Parses a waveform encoded by {@link #snapshotWaveform()} back into {axG, ayG, azG} rows. */
    public static float[][] parseWaveform(String encoded) {
        if (encoded == null || encoded.trim().isEmpty()) {
            return new float[0][0];
        }
        String[] parts = encoded.split(";");
        java.util.List<float[]> rows = new java.util.ArrayList<>(parts.length);
        for (String p : parts) {
            String[] c = p.split(",");
            if (c.length != 3) {
                continue;
            }
            try {
                float axG = Integer.parseInt(c[0].trim()) / 100f;
                float ayG = Integer.parseInt(c[1].trim()) / 100f;
                float azG = Integer.parseInt(c[2].trim()) / 100f;
                rows.add(new float[]{axG, ayG, azG});
            } catch (NumberFormatException ignored) {
                // Skip malformed points
            }
        }
        return rows.toArray(new float[0][]);
    }

    /** Immutable 1-second summary snapshot produced once per second (not per sample). */
    public static final class Summary {
        public final int count;
        public final boolean calZ, calXy;
        public final float rmsZ, peakZ;
        public final float meanX, peakX;
        public final float meanY, peakY;
        public final float peakVecX, peakVecY, peakVecZ;
        public final float jerkRms;
        public final float peakJerkX;
        public final float peakJerkZ;
        public final int pulseSamples;
        public final float canDvDt;
        public final float minX;
        public final float maxX;
        public final float rawX, rawY, rawZ;

        Summary(int count, boolean calZ, boolean calXy,
                float rmsZ, float peakZ, float meanX, float peakX,
                float meanY, float peakY, float jerkRms,
                float rawX, float rawY, float rawZ) {
            this(count, calZ, calXy, rmsZ, peakZ, meanX, peakX, meanY, peakY,
                jerkRms, 0f, rawX, rawY, rawZ, peakX, peakY, peakZ);
        }

        Summary(int count, boolean calZ, boolean calXy,
                float rmsZ, float peakZ, float meanX, float peakX,
                float meanY, float peakY, float jerkRms, float peakJerkZ,
                float rawX, float rawY, float rawZ) {
            this(count, calZ, calXy, rmsZ, peakZ, meanX, peakX, meanY, peakY,
                jerkRms, peakJerkZ, rawX, rawY, rawZ, peakX, peakY, peakZ);
        }

        Summary(int count, boolean calZ, boolean calXy,
                float rmsZ, float peakZ, float meanX, float peakX,
                float meanY, float peakY, float jerkRms, float peakJerkZ,
                float rawX, float rawY, float rawZ,
                float peakVecX, float peakVecY, float peakVecZ) {
            this(count, calZ, calXy, rmsZ, peakZ, meanX, peakX, meanY, peakY,
                jerkRms, 0f, peakJerkZ, 0, Float.NaN,
                Math.min(0f, peakX), Math.max(0f, peakX),
                rawX, rawY, rawZ, peakVecX, peakVecY, peakVecZ);
        }

        public Summary(int count, boolean calZ, boolean calXy,
                float rmsZ, float peakZ, float meanX, float peakX,
                float meanY, float peakY, float jerkRms,
                float peakJerkX, float peakJerkZ, int pulseSamples, float canDvDt,
                float minX, float maxX,
                float rawX, float rawY, float rawZ,
                float peakVecX, float peakVecY, float peakVecZ) {
            this.count = count; this.calZ = calZ; this.calXy = calXy;
            this.rmsZ = rmsZ; this.peakZ = peakZ;
            this.meanX = meanX; this.peakX = peakX;
            this.meanY = meanY; this.peakY = peakY;
            this.jerkRms = jerkRms;
            this.peakJerkX = peakJerkX;
            this.peakJerkZ = peakJerkZ;
            this.pulseSamples = pulseSamples;
            this.canDvDt = canDvDt;
            this.minX = minX;
            this.maxX = maxX;
            this.rawX = rawX; this.rawY = rawY; this.rawZ = rawZ;
            this.peakVecX = peakVecX; this.peakVecY = peakVecY; this.peakVecZ = peakVecZ;
        }
    }

    /** Classifies the general origin direction of a jolt in car axes.
     *
     * Sign convention: +ax forward accel, -ax braking / front impact pushback,
     * +ay rightward push (struck from left), -ay leftward push (struck from right),
     * ±az vertical bump / underbody strike.
     *
     * Returns one of: "bump", "front", "rear", "left", "right". Pure. */
    public static String classifyImpactDirection(Summary s) {
        if (s == null) return "bump";
        float vx = s.peakVecX, vy = s.peakVecY, vz = s.peakVecZ;
        if (vx == 0f && vy == 0f && vz == 0f) {
            vx = s.peakX; vy = s.peakY; vz = s.peakZ;
        }
        float horiz = (float) Math.hypot(vx, vy);
        float absZ = Math.abs(vz);
        if (!s.calXy || horiz < 1e-3f || absZ >= 1.5f * horiz) {
            return "bump";
        }
        if (Math.abs(vx) >= Math.abs(vy)) {
            return vx < 0f ? "front" : "rear";
        }
        return vy > 0f ? "left" : "right";
    }

    /** Snapshots and resets the current summary window. Returns null if no samples arrived. */
    public Summary drainWindow() {
        if (winCount == 0) {
            return null;
        }
        int n = winCount;
        float dvDt = computeWindowDvDt();
        Summary s = new Summary(
            n, calZ, calXy,
            (float) Math.sqrt(sumSqZ / n), peakZ,
            (float) (sumAx / n), peakX,
            (float) (sumAy / n), peakY,
            winJerkCount > 0 ? (float) Math.sqrt(sumSqJerk / winJerkCount) : 0f,
            peakJerkX, peakJerkZ, pulseSamples, dvDt, minX, maxX,
            (float) (sumRx / n), (float) (sumRy / n), (float) (sumRz / n),
            peakVecX, peakVecY, peakVecZ
        );
        resetWindow();
        return s;
    }

    private float computeWindowDvDt() {
        if (!Float.isNaN(winFirstSpeedMps) && !Float.isNaN(winLastSpeedMps)
                && winLastSpeedNs > winFirstSpeedNs) {
            float dt = (winLastSpeedNs - winFirstSpeedNs) * 1e-9f;
            if (dt >= 0.25f && dt <= 2.5f) {
                return (winLastSpeedMps - winFirstSpeedMps) / dt;
            }
        }
        if (lastDvDtNs > 0L && prevSampleNs > 0L && (prevSampleNs - lastDvDtNs) < 1_500_000_000L) {
            return lastDvDt;
        }
        return Float.NaN;
    }

    public void resetWindow() {
        winCount = 0;
        winJerkCount = 0;
        sumRx = 0;
        sumRy = 0;
        sumRz = 0;
        sumAx = 0;
        sumAy = 0;
        sumAz = 0;
        sumSqZ = 0;
        sumSqJerk = 0;
        peakZ = 0f;
        peakX = 0f;
        peakY = 0f;
        minX = 0f;
        maxX = 0f;
        peakJerkX = 0f;
        peakJerkZ = 0f;
        pulseSamples = 0;
        peakMagSq = 0f;
        peakVecX = 0f;
        peakVecY = 0f;
        peakVecZ = 0f;
        winFirstSpeedMps = Float.NaN;
        winFirstSpeedNs = 0L;
        winLastSpeedMps = Float.NaN;
        winLastSpeedNs = 0L;
    }

    /** Resets transient IIR/window state on Park->Drive without discarding learned calibration. */
    public void onResumeStream() {
        gravInit = false;
        hasPrevRaw = false;
        hasPrevHoriz = false;
        prevSampleNs = 0L;
        lastSpeedMps = Float.NaN;
        lastDvDt = 0f;
        lastDvDtNs = 0L;
        curAx = 0f;
        curAy = 0f;
        curAz = 0f;
        ringHead = 0;
        ringLen = 0;
        resetWindow();
    }

    /** Builds a deterministic default horizontal basis orthogonal to {@code up}. */
    private void rebuildHorizontalFromUp() {
        // On the IHU629G (g - a HAL convention), right turn pushes sensor -X, so
        // project -X onto the horizontal plane as rightVec and fwd = right x up.
        float refX = -1f, refY = 0f, refZ = 0f;
        if (Math.abs(upX) > 0.9f) { refX = 0f; refY = -1f; }
        float dot = refX * upX + refY * upY + refZ * upZ;
        float rx = refX - dot * upX;
        float ry = refY - dot * upY;
        float rz = refZ - dot * upZ;
        float rn = len(rx, ry, rz);
        rightX = rx / rn; rightY = ry / rn; rightZ = rz / rn;
        // fwd = right x up so that up x fwd == right.
        fwdX = rightY * upZ - rightZ * upY;
        fwdY = rightZ * upX - rightX * upZ;
        fwdZ = rightX * upY - rightY * upX;
    }

    /** Orthogonalizes {@code (fx, fy, fz)} against {@code up} and updates fwd & right. */
    private boolean applyForwardVector(float fx, float fy, float fz) {
        float dot = fx * upX + fy * upY + fz * upZ;
        float px = fx - dot * upX;
        float py = fy - dot * upY;
        float pz = fz - dot * upZ;
        float n = len(px, py, pz);
        if (n < 1e-3f) return false;
        fwdX = px / n; fwdY = py / n; fwdZ = pz / n;
        // right = up x fwd (verified on real IHU629G left/right GPS turns: +ay = right turn).
        rightX = upY * fwdZ - upZ * fwdY;
        rightY = upZ * fwdX - upX * fwdZ;
        rightZ = upX * fwdY - upY * fwdX;
        return true;
    }

    private static float len(float x, float y, float z) {
        return (float) Math.sqrt((double) x * x + (double) y * y + (double) z * z);
    }
}
