package com.geely.modehelper;

/** Dependency-free test runner for {@link CarEdgeZones}. */
public final class CarEdgeZonesTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        int w = 480, h = 200;
        byte[] mask = CarEdgeZones.buildDvrMask(w, h);
        check(mask.length == w * h, "mask length must match 480x200");

        int bodyCount = 0;
        int[] edgeCount = new int[CarEdgeZones.VIEW_COUNT];
        for (byte z : mask) {
            if (z == CarEdgeZones.ZONE_CAR_BODY) bodyCount++;
            int ev = CarEdgeZones.edgeViewOf(z);
            if (ev >= 0) edgeCount[ev]++;
        }
        check(bodyCount > 0 && bodyCount < (w * h) / 3,
              "car-body mask must cover a sensible fraction of the frame: " + bodyCount);
        for (int v = 0; v < CarEdgeZones.VIEW_COUNT; v++) {
            check(edgeCount[v] > 500, "view " + v + " must have a non-trivial edge strip: " + edgeCount[v]);
        }

        // Because DVR quadrants arrive upside down (180 degrees), the bottom of
        // the upright rear camera (car bumper / license plate at v ~ 0.96) sits
        // near the TOP of the bottom-right cell (gy ~ 102, gx ~ 360).
        byte rearBody = mask[102 * w + 360];
        check(rearBody == CarEdgeZones.ZONE_CAR_BODY,
              "rear bumper/plate pixel must classify as ZONE_CAR_BODY, got " + rearBody);

        // Just below that in raw coordinates (v ~ 0.86 -> localY ~ 14 -> gy = 114)
        // is the tight rear car-edge contact strip (view 3).
        byte rearEdge = mask[114 * w + 360];
        check(CarEdgeZones.edgeViewOf(rearEdge) == CarEdgeZones.VIEW_REAR,
              "rear contact strip pixel must map to VIEW_REAR, got " + rearEdge);

        // Upper driveway in rear view (v ~ 0.30 -> localY ~ 70 -> gy = 170) is ordinary scene.
        byte rearScene = mask[170 * w + 360];
        check(rearScene == CarEdgeZones.ZONE_SCENE,
              "distant rear driveway pixel must be ZONE_SCENE, got " + rearScene);

        // Odd dimensions must be rejected cleanly.
        boolean threw = false;
        try { CarEdgeZones.buildDvrMask(481, 200); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "odd width must throw IllegalArgumentException");
    }
}
