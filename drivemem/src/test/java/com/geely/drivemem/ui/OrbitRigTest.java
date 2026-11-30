package com.geely.drivemem.ui;

import org.junit.Test;

import static org.junit.Assert.*;

/** OrbitRig: the geometry the Orbit view paints the four cameras with. */
public class OrbitRigTest {
    private static final float[] ROT = OrbitRig.rotations();
    private static final float[] LENS = OrbitRig.lenses();
    private static final float[][] VIEW = {
        ClipPlayerActivity.FRONT, ClipPlayerActivity.RIGHT,
        ClipPlayerActivity.REAR, ClipPlayerActivity.LEFT };

    private static double[] cell(int cam, double[] p) {
        return OrbitRig.cell(cam, p, ROT);
    }

    /** The direction camera cam looks: row z of its matrix. */
    private static double[] sight(int cam) {
        return new double[] { ROT[cam * 9 + 2], ROT[cam * 9 + 5], ROT[cam * 9 + 8] };
    }

    /** A point 3 m along the line a camera looks down. */
    private static double[] onAxis(int cam) {
        float[] pos = OrbitRig.positions();
        double[] z = sight(cam);
        return new double[] {
            pos[cam * 3] + 3 * z[0], pos[cam * 3 + 1] + 3 * z[1], pos[cam * 3 + 2] + 3 * z[2] };
    }

    @Test public void aPointOnTheCamerasAxisIsTheMiddleOfItsLens() {
        for (int cam = 0; cam < 4; cam++) {
            double[] c = cell(cam, onAxis(cam));
            assertEquals("cam " + cam, LENS[cam * 4], c[0], 1e-4);
            assertEquals("cam " + cam, LENS[cam * 4 + 1], c[1], 1e-4);
            assertEquals("cam " + cam, 0.0, c[2], 1e-3);
            // The middle of the lens is near the middle of the cell.
            assertEquals("cam " + cam, 0.5, c[0], 0.02);
            assertEquals("cam " + cam, 0.5, c[1], 0.02);
        }
    }

    @Test public void thePictureIsUpsideDownInTheCell() {
        // The clip arrives turned 180 degrees. A point above the front
        // camera's axis is lower in its cell, and a point to its right is
        // more to the left.
        double[] mid = onAxis(OrbitRig.FRONT);
        double[] at = cell(OrbitRig.FRONT, mid);
        double[] up = { mid[0], mid[1] + 1, mid[2] };
        double[] right = { mid[0] + 1, mid[1], mid[2] };
        assertTrue(cell(OrbitRig.FRONT, up)[1] < at[1] - 0.05);
        assertTrue(cell(OrbitRig.FRONT, right)[0] < at[0] - 0.05);
    }

    @Test public void theHorizonIsTheMountAngleFromTheMiddle() {
        // Far away to the camera's side, at the camera's own height: off its
        // axis by how far down it points.
        float[] pos = OrbitRig.positions();
        for (int cam = 0; cam < 4; cam++) {
            double w = Math.toRadians(OrbitRig.yawDeg(cam));
            double[] far = { pos[cam * 3] + 1000 * Math.sin(w), pos[cam * 3 + 1],
                             pos[cam * 3 + 2] + 1000 * Math.cos(w) };
            assertEquals("cam " + cam, OrbitRig.downDeg(cam),
                cell(cam, far)[2] * OrbitRig.LENS_MAX, 0.01);
        }
    }

    @Test public void theFrontCameraLooksNearlyLevelAndTheMirrorsDown() {
        // The numbers the pictures gave. The front camera is not 33 degrees
        // down (the car's own file) and not 26 (the old guess).
        assertEquals(12.4, OrbitRig.downDeg(OrbitRig.FRONT), 0.5);
        assertEquals(39.7, OrbitRig.downDeg(OrbitRig.REAR), 0.5);
        assertEquals(45.3, OrbitRig.downDeg(OrbitRig.RIGHT), 0.5);
        assertEquals(48.1, OrbitRig.downDeg(OrbitRig.LEFT), 0.5);
        // Each one looks to its own side, within a few degrees.
        for (int cam = 0; cam < 4; cam++) {
            double off = (OrbitRig.yawDeg(cam) - cam * 90 + 540) % 360 - 180;
            assertTrue("cam " + cam + " off " + off, Math.abs(off) < 5);
        }
    }

