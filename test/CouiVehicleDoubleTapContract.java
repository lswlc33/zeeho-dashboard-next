package io.github.lswlc33.zeehowebnext;

import java.util.List;

/** Synthetic pointer streams only: no Android, account, Bluetooth, network or vehicle access. */
public final class CouiVehicleDoubleTapContract {
    private static int checks;
    private static final Object ID = List.of("synthetic-account", "synthetic-vehicle", "epoch-1");
    private static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    private static CouiVehicleDoubleTapPolicy fresh() {
        return new CouiVehicleDoubleTapPolicy(500, 40, 300, 8, 40);
    }
    private static boolean event(CouiVehicleDoubleTapPolicy p, Object identity, int action,
            long time, int count, long pointer, float x, float y) {
        return p.onEvent(identity, action, time, count, pointer, x, y);
    }
    private static boolean event(CouiVehicleDoubleTapPolicy p, int action, long time, float x, float y) {
        return event(p, ID, action, time, 1, 7, x, y);
    }
    private static void first(CouiVehicleDoubleTapPolicy p) {
        check(!event(p, 0, 1000, 10, 20), "first down cannot navigate");
        check(!event(p, 1, 1050, 10, 20), "single tap cannot navigate");
    }
    private static void second(CouiVehicleDoubleTapPolicy p, boolean expected, String message) {
        check(!event(p, 0, 1150, 11, 21), message + ": second down must reach renderer");
        check(event(p, 1, 1200, 11, 21) == expected, message + ": second up");
    }
    private static void validAndBoundaries() {
        CouiVehicleDoubleTapPolicy p = fresh(); first(p); second(p, true, "two short taps");
        check(!event(p, 1, 1201, 11, 21), "repeated up cannot reopen");
        check(!event(p, 0, 1300, 10, 20), "third tap begins a new pair");
        check(!event(p, 1, 1350, 10, 20), "triple tap does not navigate twice");
        check(!event(p, 0, 1450, 10, 20), "fourth down stays passive");
        check(event(p, 1, 1500, 10, 20), "new complete pair can navigate again");
        for (long gap : new long[]{40, 300}) {
            p = fresh(); first(p);
            check(!event(p, 0, 1050 + gap, 50, 20), "inclusive gap and distance down");
            check(event(p, 1, 1100 + gap, 50, 20), "inclusive gap/double-tap slop boundary");
        }
        for (long gap : new long[]{0, 39, 301, 1000}) {
            p = fresh(); first(p);
            check(!event(p, 0, 1050 + gap, 10, 20), "invalid gap down stays passive");
            check(!event(p, 1, 1100 + gap, 10, 20), "gap outside configured interval rejected");
        }
        p = fresh(); first(p);
        check(!event(p, 0, 1150, 50.1f, 20), "distant down cannot navigate");
        check(!event(p, 1, 1200, 50.1f, 20), "distant second tap rejected");
        p = fresh();
        check(!event(p, 0, 1000, 10, 20), "jitter down");
        check(!event(p, 2, 1025, 18, 20), "touch slop edge remains a tap");
        check(!event(p, 1, 1050, 18, 20), "jitter first up");
        second(p, true, "small jitter");
    }
    private static void rejectedSequences() {
        for (boolean secondStroke : new boolean[]{false, true}) {
            for (int fault = 0; fault < 8; fault++) {
                CouiVehicleDoubleTapPolicy p = fresh();
                if (secondStroke) first(p);
                long start = secondStroke ? 1150 : 1000;
                check(!event(p, 0, start, 10, 20), "fault stroke down");
                switch (fault) {
                    case 0 -> {
                        check(!event(p, 2, start + 20, 19, 20), "drag beyond touch slop");
                        check(!event(p, 2, start + 30, 10, 20), "out-and-back cannot revive drag");
                    }
                    case 1 -> check(!event(p, 2, start + 500, 10, 20), "long hold cancelled");
                    case 2 -> check(!event(p, ID, 5, start + 20, 2, 7, 10, 20), "second pointer cancels");
                    case 3 -> check(!event(p, ID, 6, start + 20, 2, 7, 10, 20), "pointer-up tail cancels");
                    case 4 -> check(!event(p, 3, start + 20, 10, 20), "cancel clears candidate");
                    case 5 -> check(!event(p, ID, 2, start + 20, 1, 8, 10, 20), "pointer replacement rejected");
                    case 6 -> check(!event(p, 2, start + 20, Float.NaN, 20), "invalid coordinate rejected");
                    case 7 -> check(!event(p, 2, start - 1, 10, 20), "clock rollback rejected");
                    default -> throw new AssertionError();
                }
                check(!event(p, 1, start + (fault == 1 ? 550 : 50), 10, 20), "fault stroke up cannot navigate");
                if (!secondStroke) {
                    check(!event(p, 0, start + 650, 10, 20), "tap after fault starts new pair");
                    check(!event(p, 1, start + 700, 10, 20), "fault cannot serve as first tap");
                }
            }
            CouiVehicleDoubleTapPolicy p = fresh();
            if (secondStroke) first(p);
            long start = secondStroke ? 1150 : 1000;
            check(!event(p, 0, start, 10, 20), "long press down");
            check(!event(p, 1, start + 500, 10, 20), "long press rejected without MOVE");
        }
        CouiVehicleDoubleTapPolicy p = fresh();
        check(!event(p, 0, 1000, 10, 20), "missing-up first down");
        check(!event(p, 0, 1150, 10, 20), "unexpected down cannot complete first stroke");
        check(!event(p, 1, 1200, 10, 20), "only one completed stroke after missing up");
        p = fresh(); first(p);
        check(!event(p, 0, 1150, 10, 20), "second down before far final up");
        check(!event(p, 1, 1200, 25, 20), "UP position itself must pass slop");
    }
    private static void identityAndReset() {
        Object other = List.of("synthetic-account", "synthetic-vehicle", "epoch-2");
        CouiVehicleDoubleTapPolicy p = fresh(); first(p);
        check(!event(p, other, 0, 1150, 1, 7, 10, 20), "identity switch down");
        check(!event(p, other, 1, 1200, 1, 7, 10, 20), "old first tap cannot cross epoch");
        check(!event(p, other, 0, 1300, 1, 9, 10, 20), "new pointer allowed for separate stroke");
        check(event(p, other, 1, 1350, 1, 9, 10, 20), "new identity needs its own complete pair");
        p = fresh(); first(p);
        check(!event(p, 0, 1150, 10, 20), "identity mid-stroke down");
        check(!event(p, other, 1, 1200, 1, 7, 10, 20), "identity switch before UP cancels");
        p = fresh(); first(p); p.reset(); second(p, false, "disable/dispose clears first tap");
        p = fresh(); first(p);
        Object equalIdentity = List.of("synthetic-account", "synthetic-vehicle", "epoch-1");
        check(!event(p, equalIdentity, 0, 1150, 1, 7, 10, 20), "value-equal identity down");
        check(event(p, equalIdentity, 1, 1200, 1, 7, 10, 20), "recomposition value equality preserves valid pair");
        p.reset();
        check(!event(p, ID, 1, -1, 1, 7, 10, 20), "negative time rejected");
    }
    private static void invalidConfiguration() {
        for (float slop : new float[]{-1, Float.NaN, Float.POSITIVE_INFINITY}) {
            try { new CouiVehicleDoubleTapPolicy(500, 40, 300, slop, 40); throw new AssertionError("invalid slop accepted"); }
            catch (IllegalArgumentException expected) { checks++; }
        }
        try { new CouiVehicleDoubleTapPolicy(500, 301, 300, 8, 40); throw new AssertionError("invalid timing accepted"); }
        catch (IllegalArgumentException expected) { checks++; }
    }
    public static void main(String[] args) {
        validAndBoundaries(); rejectedSequences(); identityAndReset(); invalidConfiguration();
        System.out.println("COUI vehicle double-tap synthetic policy PASS (" + checks + " checks)");
    }
}
