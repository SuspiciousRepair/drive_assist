package com.geely.modehelper;

/**
 * Lightweight per-view car-body and car-edge contact strip geometry for the
 * Geely EX2 2x2 DVR composite ({@code 1920x800}, shrunk to {@code 480x200} in
 * {@link KeyframeMotion}).
 *
 * <p>Mirrors the EX2 curves calibrated in {@code visionprobe}'s
 * {@code CameraZones} so {@link MotionGate} can:
 * <ol>
 *   <li>Optionally mask out static ego-car body pixels (bumper, doors, plate
 *       recess) where headlight or cloud reflections would otherwise create
 *       false motion, at zero extra runtime CPU cost.</li>
 *   <li>Report per-view car-edge strip change counts ({@code edgeView},
 *       {@code edgeChangedPixels}) in {@link MotionGate.Result} with a single
 *       sequential {@code byte[]} lookup.</li>
 * </ol></p>
 *
 * <p>Quadrant order matches the recorded DVR layout (each cell arrives rotated
 * 180 degrees): 0 = top-left (left mirror), 1 = top-right (right mirror),
 * 2 = bottom-left (front), 3 = bottom-right (rear).</p>
 */
final class CarEdgeZones {
    static final int VIEW_LEFT = 0;
    static final int VIEW_RIGHT = 1;
    static final int VIEW_FRONT = 2;
    static final int VIEW_REAR = 3;
    static final int VIEW_COUNT = 4;

    static final byte ZONE_SCENE = 0;
    static final byte ZONE_CAR_BODY = 1;
    static final byte ZONE_EDGE_BASE = 2; // 2..5 -> views 0..3

    private static final float[] MIN_U = {0.06f, 0.04f, 0.04f, 0.05f};
    private static final float[] MAX_U = {0.96f, 0.94f, 0.96f, 0.95f};
    private static final float[] CONTACT_HEIGHT = {0.10f, 0.10f, 0.11f, 0.10f};
    private static final float[] BODY_OVERLAP = {0.04f, 0.04f, 0.03f, 0.04f};
    private static final float[] MIN_TOP_Y = {0.50f, 0.46f, 0.48f, 0.50f};

    /** Car-body silhouette v(u) at 11 uniform knots u = 0.0..1.0 in upright active-view space. */
    private static final float[][] BODY_Y = {
        // 0: Left mirror
        {0.67f, 0.75f, 0.84f, 0.88f, 0.91f, 0.91f, 0.89f, 0.85f, 0.79f, 0.73f, 0.73f},
        // 1: Right mirror
        {0.70f, 0.71f, 0.79f, 0.85f, 0.88f, 0.89f, 0.87f, 0.83f, 0.75f, 0.65f, 0.59f},
        // 2: Front
        {0.58f, 0.77f, 0.93f, 0.99f, 1.00f, 1.00f, 1.00f, 0.99f, 0.93f, 0.78f, 0.57f},
        // 3: Rear
        {0.70f, 0.76f, 0.83f, 0.87f, 0.90f, 0.91f, 0.90f, 0.87f, 0.83f, 0.76f, 0.70f},
    };

    private CarEdgeZones() { }

    static float bodyY(int view, float u) {
        float[] knots = BODY_Y[view];
        float cu = clamp01(u);
        int last = knots.length - 1;
        float scaled = cu * last;
        int idx = Math.min(last - 1, (int) scaled);
        float t = scaled - idx;
        return knots[idx] + t * (knots[idx + 1] - knots[idx]);
    }

    static float contactTopY(int view, float u) {
        return clamp01(Math.max(MIN_TOP_Y[view], bodyY(view, u) - CONTACT_HEIGHT[view]));
    }

    static float contactBottomY(int view, float u) {
        return clamp01(bodyY(view, u) + BODY_OVERLAP[view]);
    }

    /**
     * Classifies an upright active-view normalized point {@code (u, v)} in
     * camera {@code view} into {@link #ZONE_SCENE}, {@link #ZONE_CAR_BODY}, or
     * {@code ZONE_EDGE_BASE + view}.
     */
    static byte classifyUpright(int view, float u, float v) {
        if (u < MIN_U[view] || u > MAX_U[view]) return ZONE_SCENE;
        float top = contactTopY(view, u);
        float bot = contactBottomY(view, u);
        if (v >= top && v <= bot) {
            return (byte) (ZONE_EDGE_BASE + view);
        }
        if (v > bot) {
            return ZONE_CAR_BODY;
        }
        return ZONE_SCENE;
    }

    /**
     * Precomputes a per-pixel zone mask for an unrotated 2x2 DVR composite of
     * size {@code width x height} (each cell rotated 180 degrees relative to
     * upright view coordinates).
     */
    static byte[] buildDvrMask(int width, int height) {
        if (width < 2 || height < 2 || (width % 2) != 0 || (height % 2) != 0) {
            throw new IllegalArgumentException("DVR frame dimensions must be even and >= 2");
        }
        int cellW = width / 2;
        int cellH = height / 2;
        byte[] mask = new byte[width * height];
        for (int gy = 0; gy < height; gy++) {
            int cellRow = gy / cellH;
            int localY = gy - cellRow * cellH;
            // Quadrant arrives upside down: upright v = 1 - (localY + 0.5) / cellH.
            float v = clamp01(1.0f - (localY + 0.5f) / cellH);
            int rowBase = gy * width;
            for (int gx = 0; gx < width; gx++) {
                int cellCol = gx / cellW;
                int localX = gx - cellCol * cellW;
                float u = clamp01(1.0f - (localX + 0.5f) / cellW);
                int view = cellRow * 2 + cellCol;
                mask[rowBase + gx] = classifyUpright(view, u, v);
            }
        }
        return mask;
    }

    /** Returns the camera view index (0..3) for an edge zone byte, or -1 otherwise. */
    static int edgeViewOf(byte zone) {
        int v = zone - ZONE_EDGE_BASE;
        return (v >= 0 && v < VIEW_COUNT) ? v : -1;
    }

    private static float clamp01(float x) {
        return x < 0f ? 0f : (x > 1f ? 1f : x);
    }
}
