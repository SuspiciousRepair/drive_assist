package com.geely.modehelper;

/**
 * Low-cost motion gate for the parked-monitoring pipeline.
 *
 * <p>This deliberately has no Android or camera dependency: callers provide a
 * small grayscale frame (one unsigned byte per pixel). It is intended to run
 * before object classification, so inference is only considered after a
 * sustained, spatially meaningful change. The gate does not decide whether an
 * object is a person, vehicle, or threat.</p>
 *
 * <p>The first frame establishes a background. While idle, that background
 * adapts slowly to gradual daylight changes. A near-whole-frame change is
 * treated as an exposure transition rather than motion, preventing a camera
 * auto-exposure adjustment from creating an event.</p>
 *
 * <p>Pixels that change on most samples -- leaves and branches in the wind,
 * a flag, rippling water -- are learned and left out of both counts. A
 * per-pixel flicker level rises 1/8 of the way to full on every sample
 * where the pixel changed since the last one, and falls 1/8 of the way to
 * zero when it did not; at or above NOISY the pixel does not count. At one
 * sample a second, a pixel that changes on more than ~40% of samples ends
 * up ignored, while a person crossing it changes it for a few samples and
 * is counted. Without this, plants in front of the camera at home made
 * every parked clip an "event" (2026-09-27).</p>
 */
final class MotionGate {
    static final class Result {
        final boolean active;
        final boolean began;
        final boolean ended;
        final int changedPixels;
        /** Peak changed pixel count in any camera's tight car-edge strip (0 when unmasked). */
        final int edgeChangedPixels;
        /** Camera view (0..3) with {@code edgeChangedPixels > 0}, or -1 if none. */
        final int edgeView;

        Result(boolean active, boolean began, boolean ended, int changedPixels) {
            this(active, began, ended, changedPixels, 0, -1);
        }

        Result(boolean active, boolean began, boolean ended, int changedPixels,
               int edgeChangedPixels, int edgeView) {
            this.active = active;
            this.began = began;
            this.ended = ended;
            this.changedPixels = changedPixels;
            this.edgeChangedPixels = edgeChangedPixels;
            this.edgeView = edgeView;
        }
    }

    private final int width;
    private final int height;
    private final int pixelThreshold;
    private final int minChangedPixels;
    private final int maxGlobalChangedPixels;
    private final int framesToStart;
    private final int framesToEnd;
    private final byte[] zoneMask;
    private final boolean maskCarBody;
    private final int[] background;
    private final byte[] previous;
    private final int[] flicker;
    private final int[] edgeCounts = new int[CarEdgeZones.VIEW_COUNT];
    static final int NOISY = 100;

    private boolean seeded;
    private boolean active;
    private int consecutiveMotion;
    private int consecutiveStill;

    MotionGate(int width, int height) {
        this(width, height, 18, Math.max(24, width * height / 250),
             width * height * 9 / 10, 2, 4, null, false);
    }

    /**
     * Creates a motion gate with precomputed 2x2 DVR car-edge zone metadata
     * ({@link CarEdgeZones}). When {@code maskCarBody} is true, static ego-car
     * body pixels are skipped in the motion loop and the global exposure limit
     * scales to the remaining active pixels.
     */
    static MotionGate withDvrZones(int width, int height, boolean maskCarBody) {
        byte[] mask = CarEdgeZones.buildDvrMask(width, height);
        int activePixels = 0;
        for (byte z : mask) {
            if (!maskCarBody || z != CarEdgeZones.ZONE_CAR_BODY) activePixels++;
        }
        int minChanged = Math.max(24, width * height / 250);
        int maxGlobal = Math.max(minChanged, activePixels * 9 / 10);
        return new MotionGate(width, height, 18, minChanged, maxGlobal, 2, 4, mask, maskCarBody);
    }

    MotionGate(int width, int height, int pixelThreshold, int minChangedPixels,
               int maxGlobalChangedPixels, int framesToStart, int framesToEnd) {
        this(width, height, pixelThreshold, minChangedPixels, maxGlobalChangedPixels,
             framesToStart, framesToEnd, null, false);
    }

    MotionGate(int width, int height, int pixelThreshold, int minChangedPixels,
               int maxGlobalChangedPixels, int framesToStart, int framesToEnd,
               byte[] zoneMask, boolean maskCarBody) {
        if (width <= 0 || height <= 0 || pixelThreshold <= 0
                || minChangedPixels <= 0 || maxGlobalChangedPixels < minChangedPixels
                || framesToStart <= 0 || framesToEnd <= 0) {
            throw new IllegalArgumentException("invalid motion-gate configuration");
        }
        if (zoneMask != null && zoneMask.length != width * height) {
            throw new IllegalArgumentException("zoneMask length does not match gate");
        }
        this.width = width;
        this.height = height;
        this.pixelThreshold = pixelThreshold;
        this.minChangedPixels = minChangedPixels;
        this.maxGlobalChangedPixels = maxGlobalChangedPixels;
        this.framesToStart = framesToStart;
        this.framesToEnd = framesToEnd;
        this.zoneMask = zoneMask;
        this.maskCarBody = maskCarBody;
        this.background = new int[width * height];
        this.previous = new byte[width * height];
        this.flicker = new int[width * height];
    }