    @Test public void aLevelLineAheadIsLevelInTheFrontAndRearPicture() {
        // Two far points at the camera's height, 20 degrees each side of
        // where it looks: nearly the same height in the cell. With a roll of
        // 3 degrees a gate ahead leaned.
        float[] pos = OrbitRig.positions();
        for (int cam : new int[] { OrbitRig.FRONT, OrbitRig.REAR }) {
            double[] v = new double[2];
            for (int k = 0; k < 2; k++) {
                double w = Math.toRadians(OrbitRig.yawDeg(cam) + (k == 0 ? -20 : 20));
                v[k] = cell(cam, new double[] { pos[cam * 3] + 1000 * Math.sin(w), pos[cam * 3 + 1],
                    pos[cam * 3 + 2] + 1000 * Math.cos(w) })[1];
            }
            assertEquals("cam " + cam, v[0], v[1], 0.012);
        }
    }

    @Test public void theFrontCameraLooksStraightAhead() {
        // A gate dead ahead must be in the middle of the front view.
        assertEquals(0.0, OrbitRig.yawDeg(OrbitRig.FRONT), 1.0);
    }

    @Test public void theLensPutsItsEdgeFurtherOutThanAPlainFisheye() {
        // 90 degrees to the right of the front lens: the bend numbers put it
        // further out than angle x focal length, and still in the cell.
        double[] c = OrbitRig.lensCell(OrbitRig.FRONT, 1, 0, 0);
        double plain = LENS[0] - LENS[2] * Math.PI / 2;
        assertTrue(c[0] < plain);
        assertTrue("u " + c[0], c[0] >= 0);
        assertEquals(LENS[1], c[1], 1e-9);
        assertEquals(90.0 / OrbitRig.LENS_MAX, c[2], 1e-9);
    }

    private static double[] ray(double yawDeg, double pitchDownDeg) {
        double y = Math.toRadians(yawDeg), p = Math.toRadians(pitchDownDeg);
        return new double[] { Math.sin(y) * Math.cos(p), -Math.sin(p), Math.cos(y) * Math.cos(p) };
    }

    private static double weight(int cam, double[] r) {
        return OrbitRig.weight(cam, r[0], r[2], cell(cam, OrbitRig.surface(r[0], r[1], r[2])));
    }

    @Test public void everyRayLandsOnTheBall() {
        for (double[] r : new double[][] { ray(0, 0), ray(77, 30), ray(200, -20) }) {
            double[] p = OrbitRig.surface(r[0], r[1], r[2]);
            assertEquals(OrbitRig.BALL, Math.sqrt(p[0] * p[0]
                + (p[1] - OrbitRig.EYE) * (p[1] - OrbitRig.EYE) + p[2] * p[2]), 1e-9);
        }
    }

    @Test public void eachCameraOwnsItsOwnSide() {
        for (int own = 0; own < 4; own++) {
            double[] r = ray(own * 90, 15);
            assertEquals("cam " + own, 1.0, weight(own, r), 1e-9);
            for (int other = 0; other < 4; other++)
                if (other != own) assertEquals(own + " not " + other, 0.0, weight(other, r), 0.0);
        }
    }

    @Test public void aCameraDoesNotCountOffItsLens() {
        // Straight up is off the front camera's picture: it points 12
        // degrees down and its cell reaches about 50 degrees above level.
        double[] up = ray(0, -85);
        assertEquals(0.0, weight(OrbitRig.FRONT, up), 0.0);
    }

    @Test public void twoCamerasShareACornerAndTheMixHasNoStep() {
        // Turn round the front right corner. The front camera's share goes
        // from all to none with no jump, and only near the corner.
        double last = -1, max = 0;
        int mixed = 0;
        for (double deg = 30; deg <= 60; deg += 0.25) {
            double[] r = ray(deg, 15);
            double wf = weight(OrbitRig.FRONT, r), wr = weight(OrbitRig.RIGHT, r);
            assertTrue("a camera sees " + deg, wf + wr > 0);
            double share = wf / (wf + wr);
            if (deg == 30) assertEquals(1.0, share, 1e-9);
            if (deg == 45) assertEquals(0.5, share, 1e-9);
            if (deg == 60) assertEquals(0.0, share, 1e-9);
            if (share > 0 && share < 1) mixed++;
            if (last >= 0) max = Math.max(max, Math.abs(share - last));
            last = share;
        }
        assertTrue("largest step per quarter degree: " + max, max < 0.05);
        // Narrow: less than 20 degrees of the turn is a mix.
        assertTrue("mixed quarter degrees: " + mixed, mixed > 8 && mixed < 80);
    }

