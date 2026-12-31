package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

final class MeterSampleLog {
    private static final int MAX_REPLY = 13000;
    private static final String HEADER = "AE5I SAMPLE1\n";

    static String export(Context context) throws IOException {
        InetAddress host = InetAddress.getByName("192.168.0.1");
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        if (manager == null) throw new IOException("meter_samples_wifi");
        Network connected = null;
        for (Network network : manager.getAllNetworks()) {
            NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
            LinkProperties link = manager.getLinkProperties(network);
            if (capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) && link != null
                && link.getRoutes().stream().anyMatch(route -> route.isDefaultRoute() && host.equals(route.getGateway()))) {
                if (connected != null) throw new IOException("meter_samples_wifi");
                connected = network;
            }
        }
        if (connected == null) throw new IOException("meter_samples_wifi");

        String body;
        long deadline = android.os.SystemClock.elapsedRealtime() + 6000;
        try (Socket socket = connected.getSocketFactory().createSocket()) {
            socket.connect(new InetSocketAddress(host, 10086), 2500);
            String request = "POST /zeehomb-display/samples/read HTTP/1.1\r\n"
                + "Host: 192.168.0.1:10086\r\nOrigin: https://lswlc33.github.io\r\n"
                + "X-Zeehomb-Meter: 1\r\nConnection: close\r\n\r\n";
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            byte[] reply = new byte[MAX_REPLY + 1];
            int length = 0;
            while (length < reply.length) {
                long remaining = deadline - android.os.SystemClock.elapsedRealtime();
                if (remaining <= 0) throw new IOException("meter_samples_timeout");
                socket.setSoTimeout((int) remaining);
                int count = socket.getInputStream().read(reply, length, reply.length - length);
                if (count < 0) break;
                length += count;
            }
            String http = new String(reply, 0, length, StandardCharsets.US_ASCII);
            int split = http.indexOf("\r\n\r\n");
            if (length > MAX_REPLY || split < 0 || !http.startsWith("HTTP/1.1 200 OK\r\n"))
                throw new IOException("meter_samples_unsupported");
            body = http.substring(split + 4);
        }
        validate(body);
        return AppLogExport.exportMeterSamples(context, body);
    }

    static void validate(String body) throws IOException {
        if (body.equals(HEADER + "END\n")) throw new IOException("meter_samples_empty");
        if (!body.startsWith(HEADER) || !body.endsWith("\nEND\n")) throw new IOException("meter_samples_unsupported");
        String[] records = body.substring(HEADER.length(), body.length() - 5).split("\n", -1);
        if (records.length > 64) throw new IOException("meter_samples_invalid");
        for (String record : records) {
            if (record.length() < 50 || record.length() > 176 || !record.matches("[0-9a-f]+"))
                throw new IOException("meter_samples_invalid");
            int bytes = Integer.parseInt(record.substring(40, 42), 16);
            if (bytes < 1 || bytes > 64 || record.length() != 48 + bytes * 2
                || !record.substring(42, 48).equals("000000"))
                throw new IOException("meter_samples_invalid");
        }
    }
}
