package io.github.lswlc33.zeehowebnext;

import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.Permission;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** Transport metadata only; raw URL, headers and payload bytes are never sent to the journal. */
public final class NetworkHttp {
    private NetworkHttp() { }
    public static AppLog.NetworkRequest start(String fixedAlias, String method) {
        return AppLog.startNetwork(null, fixedAlias, method);
    }
    public static HttpURLConnection open(URL url, String fixedAlias) throws IOException {
        AppLog.NetworkRequest log = start(fixedAlias, "GET");
        try { return new Observed((HttpURLConnection) url.openConnection(), log); }
        catch (IOException | RuntimeException failure) { log.failed("transport_error"); throw failure; }
    }
    private static final class Observed extends HttpURLConnection {
        private final HttpURLConnection owner;
        private final AppLog.NetworkRequest log;
        private final AtomicBoolean disconnected = new AtomicBoolean();
        private int status;
        Observed(HttpURLConnection owner, AppLog.NetworkRequest log) {
            super(owner.getURL()); this.owner = owner; this.log = log; log.executing();
        }
        private void failed(IOException failure) {
            if (Thread.currentThread().isInterrupted()) log.cancelled();
            else if (failure instanceof java.net.SocketTimeoutException) log.timeout();
            else log.failed("transport_error");
        }
        @Override public void connect() throws IOException {
            log.sent(); try { owner.connect(); } catch (IOException failure) { failed(failure); throw failure; }
        }
        @Override public void disconnect() {
            if (!disconnected.compareAndSet(false, true)) return;
            if (Thread.currentThread().isInterrupted() || status == 0) log.cancelled();
            else log.complete("", false, true);
            owner.disconnect();
        }
        @Override public boolean usingProxy() { return owner.usingProxy(); }
        @Override public int getResponseCode() throws IOException {
            log.sent();
            try { int code = owner.getResponseCode(); status = code; log.headers(code); return code; }
            catch (IOException failure) { failed(failure); throw failure; }
        }
        @Override public String getResponseMessage() throws IOException { return owner.getResponseMessage(); }
        @Override public InputStream getInputStream() throws IOException {
            log.sent();
            try { if (status == 0) getResponseCode(); return watch(owner.getInputStream()); }
            catch (IOException failure) { failed(failure); throw failure; }
        }
        @Override public InputStream getErrorStream() { return watch(owner.getErrorStream()); }
        private InputStream watch(InputStream stream) {
            if (stream == null) return null;
            return new FilterInputStream(stream) {
                @Override public int read() throws IOException {
                    try { int n = in.read(); if (n < 0) log.complete("", false, true); return n; }
                    catch (IOException failure) { failed(failure); throw failure; }
                }
                @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                    try { int n = in.read(bytes, offset, length); if (n < 0) log.complete("", false, true); return n; }
                    catch (IOException failure) { failed(failure); throw failure; }
                }
                @Override public void close() throws IOException {
                    try { in.close(); log.complete("", false, true); }
                    catch (IOException failure) { failed(failure); throw failure; }
                }
            };
        }
        @Override public OutputStream getOutputStream() throws IOException {
            log.sent();
            try {
                return new FilterOutputStream(owner.getOutputStream()) {
                    @Override public void flush() throws IOException { try { out.flush(); } catch(IOException failure) { failed(failure); throw failure; } }
                    @Override public void close() throws IOException { try { out.close(); } catch(IOException failure) { failed(failure); throw failure; } }
                    @Override public void write(int value) throws IOException { try { out.write(value); } catch(IOException failure) { failed(failure); throw failure; } }
                    @Override public void write(byte[] bytes, int offset, int length) throws IOException { try { out.write(bytes,offset,length); } catch(IOException failure) { failed(failure); throw failure; } }
                };
            } catch (IOException failure) { failed(failure); throw failure; }
        }
        @Override public void setRequestMethod(String value) throws java.net.ProtocolException { owner.setRequestMethod(value); log.method(value); }
        @Override public String getRequestMethod() { return owner.getRequestMethod(); }
        @Override public void setRequestProperty(String key, String value) { owner.setRequestProperty(key,value); }
        @Override public void addRequestProperty(String key, String value) { owner.addRequestProperty(key,value); }
        @Override public String getRequestProperty(String key) { return owner.getRequestProperty(key); }
        @Override public Map<String,List<String>> getRequestProperties() { return owner.getRequestProperties(); }
        @Override public void setConnectTimeout(int value) { owner.setConnectTimeout(value); }
        @Override public int getConnectTimeout() { return owner.getConnectTimeout(); }
        @Override public void setReadTimeout(int value) { owner.setReadTimeout(value); }
        @Override public int getReadTimeout() { return owner.getReadTimeout(); }
        @Override public void setDoInput(boolean value) { owner.setDoInput(value); }
        @Override public boolean getDoInput() { return owner.getDoInput(); }
        @Override public void setDoOutput(boolean value) { owner.setDoOutput(value); }
        @Override public boolean getDoOutput() { return owner.getDoOutput(); }
        @Override public void setUseCaches(boolean value) { owner.setUseCaches(value); }
        @Override public boolean getUseCaches() { return owner.getUseCaches(); }
        @Override public void setDefaultUseCaches(boolean value) { owner.setDefaultUseCaches(value); }
        @Override public boolean getDefaultUseCaches() { return owner.getDefaultUseCaches(); }
        @Override public void setAllowUserInteraction(boolean value) { owner.setAllowUserInteraction(value); }
        @Override public boolean getAllowUserInteraction() { return owner.getAllowUserInteraction(); }
        @Override public void setIfModifiedSince(long value) { owner.setIfModifiedSince(value); }
        @Override public long getIfModifiedSince() { return owner.getIfModifiedSince(); }
        @Override public void setInstanceFollowRedirects(boolean value) { owner.setInstanceFollowRedirects(value); }
        @Override public boolean getInstanceFollowRedirects() { return owner.getInstanceFollowRedirects(); }
        @Override public void setFixedLengthStreamingMode(int value) { owner.setFixedLengthStreamingMode(value); }
        @Override public void setFixedLengthStreamingMode(long value) { owner.setFixedLengthStreamingMode(value); }
        @Override public void setChunkedStreamingMode(int value) { owner.setChunkedStreamingMode(value); }
        @Override public String getHeaderField(String key) { return owner.getHeaderField(key); }
        @Override public String getHeaderField(int index) { return owner.getHeaderField(index); }
        @Override public String getHeaderFieldKey(int index) { return owner.getHeaderFieldKey(index); }
        @Override public Map<String,List<String>> getHeaderFields() { return owner.getHeaderFields(); }
        @Override public int getContentLength() { return owner.getContentLength(); }
        @Override public long getContentLengthLong() { return owner.getContentLengthLong(); }
        @Override public String getContentType() { return owner.getContentType(); }
        @Override public String getContentEncoding() { return owner.getContentEncoding(); }
        @Override public Permission getPermission() throws IOException { return owner.getPermission(); }
    }
}