    /** Processes exactly one grayscale frame. Callers must serialize calls. */
    Result accept(byte[] frame) {
        if (frame == null || frame.length != background.length) {
            throw new IllegalArgumentException("frame dimensions do not match gate");
        }
        if (!seeded) {
            for (int i = 0; i < frame.length; i++) {
                background[i] = frame[i] & 0xff;
                previous[i] = frame[i];
            }
            seeded = true;
            return new Result(false, false, false, 0);
        }

        int changed = 0;
        int interFrameChanged = 0;
        if (zoneMask != null) java.util.Arrays.fill(edgeCounts, 0);
        for (int i = 0; i < frame.length; i++) {
            byte z = zoneMask != null ? zoneMask[i] : CarEdgeZones.ZONE_SCENE;
            if (maskCarBody && z == CarEdgeZones.ZONE_CAR_BODY) continue;
            int now = frame[i] & 0xff;
            boolean stepped = Math.abs(now - (previous[i] & 0xff)) >= pixelThreshold;
            boolean noisy = flicker[i] >= NOISY;
            flicker[i] += stepped ? (255 - flicker[i] + 7) >> 3 : -((flicker[i] + 7) >> 3);
            if (noisy) continue;
            boolean bgChanged = Math.abs(now - background[i]) >= pixelThreshold;
            if (bgChanged) changed++;
            if (stepped) interFrameChanged++;
            if (z >= CarEdgeZones.ZONE_EDGE_BASE && (stepped || bgChanged)) {
                int ev = z - CarEdgeZones.ZONE_EDGE_BASE;
                if (ev < CarEdgeZones.VIEW_COUNT) edgeCounts[ev]++;
            }
        }

        // A global brightness jump is normally auto-exposure or a lighting
        // transition. Rebase immediately; a genuinely sustained object will
        // still be visible on the next frame against the new background.
        boolean global = changed > maxGlobalChangedPixels;
        boolean meaningful = !global && changed >= minChangedPixels;
        boolean began = false;
        boolean ended = false;

        int bestEdgePx = 0;
        int bestEdgeView = -1;
        if (zoneMask != null && !global) {
            for (int v = 0; v < CarEdgeZones.VIEW_COUNT; v++) {
                if (edgeCounts[v] > bestEdgePx) {
                    bestEdgePx = edgeCounts[v];
                    bestEdgeView = v;
                }
            }
        }

        if (!active && meaningful) {
            consecutiveMotion++;
            consecutiveStill = 0;
            if (!active && consecutiveMotion >= framesToStart) {
                active = true;
                began = true;
            }
        } else if (!active) {
            consecutiveMotion = 0;
        } else {
            // Once an event is active, compare adjacent samples rather than
            // the old background. A stationary person must not hold a clip
            // open forever merely because they remain visible in the frame.
            boolean moving = interFrameChanged >= minChangedPixels
                && interFrameChanged <= maxGlobalChangedPixels;
            if (moving) {
                consecutiveStill = 0;
            } else if (++consecutiveStill >= framesToEnd) {
                active = false;
                ended = true;
            }
        }

        // Do not absorb a moving object into the background. Idle frames adapt
        // slowly (1/8 per sample); exposure transitions rebase in one step.
        if (!active) {
            for (int i = 0; i < frame.length; i++) {
                int now = frame[i] & 0xff;
                // Rebase after an event tail so a stationary foreground object
                // is absorbed instead of immediately retriggering the gate.
                background[i] = ended || global ? now
                    : background[i] + ((now - background[i]) >> 3);
            }
        }
        System.arraycopy(frame, 0, previous, 0, frame.length);
        return new Result(active, began, ended, changed, bestEdgePx, bestEdgeView);
    }

    void reset() {
        java.util.Arrays.fill(flicker, 0);
        seeded = false;
        active = false;
        consecutiveMotion = 0;
        consecutiveStill = 0;
    }

    /** Nearest-sample shrink of a luma plane (one byte per pixel at
     * `pixelStride`, rows `rowStride` apart, the picture at `left`,`top`) into
     * `out`, `outW` x `outH`. Absolute reads: the buffer is left untouched. */
    static void shrink(java.nio.ByteBuffer y, int rowStride, int pixelStride, int left, int top,
                       int w, int h, byte[] out, int outW, int outH) {
        int base = y.position();
        for (int oy = 0; oy < outH; oy++) {
            int row = base + (top + oy * h / outH) * rowStride;
            for (int ox = 0; ox < outW; ox++)
                out[oy * outW + ox] = y.get(row + (left + ox * w / outW) * pixelStride);
        }
    }
}
