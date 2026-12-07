package com.geely.drivemem.ui;

/** Where the four cameras are on the car, and the surface the Orbit view
 * paints them on. Pure math, no Android: the shader gets its numbers from
 * here, and the tests check the same numbers.
 *
 * The Orbit view used to treat the four cameras as one point. They are up to
 * 4 m apart, so a thing near the car showed in two different places where two
 * cameras meet. Now each screen ray finds a point on a ball around the car,
 * and each camera looks at that point from its own place. Things about as far
 * away as the ball line up. The two cameras are mixed in a narrow band where
 * they meet, so there is no hard line.
 *
 * A flat floor was tried first and was worse: it bent every thing that
 * stands up (cars, trees, fences) and left a large dark patch under the car.
 *
 * Axes: x to the right, y up, z to the front. The origin is the middle of the
 * car, on the ground. Camera order is yaw order: front, right, rear, left. */
final class OrbitRig {
    static final int FRONT = 0, RIGHT = 1, REAR = 2, LEFT = 3;

    /** Height of the viewpoint above the ground, metres. */
    static final float EYE = 1.0f;
    /** Radius of the ball the picture is painted on, metres. A far thing and
     * a near thing cannot both line up. 6 m doubled the houses and walls down
     * the street (a wall 15 m back showed two times behind the car); 10 m
     * lines those up and looked as good at home, where walls are near. */
    static final float BALL = 10f;
    /** Width of the band where two cameras are mixed, as a part of the ray
     * (0.12 is about 7 degrees). Narrow on purpose: a wide one shows a thing
     * near a corner two times. */
    static final float BAND = 0.12f;

    /** How each camera is fitted, degrees: the side it looks to (0 = front,
     * 90 = right, seen from above), how far down it points, and its roll
     * about its own line of sight.
     *
     * These are the car's own 360-view calibration, but for one number: how
     * far down the front camera points. The car's file has 33 degrees, and
     * clips from this car say 12 (the way the picture moves as the car
     * drives straight, and the same things seen by two cameras).
     *
     * The side the front and rear cameras look to, and their roll, were also
     * turned once, to agree with the mirror cameras. That was wrong: a gate
     * dead ahead showed to the right of the middle, and its bars leaned.
     * Measured again three ways (the travel direction while driving, the
     * lines of a parking garage, upright bars), the car's file is right. */
    private static final float[][] MOUNT = {
        {  -0.72f, 12.40f, -0.42f },   // front, in the grille
        {  86.82f, 45.33f, -2.88f },   // right mirror
        {-176.63f, 39.67f,  1.46f },   // rear, above the plate
        { -91.64f, 48.11f, -0.69f },   // left mirror
    };

    /** Camera positions, metres. Sideways and height are the car's own
     * calibration. Front to rear is the car's size (4.14 m): the calibration
     * has the rear camera 4.75 m behind the front one, more than the car. */
    private static final float[][] POS = {
        { -0.005f, 0.688f,  2.00f },
        {  1.032f, 0.949f,  0.32f },
        { -0.053f, 0.547f, -2.05f },
        { -1.032f, 0.959f,  0.36f },
    };

    /** The lens of each camera, in parts of its cell in the clip: where its
     * middle is (x, y) and its focal length (x, y). From the car's own
     * calibration (1280 x 720, the middle rows of the 1280 x 800 sensor that
     * fills the cell). */
    private static final float[][] LENS = {
        { 0.50888f, 0.51040f, 0.25054f, 0.39396f },
        { 0.49826f, 0.49840f, 0.25151f, 0.40309f },
        { 0.48708f, 0.51053f, 0.25440f, 0.39134f },
        { 0.51662f, 0.49853f, 0.25168f, 0.40294f },
    };

    /** How the lens bends: a ray at angle a (radians) from the middle of the
     * lens lands at a * (1 + K0 a^2 + K1 a^4 + K2 a^6 + K3 a^8) focal lengths
     * from the middle of the picture. The same for all four cameras. */
    static final float[] K = { 0.073141f, 0.034577f, -0.024353f, 0.004426f };
    /** The lens shows nothing past this angle from its middle, degrees. */
    static final float LENS_MAX = 98f;

    /** Shape of the Orbit picture on the screen: a wide stripe. */
    static final float ASPECT = 3.2f;
    /** Degrees from the middle to the side edge of the screen is
     * MID * x + (EDGE - MID) * x^3, x from 0 (middle) to 1 (edge). Near the
     * middle that is MID degrees per half screen, the same as a plain view;
     * toward the edges it grows, so the sides are squeezed and the stripe
     * shows EDGE degrees each way. A thing coming from a side shows early and
     * takes its true shape as it turns to the middle. */
    static final float MID = 75f, EDGE = 110f;