    @Test public void theUniformArraysHaveTheShaderLayout() {
        assertEquals(36, ROT.length);
        assertEquals(12, OrbitRig.positions().length);
        float[] ax = OrbitRig.axes();
        assertEquals(0f, ax[0], 1e-6f); assertEquals(1f, ax[1], 1e-6f);     // front: +z
        assertEquals(1f, ax[2], 1e-6f); assertEquals(0f, ax[3], 1e-6f);     // right: +x
        assertEquals(-1f, ax[5], 1e-6f);                                    // rear: -z
        assertEquals(-1f, ax[6], 1e-6f);                                    // left: -x
        assertEquals(16, LENS.length);
        assertArrayEquals(new float[] { 0, 0,  1, 1,  1, 0,  0, 1 }, OrbitRig.cells(), 0f);
        // Column order: the right camera's lens x is near world -z, and each
        // matrix only turns (its rows have length 1 and are square to each other).
        assertEquals(-1f, ROT[9 + 6], 0.01f);
        for (int cam = 0; cam < 4; cam++)
            for (int a = 0; a < 3; a++)
                for (int b = a; b < 3; b++) {
                    double dot = 0;
                    for (int k = 0; k < 3; k++) dot += ROT[cam * 9 + k * 3 + a] * ROT[cam * 9 + k * 3 + b];
                    assertEquals("cam " + cam, a == b ? 1.0 : 0.0, dot, 1e-5);
                }
    }

