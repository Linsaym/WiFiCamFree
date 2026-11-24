package com.wificam.app;

import android.net.wifi.WifiManager;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

final class StreamServer implements AutoCloseable {
    static final int TCP_PORT = 47472;
    static final int UDP_PORT = 47471;
    static final String BOUNDARY = "wificam";
    private static final int LIMIT = 8;
    private static final long WRITE_TIMEOUT_NS = 3_000_000_000L;
    private static final byte[] DISCOVER = ascii("WIFICAM_DISCOVER/1");
    private final Lan lan;
    private final ServerSocket http;
    private final DatagramSocket discovery;
    private final WifiManager.MulticastLock multicast;
    private final ExecutorService clients = Executors.newFixedThreadPool(LIMIT);
    private final Map<Socket, Long> sockets = new ConcurrentHashMap<>();
    private final Object changed = new Object();
    private final Consumer<String> errors;
    private volatile boolean running = true;
    private volatile int viewers;
    private byte[] latest;
    private long revision;

    StreamServer(Lan lan, WifiManager wifi, String id, String name, Consumer<String> errors) throws IOException {
        this.lan = lan;
        this.errors = errors;
        byte[] advertisement;
        try {
            advertisement = new JSONObject().put("service", "wificam").put("version", 1)
                    .put("id", id).put("name", name).put("port", TCP_PORT)
                    .toString().getBytes(StandardCharsets.UTF_8);
        } catch (JSONException error) {
            throw new IOException(error);
        }

        http = new ServerSocket();
        DatagramSocket udp = null;
        WifiManager.MulticastLock lock = null;
        try {
            http.setReuseAddress(true);
            http.bind(new InetSocketAddress(TCP_PORT));
            http.setSoTimeout(500);
            udp = new DatagramSocket(null);
            udp.bind(new InetSocketAddress(UDP_PORT));
            if (wifi != null) {
                lock = wifi.createMulticastLock("WiFiCam discovery");
                lock.setReferenceCounted(false);
                lock.acquire();
            }
        } catch (IOException | RuntimeException error) {
            closeQuietly(http);
            if (udp != null) udp.close();
            if (lock != null && lock.isHeld()) lock.release();
            throw error;
        }
        discovery = udp;
        multicast = lock;
        new Thread(this::accept, "WiFiCam HTTP").start();
        new Thread(() -> discover(advertisement), "WiFiCam UDP").start();
    }

    int viewers() { return viewers; }

    byte[] latestFrame() {
        synchronized (changed) {
            return latest;
        }
    }

    void publish(byte[] jpeg) {
        synchronized (changed) {
            if (!running) return;
            latest = jpeg;
            revision++;
            changed.notifyAll();
        }
    }

    private void accept() {
        try {
            while (running) {
                try {
                    Socket socket = http.accept();
                    if (!running || sockets.size() >= LIMIT || !lan.allows(socket.getInetAddress())) {
                        closeQuietly(socket);
                    } else {
                        sockets.put(socket, System.nanoTime() + WRITE_TIMEOUT_NS);
                        try {
                            clients.execute(() -> serve(socket));
                        } catch (RejectedExecutionException error) {
                            sockets.remove(socket);
                            closeQuietly(socket);
                        }
                    }
                } catch (SocketTimeoutException ignored) {
                    // Periodically close clients whose reads or writes have stalled.
                }
                long now = System.nanoTime();
                sockets.forEach((socket, deadline) -> {
                    if (now > deadline) closeQuietly(socket);
                });
            }
        } catch (IOException error) {
            if (running) errors.accept("Сервер WiFiCam остановился");
        }
    }

    private void discover(byte[] advertisement) {
        byte[] data = new byte[128];
        while (running) {
            DatagramPacket request = new DatagramPacket(data, data.length);
            try {
                discovery.receive(request);
                if (request.getLength() == DISCOVER.length
                        && matchesDiscovery(data)
                        && lan.allows(request.getAddress())) {
                    discovery.send(new DatagramPacket(advertisement, advertisement.length, request.getSocketAddress()));
                }
            } catch (IOException error) {
                if (!running) return;
                Log.w("WiFiCam", "UDP discovery unavailable", error);
                return;
            }
        }
    }

    private void serve(Socket socket) {
        boolean watching = false;
        try (Socket peer = socket) {
            peer.setTcpNoDelay(true);
            peer.setSendBufferSize(32 * 1024);
            peer.setSoTimeout(2500);
            BufferedInputStream input = new BufferedInputStream(peer.getInputStream());
            BufferedOutputStream output = new BufferedOutputStream(peer.getOutputStream(), 16 * 1024);
            String request = readLine(input);
            for (int i = 0; ; i++) {
                if (i == 32) throw new IOException("Too many headers");
                if (readLine(input).isEmpty()) break;
            }
            if (!request.equals("GET /v1/stream HTTP/1.1") && !request.equals("GET /v1/stream HTTP/1.0")) {
                output.write(ascii("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"));
                output.flush();
                return;
            }
            synchronized (changed) {
                viewers++;
                watching = true;
            }
            output.write(ascii("HTTP/1.1 200 OK\r\n"
                    + "Content-Type: multipart/x-mixed-replace; boundary=" + BOUNDARY + "\r\n"
                    + "Cache-Control: no-store\r\nConnection: close\r\n\r\n"));
            output.flush();

            long seen = -1;
            while (running && !peer.isClosed()) {
                byte[] frame;
                synchronized (changed) {
                    sockets.replace(peer, System.nanoTime() + 5_000_000_000L);
                    while (running && !peer.isClosed() && (latest == null || seen == revision)) changed.wait(1000);
                    if (!running || peer.isClosed()) break;
                    frame = latest;
                    seen = revision;
                }
                sockets.replace(peer, System.nanoTime() + WRITE_TIMEOUT_NS);
                output.write(ascii("--" + BOUNDARY + "\r\nContent-Type: image/jpeg\r\nContent-Length: "
                        + frame.length + "\r\n\r\n"));
                output.write(frame);
                output.write(ascii("\r\n"));
                output.flush();
            }
        } catch (IOException ignored) {
            // Browsers and receivers can disconnect between frames.
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        } finally {
            sockets.remove(socket);
            if (watching) {
                synchronized (changed) { viewers--; }
            }
        }
    }

    private static String readLine(InputStream input) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        for (int i = 0; i < 2048; i++) {
            int next = input.read();
            if (next == -1) throw new IOException("Request ended");
            if (next == '\n') return line.toString("US-ASCII").trim();
            line.write(next);
        }
        throw new IOException("Header too long");
    }

    private static byte[] ascii(String value) { return value.getBytes(StandardCharsets.US_ASCII); }

    private static boolean matchesDiscovery(byte[] data) {
        for (int i = 0; i < DISCOVER.length; i++) {
            if (data[i] != DISCOVER[i]) return false;
        }
        return true;
    }

    private static void closeQuietly(AutoCloseable resource) {
        try { resource.close(); } catch (Exception ignored) {}
    }

    @Override public void close() {
        running = false;
        discovery.close();
        closeQuietly(http);
        for (Socket socket : sockets.keySet()) closeQuietly(socket);
        clients.shutdown();
        synchronized (changed) { changed.notifyAll(); }
        if (multicast != null && multicast.isHeld()) multicast.release();
    }
}