    private OrbitRig() { }

    /** The world direction (length 1) for a point on the screen, x and y
     * from -1 to 1 (y up). Vertical lines stay vertical: the yaw depends on
     * x only, and the pitch moves the picture up and down like a shift lens
     * instead of turning it. pitch is positive looking down. The same steps
     * as FRAG_ORBIT. */
    static double[] screenRay(double x, double y, double yawRad, double pitchRad) {
        double ax = Math.abs(x), mid = Math.toRadians(MID), edge = Math.toRadians(EDGE);
        double yw = yawRad + Math.signum(x) * (mid * ax + (edge - mid) * ax * ax * ax);
        double t = y * mid / ASPECT - Math.tan(pitchRad);
        double sx = Math.sin(yw), cz = Math.cos(yw), n = Math.sqrt(1 + t * t);
        return new double[] { sx / n, t / n, cz / n };
    }

    /** Elevations, degrees, of the top of the picture: COVER entries, one per
     * 360/COVER degrees of yaw from the front. Above it no camera sees (the
     * mirror cameras point down and see about 15 degrees above level),
     * and the view fades to black there instead of showing a jagged edge. */
    static final int COVER = 128;
    /** The range the table is stored in, in an 8-bit texture. */
    static final float COVER_LO = -20f, COVER_HI = 40f;

    static float[] coverageTop(float[] rot) {
        float[] out = new float[COVER];
        for (int k = 0; k < COVER; k++) {
            double yw = k * 2 * Math.PI / COVER;
            out[k] = COVER_LO;
            int steps = Math.round((COVER_HI - COVER_LO) * 4f);
            for (int s = 0; s <= steps; s++) {
                double el = COVER_HI - s * 0.25;
                double e = Math.toRadians(el);
                double rx = Math.sin(yw) * Math.cos(e), ry = Math.sin(e), rz = Math.cos(yw) * Math.cos(e);
                double[] p = surface(rx, ry, rz);
                double ws = 0;
                for (int cam = 0; cam < 4; cam++)
                    ws += weight(cam, rx, rz, cell(cam, p, rot));
                if (ws > 0.5) { out[k] = (float) el; break; }
            }
        }
        return out;
    }

    /** The four positions, x y z each, for a vec3[4] uniform. */
    static float[] positions() {
        float[] out = new float[12];
        for (int i = 0; i < 4; i++) System.arraycopy(POS[i], 0, out, i * 3, 3);
        return out;
    }

    /** The direction each camera looks, on the ground plane (x, z), for a
     * vec2[4] uniform. The camera whose direction is nearest the ray shows. */
    static float[] axes() {
        float[] out = new float[8];
        for (int i = 0; i < 4; i++) {
            double w = i * Math.PI / 2;
            out[i * 2]     = (float) Math.sin(w);
            out[i * 2 + 1] = (float) Math.cos(w);
        }
        return out;
    }

    /** The four lenses, x y focal-x focal-y each, for a vec4[4] uniform. */
    static float[] lenses() {
        float[] out = new float[16];
        for (int i = 0; i < 4; i++) System.arraycopy(LENS[i], 0, out, i * 4, 4);
        return out;
    }

    /** The cell of each camera in the 2x2 clip (column, row; row 0 is the
     * bottom), for a vec2[4] uniform: front bottom left, right top right,
     * rear bottom right, left top left. */
    static float[] cells() { return new float[] { 0, 0,  1, 1,  1, 0,  0, 1 }; }

    /** Rows: the x (right), y (up) and z (line of sight) of something that
     * looks to side yaw, down degrees below level, rolled by roll. */
    private static double[][] frame(double yawDeg, double downDeg, double rollDeg) {
        double w = Math.toRadians(yawDeg), m = Math.toRadians(downDeg), r = Math.toRadians(rollDeg);
        double cw = Math.cos(w), sw = Math.sin(w), cm = Math.cos(m), sm = Math.sin(m);
        double cr = Math.cos(r), sr = Math.sin(r);
        // Turn to the side, then tip down, then roll.
        double[] x = { cw, 0, -sw }, y = { sw * sm, cm, cw * sm }, z = { sw * cm, -sm, cw * cm };
        double[][] f = new double[3][3];
        for (int k = 0; k < 3; k++) {
            f[0][k] =  cr * x[k] + sr * y[k];
            f[1][k] = -sr * x[k] + cr * y[k];
            f[2][k] = z[k];
        }
        return f;
    }

