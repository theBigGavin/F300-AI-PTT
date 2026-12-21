import com.f300.aiptt.piperstream.ThermalGovernor;

/** Host-side deterministic policy checks; no Android or native dependency. */
public final class ThermalGovernorTest {
    private static int assertions = 0;

    private static void expect(boolean condition, String label) {
        assertions++;
        if (!condition) throw new AssertionError(label);
    }

    private static ThermalGovernor.Reading r(double cpu, double battery) {
        return ThermalGovernor.Reading.valid(cpu, battery);
    }

    public static void main(String[] args) {
        final ThermalGovernor g = new ThermalGovernor();
        expect(g.current() == ThermalGovernor.Level.NORMAL, "initial normal");
        expect(ThermalGovernor.actionFor(g.observe(r(69.9, 39.9))) == ThermalGovernor.Action.ALLOW, "below warm");
        expect(g.current() == ThermalGovernor.Level.NORMAL, "still normal");
        expect(g.observe(r(70.0, 30.0)) == ThermalGovernor.Level.WARM, "cpu warm boundary");
        expect(ThermalGovernor.actionFor(g.current()) == ThermalGovernor.Action.ALLOW, "warm allows");
        expect(g.observe(r(70.0, 40.0)) == ThermalGovernor.Level.WARM, "battery warm");
        expect(g.observe(r(78.0, 30.0)) == ThermalGovernor.Level.HOT, "cpu hot boundary");
        expect(ThermalGovernor.actionFor(g.current()) == ThermalGovernor.Action.FALLBACK, "hot fallback");
        expect(g.observe(r(43.0, 43.0)) == ThermalGovernor.Level.HOT, "battery hot boundary");
        expect(g.observe(r(85.0, 30.0)) == ThermalGovernor.Level.CRITICAL, "cpu critical boundary");
        expect(ThermalGovernor.actionFor(g.current()) == ThermalGovernor.Action.ABORT, "critical abort");
        expect(g.observe(r(46.0, 46.0)) == ThermalGovernor.Level.CRITICAL, "battery critical boundary");

        // Hysteresis: cooling from CRITICAL requires below critical minus hysteresis before
        // even one level is released, and must then pass each lower exit band.
        expect(g.observe(r(84.9, 30.0)) == ThermalGovernor.Level.CRITICAL, "hysteresis holds critical");
        expect(g.observe(r(80.0, 44.0)) == ThermalGovernor.Level.CRITICAL, "exact exit boundary holds");
        expect(g.observe(r(79.9, 43.9)) == ThermalGovernor.Level.HOT, "drops to hot");
        expect(g.observe(r(75.0, 30.0)) == ThermalGovernor.Level.HOT, "hot hysteresis holds");
        expect(g.observe(r(72.9, 40.9)) == ThermalGovernor.Level.WARM, "drops to warm");
        expect(g.observe(r(66.0, 30.0)) == ThermalGovernor.Level.WARM, "warm hysteresis holds");
        expect(g.observe(r(64.9, 37.9)) == ThermalGovernor.Level.NORMAL, "returns normal");
        expect(g.observe(ThermalGovernor.Reading.invalid()) == ThermalGovernor.Level.NORMAL, "invalid retains state");

        // One hot sensor is sufficient regardless of the other sensor reading.
        expect(g.observe(r(30.0, 46.0)) == ThermalGovernor.Level.CRITICAL, "battery alone critical");
        expect(g.observe(r(30.0, 40.0)) == ThermalGovernor.Level.WARM, "battery cooling two steps");
        expect(g.observe(r(30.0, 30.0)) == ThermalGovernor.Level.NORMAL, "battery cool normal");
        expect(g.observe(r(78.0, 20.0)) == ThermalGovernor.Level.HOT, "cpu alone hot");
        expect(g.observe(ThermalGovernor.Reading.invalid()) == ThermalGovernor.Level.HOT, "invalid never clears alarm");

        boolean rejected = false;
        try {
            new ThermalGovernor.Thresholds(80, 70, 90, 40, 43, 46, 5, 2);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        expect(rejected, "invalid threshold ordering rejected");
        System.out.println("ThermalGovernorTest PASS assertions=" + assertions);
    }
}
