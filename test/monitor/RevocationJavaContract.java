package io.github.lswlc33.zeehowebnext;

/** Compiles the same static Java surface used by the notification consumer. */
public final class RevocationJavaContract {
    public static void main(String[] args) {
        MonitorIdentity.ReasonedRevocationListener listener = (context, event) -> {
            event.accountReasons.forEach(RevocationJavaContract::check);
            event.vehicleReasons.forEach(RevocationJavaContract::check);
        };
        MonitorIdentity.addReasonedRevocationListener(listener);
        MonitorIdentity.removeReasonedRevocationListener(listener);
        System.out.println("PASS Java reasoned revocation consumer compile and registration");
    }

    private static void check(String scope, MonitorIdentity.RevocationReason reason) {
        if (scope.isEmpty() || reason == null) throw new AssertionError("invalid revocation entry");
    }
}