    private static double[][] mount(int cam) {
        return frame(MOUNT[cam][0], MOUNT[cam][1], MOUNT[cam][2]);
    }

    /** The side camera cam looks to and how far down, degrees. */
    static float yawDeg(int cam)  { return MOUNT[cam][0]; }
    static float downDeg(int cam) { return MOUNT[cam][1]; }

    /** World direction to lens direction for each camera, as four mat3 in
     * column order (what glUniformMatrix3fv takes with transpose = false).
     * The lens looks along +z, its x is to its right and its y is up. */
    static float[] rotations() {
        float[] out = new float[36];
        for (int i = 0; i < 4; i++) {
            double[][] r = mount(i);
            for (int col = 0; col < 3; col++)
                for (int row = 0; row < 3; row++)
                    out[i * 9 + col * 3 + row] = (float) r[row][col];
        }
        return out;
    }

    /** For one camera shown by itself: a mat3 in column order that takes a
     * ray of a level view (x right, y up, z ahead) to the direction in that
     * camera's lens. The view looks straight to the camera's side of the car
     * (front, right, rear, left), downDeg below level, with no roll, so
     * things that stand up are upright on the screen. */
    static float[] view(int cam, double downDeg) {
        double[][] r = mount(cam), v = frame(cam * 90.0, downDeg, 0);
        float[] out = new float[9];
        for (int col = 0; col < 3; col++)
            for (int row = 0; row < 3; row++)
                out[col * 3 + row] = (float) (r[row][0] * v[col][0] + r[row][1] * v[col][1] + r[row][2] * v[col][2]);
        return out;
    }

    /** The world point a ray from the viewpoint lands on: the ball. The
     * ray must have length 1. */
    static double[] surface(double rx, double ry, double rz) {
        return new double[] { rx * BALL, EYE + ry * BALL, rz * BALL };
    }

    /** Where camera cam sees world point p: {u, v, rad}. u and v are in the
     * camera's cell, 0..1; rad is 1 at the edge of the lens. The same steps
     * as FRAG_ORBIT, for the tests. */
    static double[] cell(int cam, double[] p, float[] rot) {
        double dx = p[0] - POS[cam][0], dy = p[1] - POS[cam][1], dz = p[2] - POS[cam][2];
        double n = Math.sqrt(dx * dx + dy * dy + dz * dz);
        dx /= n; dy /= n; dz /= n;
        int o = cam * 9;
        return lensCell(cam,
            rot[o] * dx + rot[o + 3] * dy + rot[o + 6] * dz,
            rot[o + 1] * dx + rot[o + 4] * dy + rot[o + 7] * dz,
            rot[o + 2] * dx + rot[o + 5] * dy + rot[o + 8] * dz);
    }

    /** Where a direction in camera cam's lens (length 1) lands in its cell:
     * {u, v, rad}. The clip arrives turned 180 degrees, so right in the lens
     * is left in the cell and up is down. The same steps as FRAG_ORBIT and
     * FRAG_DEWARP. */
    static double[] lensCell(int cam, double x, double y, double z) {
        double a = Math.acos(Math.max(-1, Math.min(1, z))), a2 = a * a;
        double bent = a * (1 + a2 * (K[0] + a2 * (K[1] + a2 * (K[2] + a2 * K[3]))));
        double dl = Math.hypot(x, y);
        double s = dl > 1e-6 ? bent / dl : 1;
        float[] l = LENS[cam];
        return new double[] { l[0] - l[2] * x * s, l[1] - l[3] * y * s, a / Math.toRadians(LENS_MAX) };
    }

    /** How much camera cam counts for a ray (length 1): all of it where the
     * ray points most to that camera's side, none where another camera's side
     * is nearer by more than BAND, and a smooth mix between. Nothing where
     * the point is off its lens or off its cell. The same steps as FRAG_ORBIT. */
    static double weight(int cam, double rx, double rz, double[] cell) {
        if (cell[2] > 1.0 || cell[0] < 0 || cell[0] > 1 || cell[1] < 0 || cell[1] > 1) return 0;
        double w = cam * Math.PI / 2;
        double mine = rx * Math.sin(w) + rz * Math.cos(w);
        double best = Math.max(Math.abs(rx), Math.abs(rz));
        return smooth(0, 1, 1 - (best - mine) / BAND);
    }

    private static double smooth(double a, double b, double x) {
        double t = Math.max(0, Math.min(1, (x - a) / (b - a)));
        return t * t * (3 - 2 * t);
    }
}
