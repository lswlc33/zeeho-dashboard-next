package io.github.lswlc33.zeehowebnext;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Offline journal boundary only. The HTTP connection/streams are the production NetworkHttp. */
final class AppLog {
    public static final List<NetworkRequest> networkRequests = Collections.synchronizedList(new ArrayList<>());
    public static NetworkRequest startNetwork(Object scope, String alias, String method) {
        NetworkRequest request = new NetworkRequest(alias, method);
        networkRequests.add(request);
        return request;
    }
    public static void resetNetworkRequests() { networkRequests.clear(); }
    public static final List<PlatformEvent> platformEvents = Collections.synchronizedList(new ArrayList<>());
    public static Scope application(Object context, String source) { return new Scope(); }
    public static void networkPlatform(Scope scope, String alias, String stage) {
        platformEvents.add(new PlatformEvent(alias, stage));
    }
    public static final class Scope {
        public Scope withRun(String run) { return this; }
    }
    public static final class PlatformEvent {
        public final String alias, stage;
        PlatformEvent(String alias, String stage) { this.alias = alias; this.stage = stage; }
    }
    public static final class NetworkRequest {
        public final String alias;
        public String method;
        public String phase = "queued";
        public int httpStatus;
        public int terminalCount;
        public boolean adopted;
        public boolean businessUnknown;
        private boolean terminal;
        NetworkRequest(String alias, String method) { this.alias = alias; this.method = method; }
        public synchronized void method(String value) { if (!terminal) method = value; }
        public synchronized void executing() { if (!terminal) phase = "executing"; }
        public synchronized void sent() { if (!terminal) phase = "io_started"; }
        public synchronized void headers(int status) { if (!terminal) { httpStatus = status; phase = "headers"; } }
        private synchronized void finish(String value) {
            if (terminal) return;
            terminal = true;
            terminalCount++;
            phase = value;
        }
        public synchronized void complete(String businessCode, boolean adopted, boolean businessUnknown) {
            if (terminal) return;
            this.adopted = adopted;
            this.businessUnknown = businessUnknown;
            finish("complete");
        }
        public void failed(String reason) { finish("failed"); }
        public void cancelled() { finish("cancelled"); }
        public void timeout() { finish("timeout"); }
        public void rejected() { finish("rejected"); }
    }
}
