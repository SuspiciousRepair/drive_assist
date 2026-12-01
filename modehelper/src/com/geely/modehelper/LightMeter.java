package com.geely.modehelper;

/** How bright the cameras see the world, for Drive Assist's "Follow the
 * light" (its controls/LightGate decides; this only measures).
 *
 * The number is the mean grey of one key frame of the four-camera picture,
 * 0 (black) to 255 (white). The cameras look down at the ground around the
 * car, so the number follows the light that falls on it. Measured on the car
 * on 2026-11-30 from 56 clip pictures: 100 outdoors 20 minutes before
 * sunset, 53 at sunset, 44 ten minutes after, 30 to 50 at night under street
 * lamps, 64 in a lit covered garage by day. The cameras' own exposure
 * control does not hide the change.
 *
 * The video is "TV range" (black is 16, white is 235; read from a clip's
 * header), and the numbers above are full range, so the mean is stretched.
 *
 * Plain Java, tested on a desktop JVM. */
final class LightMeter {
    private LightMeter() {}

    /** One reading goes to Drive Assist this often. A key frame comes every
     * second; the light does not change that fast, and each reading costs
     * a frame decode while no parked motion watch pays for it already. */
    static final long EVERY_MS = 5_000L;

    /** Mean of a grey picture (TV range bytes), as full range 0..255. */
    static int level(byte[] gray) {
        if (gray == null || gray.length == 0) return 0;
        long sum = 0;
        for (byte b : gray) sum += b & 0xff;
        return fullRange((double) sum / gray.length);
    }

    static int fullRange(double tvMean) {
        long v = Math.round((tvMean - 16.0) * 255.0 / 219.0);
        return (int) Math.max(0, Math.min(255, v));
    }

    /** Whether a reading is due: none yet, or the last one is old enough. */
    static boolean due(long lastMs, long nowMs) {
        return lastMs <= 0 || nowMs - lastMs >= EVERY_MS;
    }
}
