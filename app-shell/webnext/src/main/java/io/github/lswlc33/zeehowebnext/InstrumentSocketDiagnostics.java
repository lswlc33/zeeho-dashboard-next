package io.github.lswlc33.zeehowebnext;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.SocketTimeoutException;

public final class InstrumentSocketDiagnostics {
    private InstrumentSocketDiagnostics() { }

    public static String localIpv4(InetAddress address) {
        return address instanceof Inet4Address && (address.isSiteLocalAddress() || address.isLinkLocalAddress())
                ? address.getHostAddress() : "";
    }

    public static String errorCode(Exception error) {
        if (error == null) return "ok";
        String message = error.getMessage();
        if (message != null) {
            for (String code : new String[]{"ECONNREFUSED", "ETIMEDOUT", "ENETUNREACH", "EHOSTUNREACH",
                    "EADDRINUSE", "EADDRNOTAVAIL", "ECONNRESET", "EPERM", "EACCES"}) {
                if (message.contains(code)) return code;
            }
        }
        return error instanceof SocketTimeoutException ? "ETIMEDOUT" : error.getClass().getSimpleName();
    }
}