    // Where on the screen camera cam shows world point w: the viewpoint's
    // direction to the spot where cam's line of sight to w crosses the ball.
    private static double[] seenAt(int cam, double[] w) {
        float[] pos = OrbitRig.positions();
        double[] p = { pos[cam * 3], pos[cam * 3 + 1], pos[cam * 3 + 2] };
        double[] d = { w[0] - p[0], w[1] - p[1], w[2] - p[2] };
        double n = Math.sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2]);
        for (int k = 0; k < 3; k++) d[k] /= n;
        double[] o = { p[0], p[1] - OrbitRig.EYE, p[2] };
        double b = o[0] * d[0] + o[1] * d[1] + o[2] * d[2];
        double c = o[0] * o[0] + o[1] * o[1] + o[2] * o[2] - OrbitRig.BALL * OrbitRig.BALL;
        double t = -b + Math.sqrt(b * b - c);
        double[] x = { o[0] + t * d[0], o[1] + t * d[1], o[2] + t * d[2] };
        double m = Math.sqrt(x[0] * x[0] + x[1] * x[1] + x[2] * x[2]);
        return new double[] { x[0] / m, x[1] / m, x[2] / m };
    }

    @Test public void aWallDownTheStreetShowsOnceWhereRearAndRightMeet() {
        // A wall 15 m back, right of the car, near the rear/right seam. On a
        // 6 m ball the two cameras put it 15 degrees apart: it showed two times.
        double a = Math.toRadians(140);
        double[] w = { 15 * Math.sin(a), OrbitRig.EYE, 15 * Math.cos(a) };
        double[] r = seenAt(OrbitRig.RIGHT, w), q = seenAt(OrbitRig.REAR, w);
        double deg = Math.toDegrees(Math.acos(r[0] * q[0] + r[1] * q[1] + r[2] * q[2]));
        assertTrue("apart " + deg, deg < 6);
    }

    // ---- the screen: middle sharp, sides squeezed ----

    private static double yawDeg(double[] r) { return Math.toDegrees(Math.atan2(r[0], r[2])); }

    @Test public void theMiddleOfTheScreenLooksWhereTheViewPoints() {
        double[] r = OrbitRig.screenRay(0, 0, Math.toRadians(30), 0);
        assertEquals(30, yawDeg(r), 1e-9);
        assertEquals(0, r[1], 1e-9);
    }

    @Test public void theSideEdgesReachFarAround() {
        assertEquals(OrbitRig.EDGE, yawDeg(OrbitRig.screenRay(1, 0, 0, 0)), 1e-6);
        assertEquals(-OrbitRig.EDGE, yawDeg(OrbitRig.screenRay(-1, 0, 0, 0)), 1e-6);
    }

    @Test public void theMiddleIsSharpAndTheSidesSqueezed() {
        // Degrees per step of x: the same as a plain view near the middle,
        // several times more at the edge.
        double mid = yawDeg(OrbitRig.screenRay(0.01, 0, 0, 0)) / 0.01;
        double edge = (yawDeg(OrbitRig.screenRay(1, 0, 0, 0)) - yawDeg(OrbitRig.screenRay(0.99, 0, 0, 0))) / 0.01;
        assertEquals(OrbitRig.MID, mid, 0.1);
        assertTrue("edge " + edge + " mid " + mid, edge > 2 * mid);
    }

    @Test public void verticalLinesStayVertical() {
        for (double y : new double[] { -1, -0.3, 0.5, 1 })
            assertEquals(yawDeg(OrbitRig.screenRay(0.7, 0, 0, 0)), yawDeg(OrbitRig.screenRay(0.7, y, 0, 0.1)), 1e-9);
    }

    @Test public void lookingDownMovesThePictureNotTheVerticals() {
        double[] r = OrbitRig.screenRay(0, 0, 0, Math.toRadians(10));
        assertEquals(-10, Math.toDegrees(Math.asin(r[1])), 1e-6);
    }

    @Test public void theMirrorCamerasSeeLessSkyThanTheFront() {
        float[] top = OrbitRig.coverageTop(ROT);
        int n = OrbitRig.COVER;
        assertTrue("front " + top[0], top[0] > 30);                 // the front camera sees sky
        assertTrue("rear " + top[n / 2], top[n / 2] > 12 && top[n / 2] < 25);
        assertTrue("right " + top[n / 4], top[n / 4] > 10 && top[n / 4] < 22);
        assertTrue("left " + top[3 * n / 4], top[3 * n / 4] > 10 && top[3 * n / 4] < 22);
        // All the way round there is picture up to level and a little above.
        for (int k = 0; k < n; k++) assertTrue("at " + k + ": " + top[k], top[k] > 10);
    }

    // ---- one camera by itself ----

    @Test public void theMiddleOfASingleViewLooksToTheCamerasSideBelowLevel() {
        for (int cam = 0; cam < 4; cam++) {
            float[] m = OrbitRig.view(cam, VIEW[cam][1]);
            // The middle ray of the view (0, 0, 1) in the lens: column 2.
            double[] viaView = { m[6], m[7], m[8] };
            double w = Math.toRadians(cam * 90), d = Math.toRadians(VIEW[cam][1]);
            double[] dir = { Math.sin(w) * Math.cos(d), -Math.sin(d), Math.cos(w) * Math.cos(d) };
            for (int row = 0; row < 3; row++) {
                double direct = ROT[cam * 9 + row] * dir[0] + ROT[cam * 9 + 3 + row] * dir[1]
                    + ROT[cam * 9 + 6 + row] * dir[2];
                assertEquals("cam " + cam + " row " + row, direct, viaView[row], 1e-5);
            }
        }
    }

    @Test public void theTableNamesTheCameraItShows() {
        assertEquals(OrbitRig.FRONT, (int) ClipPlayerActivity.FRONT[0]);
        assertEquals(OrbitRig.RIGHT, (int) ClipPlayerActivity.RIGHT[0]);
        assertEquals(OrbitRig.REAR,  (int) ClipPlayerActivity.REAR[0]);
        assertEquals(OrbitRig.LEFT,  (int) ClipPlayerActivity.LEFT[0]);
    }

    @Test public void noSingleViewHasABlackPart() {
        // Every point of each view is on that camera's lens and in its cell.
        for (int cam = 0; cam < 4; cam++) {
            float[] m = OrbitRig.view(cam, VIEW[cam][1]);
            double tx = Math.tan(Math.toRadians(VIEW[cam][2]) / 2), ty = Math.tan(Math.toRadians(VIEW[cam][3]) / 2);
            for (int i = 0; i <= 40; i++)
                for (int j = 0; j <= 20; j++) {
                    double x = (i / 20.0 - 1) * tx, y = (j / 10.0 - 1) * ty, n = Math.sqrt(x * x + y * y + 1);
                    x /= n; y /= n; double z = 1 / n;
                    double[] c = OrbitRig.lensCell(cam,
                        m[0] * x + m[3] * y + m[6] * z,
                        m[1] * x + m[4] * y + m[7] * z,
                        m[2] * x + m[5] * y + m[8] * z);
                    String at = "cam " + cam + " at " + i + "," + j;
                    assertTrue(at, c[2] < 0.9);
                    assertTrue(at, c[0] > 0 && c[0] < 1 && c[1] > 0 && c[1] < 1);
                }
        }
    }
}
