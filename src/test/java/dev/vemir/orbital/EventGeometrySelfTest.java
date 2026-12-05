package dev.vemir.orbital;

import java.util.List;

/** Dependency-free regression checks for the source-derived event geometry. */
public final class EventGeometrySelfTest {
    private EventGeometrySelfTest() {}

    public static void main(String[] args) {
        tsunamiReferencePoints();
        crystalBloomLayoutIsStable();
        System.out.println("Orbital event geometry checks passed.");
    }

    private static void tsunamiReferencePoints() {
        checkClose(9.0, TsunamiGeometry.TARGET_TIME, 1.0e-9, "target crossing time");
        checkClose(0.0, TsunamiGeometry.front(9.0), 1.0e-6, "front reaches target at 9s");
        checkClose(-900.0, TsunamiGeometry.front(0.0), 1.0e-6, "front starts 900 blocks offshore");
        TsunamiGeometry g = new TsunamiGeometry(0, 64, 0, 400.5, 0.5, 17.25f);
        check(g.surfaceLevel(0.0, 0.0, 10.2) > 0.0, "wave rises above target ground");
        check(Double.isFinite(g.playerEyeImpactTime(65.0)), "wave reaches player eye");
        double[] local = g.localCoordinates(g.worldX(123.0, -40.0), g.worldZ(123.0, -40.0));
        checkClose(123.0, local[0], 1.0e-6, "world/local along-wave transform");
        checkClose(-40.0, local[1], 1.0e-6, "world/local cross-wave transform");
    }

    private static void crystalBloomLayoutIsStable() {
        List<CrystalBloomGeometry.Spire> a = CrystalBloomGeometry.layout(0x12345678);
        List<CrystalBloomGeometry.Spire> b = CrystalBloomGeometry.layout(0x12345678);
        check(a.size() == 46, "original event has 46 spires");
        check(a.equals(b), "same seed produces identical spire positions");
        CrystalBloomGeometry.Spire heart = a.get(5);
        check(heart.radiusFromTarget() < 3.0, "central heart sits over the target");
        for (CrystalBloomGeometry.Spire spire : a) {
            check(spire.radiusFromTarget() < 180.0, "spires fit the original bloom field");
            check(spire.height() > 0.0, "spire height is positive");
        }
    }

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    private static void checkClose(double expected, double actual, double epsilon, String label) {
        check(Math.abs(expected - actual) <= epsilon, label + ": expected " + expected + ", got " + actual);
    }
}
