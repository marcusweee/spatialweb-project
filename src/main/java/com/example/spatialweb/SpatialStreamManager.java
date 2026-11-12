package com.example.spatialweb;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.dimaskama.mcef.api.MCEFBrowser;
import net.minecraft.client.Minecraft;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Peer-to-Peer Screen Streaming (Alpha).
 * Captures browser frames from the Owner's CEF instance and broadcasts them
 * as a high-framerate (30+ FPS) persistent stream over LAN/Localhost.
 */
public final class SpatialStreamManager {

    private static final Map<UUID, StreamBroadcaster> BROADCASTERS = new ConcurrentHashMap<>();
    private static final Map<UUID, StreamReceiver> RECEIVERS = new ConcurrentHashMap<>();
    private static final ExecutorService ENCODE_POOL = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "SpatialStream-Encoder");
        t.setDaemon(true);
        return t;
    });

    private static final byte[] FALLBACK_PNG = new byte[] {
        (byte)137, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13, 73, 72, 68, 82,
        0, 0, 0, 1, 0, 0, 0, 1, 8, 6, 0, 0, 0, 31, 21, (byte)196, (byte)137,
        0, 0, 0, 13, 73, 68, 65, 84, 120, (byte)156, 99, 96, 96, 96, 96, 0,
        0, 0, 5, 0, 1, (byte)165, (byte)246, 69, 64, 0, 0, 0, 0, 73, 69, 78, 68,
        (byte)174, 66, 96, (byte)130
    };

    private SpatialStreamManager() {}

    public static boolean isBroadcasting(SpatialScreen screen) {
        return screen != null && screen.isStreamBroadcasting;
    }

    public static void startBroadcasting(SpatialScreen screen) {
        if (screen == null) return;
        stopBroadcasting(screen);

        try {
            StreamBroadcaster broadcaster = new StreamBroadcaster(screen);
            broadcaster.start();
            BROADCASTERS.put(screen.getId(), broadcaster);
            screen.isStreamBroadcasting = true;
            screen.isStreamViewer = false;
            screen.originalWebUrl = screen.getCurrentUrl();

            String streamUrl = "spatialstream://" + broadcaster.getHostIp() + ":" + broadcaster.getPort() + "/stream";
            System.out.println("[SpatialStream] Started 30+ FPS stream broadcast at " + streamUrl);

            // Force browser to repaint immediately so initial frame is available
            if (screen.browser != null) {
                try {
                    java.lang.reflect.Method getCefM = screen.browser.getClass().getMethod("getCefBrowser");
                    getCefM.setAccessible(true);
                    Object cef = getCefM.invoke(screen.browser);
                    if (cef != null) {
                        try {
                            java.lang.reflect.Method setFpsM = cef.getClass().getMethod("setWindowlessFrameRate", int.class);
                            setFpsM.setAccessible(true);
                            setFpsM.invoke(cef, 60);
                        } catch (Throwable ignored) {}

                        java.lang.reflect.Method m = cef.getClass().getMethod("createScreenshot", boolean.class);
                        m.setAccessible(true);
                        @SuppressWarnings("unchecked")
                        java.util.concurrent.CompletableFuture<BufferedImage> future = (java.util.concurrent.CompletableFuture<BufferedImage>) m.invoke(cef, true);
                        if (future != null) {
                            future.thenAccept(broadcaster::setInitialScreenshot);
                        }
                    }
                } catch (Throwable ignored) {}

                int w = screen.lastBrowserWidth > 0 ? screen.lastBrowserWidth : Math.max(100, (int) (screen.width * SpatialScreen.PIXELS_PER_UNIT));
                int h = screen.lastBrowserHeight > 0 ? screen.lastBrowserHeight : Math.max(100, (int) (screen.height * SpatialScreen.PIXELS_PER_UNIT));
                try {
                    screen.browser.resize(w + 1, h);
                    Minecraft.getInstance().execute(() -> {
                        if (screen.browser != null) {
                            screen.browser.resize(w, h);
                        }
                    });
                } catch (Throwable ignored) {}
            }

            screen.loadUrl(streamUrl, true);
        } catch (Throwable t) {
            System.err.println("[SpatialStream] Failed to start broadcasting: " + t.getMessage());
            t.printStackTrace();
        }
    }

    public static void stopBroadcasting(SpatialScreen screen) {
        if (screen == null) return;
        StreamBroadcaster b = BROADCASTERS.remove(screen.getId());
        if (b != null) {
            b.stop();
        }
        screen.isStreamBroadcasting = false;
        if (screen.currentUrl != null && screen.currentUrl.startsWith("spatialstream://")) {
            screen.loadUrl(screen.originalWebUrl != null ? screen.originalWebUrl : "https://www.google.com", true);
        }
    }

    public static void onBrowserFrame(MCEFBrowser browser, ByteBuffer buffer, int width, int height) {
        if (BROADCASTERS.isEmpty() || browser == null || buffer == null || width <= 0 || height <= 0) return;

        for (StreamBroadcaster b : BROADCASTERS.values()) {
            if (b.screen != null && b.screen.browser == browser) {
                b.onFrame(buffer, width, height);
                break;
            }
        }
    }

    public static void startReceiving(SpatialScreen screen, String streamUrl) {
        if (screen == null || streamUrl == null) return;
        stopReceiving(screen);

        StreamReceiver receiver = new StreamReceiver(screen, streamUrl);
        RECEIVERS.put(screen.getId(), receiver);
        receiver.start();
    }

    public static void stopReceiving(SpatialScreen screen) {
        if (screen == null) return;
        StreamReceiver r = RECEIVERS.remove(screen.getId());
        if (r != null) {
            r.stop();
        }
        screen.isStreamViewer = false;
        Minecraft.getInstance().execute(() -> {
            if (screen.streamTextureView != null) {
                screen.streamTextureView.close();
                screen.streamTextureView = null;
            }
            if (screen.streamTexture != null) {
                screen.streamTexture.close();
                screen.streamTexture = null;
            }
        });
    }

    public static void stopAll() {
        for (StreamBroadcaster b : BROADCASTERS.values()) {
            b.stop();
        }
        BROADCASTERS.clear();

        for (StreamReceiver r : RECEIVERS.values()) {
            r.stop();
        }
        RECEIVERS.clear();
    }

    public static boolean isLocalAddress(String host) {
        if (host == null || host.isBlank()) return false;
        if (host.equals("127.0.0.1") || host.equalsIgnoreCase("localhost") || host.equals("::1")) return true;
        try {
            InetAddress addr = InetAddress.getByName(host);
            if (addr.isLoopbackAddress() || addr.isAnyLocalAddress()) return true;
            return NetworkInterface.getByInetAddress(addr) != null;
        } catch (Throwable ignored) {}
        return false;
    }

    private static String resolveHostIp() {
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface iface = interfaces.nextElement();
                if (iface.isLoopback() || !iface.isUp() || iface.isVirtual()) continue;
                Enumeration<InetAddress> addresses = iface.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress addr = addresses.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String ip = addr.getHostAddress();
                        if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) {
                            return ip;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return "127.0.0.1";
    }

    // --- Broadcaster Class ---
    private static class StreamBroadcaster {
        private final SpatialScreen screen;
        private HttpServer server;
        private final String hostIp;
        private int port;
        private volatile byte[] latestPngBytes;
        private long lastCaptureMs = 0L;
        private volatile boolean running = true;

        private final AtomicLong seqCounter = new AtomicLong(0);
        private volatile long latestDeliveredSeq = 0L;
        private final Object seqLock = new Object();

        private static class StreamClient {
            final OutputStream os;
            final ArrayBlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(4);
            volatile boolean open = true;

            StreamClient(OutputStream os) {
                this.os = os;
            }

            void pushFrame(byte[] frame) {
                if (!open) return;
                while (!queue.offer(frame)) {
                    queue.poll(); // drop oldest frame to prevent backlog
                }
            }
        }

        private final CopyOnWriteArrayList<StreamClient> activeClients = new CopyOnWriteArrayList<>();

        public StreamBroadcaster(SpatialScreen screen) {
            this.screen = screen;
            this.hostIp = resolveHostIp();
        }

        public void setInitialScreenshot(BufferedImage img) {
            if (this.latestPngBytes != null || img == null) return;
            ENCODE_POOL.submit(() -> {
                if (this.latestPngBytes != null) return;
                try {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    ImageIO.write(img, "png", baos);
                    byte[] png = baos.toByteArray();
                    if (this.latestPngBytes == null) {
                        this.latestPngBytes = png;
                        broadcastFrame(png);
                    }
                } catch (Throwable ignored) {}
            });
        }

        public void start() throws Exception {
            server = HttpServer.create(new InetSocketAddress("0.0.0.0", 0), 64);
            port = server.getAddress().getPort();

            server.createContext("/stream", exchange -> {
                exchange.getResponseHeaders().set("Content-Type", "multipart/x-mixed-replace; boundary=--frame");
                exchange.getResponseHeaders().set("Cache-Control", "no-cache, private, no-transform");
                exchange.getResponseHeaders().set("Pragma", "no-cache");
                exchange.sendResponseHeaders(200, 0);

                OutputStream rawOs = exchange.getResponseBody();
                BufferedOutputStream os = new BufferedOutputStream(rawOs, 65536);
                StreamClient client = new StreamClient(os);
                activeClients.add(client);

                byte[] init = latestPngBytes;
                if (init != null) {
                    client.pushFrame(init);
                }

                try {
                    while (running && client.open) {
                        byte[] frame = client.queue.poll(500, TimeUnit.MILLISECONDS);
                        if (frame != null) {
                            os.write(("--frame\r\nContent-Type: image/png\r\nContent-Length: " + frame.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                            os.write(frame);
                            os.write("\r\n".getBytes(StandardCharsets.US_ASCII));
                            os.flush();
                        } else {
                            // Keepalive heartbeat
                            os.write("\r\n".getBytes(StandardCharsets.US_ASCII));
                            os.flush();
                        }
                    }
                } catch (Throwable disconnect) {
                    // Client disconnected
                } finally {
                    client.open = false;
                    activeClients.remove(client);
                    try { os.close(); } catch (Throwable ignored) {}
                }
            });

            server.createContext("/frame", exchange -> {
                byte[] png = latestPngBytes;
                if (png == null) {
                    for (int i = 0; i < 20 && latestPngBytes == null; i++) {
                        try {
                            Thread.sleep(30);
                        } catch (InterruptedException ignored) {}
                    }
                    png = latestPngBytes;
                }
                if (png == null) {
                    png = FALLBACK_PNG;
                }
                exchange.getResponseHeaders().set("Content-Type", "image/png");
                exchange.getResponseHeaders().set("Cache-Control", "no-cache");
                exchange.sendResponseHeaders(200, png.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(png);
                }
            });

            server.setExecutor(Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "SpatialStream-Http");
                t.setDaemon(true);
                return t;
            }));
            server.start();
        }

        public void stop() {
            running = false;
            if (server != null) {
                try {
                    server.stop(0);
                } catch (Throwable ignored) {}
                server = null;
            }
            for (StreamClient client : activeClients) {
                client.open = false;
            }
            activeClients.clear();
        }

        public String getHostIp() {
            return hostIp;
        }

        public int getPort() {
            return port;
        }

        private void broadcastFrame(byte[] png) {
            for (StreamClient client : activeClients) {
                client.pushFrame(png);
            }
        }

        public void onFrame(ByteBuffer buffer, int width, int height) {
            long now = System.currentTimeMillis();
            if (now - lastCaptureMs < 30) { // Target ~33 FPS
                return;
            }
            lastCaptureMs = now;
            long seq = seqCounter.incrementAndGet();

            int capacity = width * height * 4;
            ByteBuffer slice = buffer.duplicate();
            slice.clear();
            if (slice.remaining() < capacity) return;

            byte[] rawBytes = new byte[capacity];
            slice.get(rawBytes, 0, capacity);

            ENCODE_POOL.submit(() -> {
                try {
                    int scale = width > 1280 ? 2 : 1;
                    int outW = width / scale;
                    int outH = height / scale;

                    BufferedImage img = new BufferedImage(outW, outH, BufferedImage.TYPE_INT_ARGB);
                    int[] pixels = ((DataBufferInt) img.getRaster().getDataBuffer()).getData();

                    for (int y = 0; y < outH; y++) {
                        int srcRow = (y * scale) * width * 4;
                        int dstRow = y * outW;
                        for (int x = 0; x < outW; x++) {
                            int idx = srcRow + (x * scale) * 4;
                            int r = rawBytes[idx] & 0xFF;
                            int g = rawBytes[idx + 1] & 0xFF;
                            int b = rawBytes[idx + 2] & 0xFF;
                            int a = rawBytes[idx + 3] & 0xFF;
                            pixels[dstRow + x] = (a << 24) | (r << 16) | (g << 8) | b;
                        }
                    }

                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    ImageIO.write(img, "png", baos);
                    byte[] png = baos.toByteArray();

                    synchronized (seqLock) {
                        if (seq >= latestDeliveredSeq) {
                            latestDeliveredSeq = seq;
                            this.latestPngBytes = png;
                            broadcastFrame(png);
                        }
                    }
                } catch (Throwable t) {
                    // ignore encode glitches
                }
            });
        }
    }

    // --- Receiver Class ---
    private static class StreamReceiver {
        private final SpatialScreen screen;
        private final String streamUrl;
        private volatile boolean running = true;
        private Thread thread;
        private final AtomicReference<NativeImage> pendingFrame = new AtomicReference<>(null);

        public StreamReceiver(SpatialScreen screen, String streamUrl) {
            this.screen = screen;
            this.streamUrl = streamUrl;
        }

        public void start() {
            screen.isStreamViewer = true;
            thread = new Thread(this::receiveLoop, "SpatialStream-Receiver-" + screen.getId());
            thread.setDaemon(true);
            thread.start();
        }

        public void stop() {
            running = false;
            if (thread != null) {
                thread.interrupt();
                thread = null;
            }
            NativeImage leftover = pendingFrame.getAndSet(null);
            if (leftover != null) {
                leftover.close();
            }
        }

        private void receiveLoop() {
            String httpUrl = streamUrl.replace("spatialstream://", "http://");
            String streamPathUrl = httpUrl.endsWith("/frame") ? httpUrl.replace("/frame", "/stream") : (httpUrl.endsWith("/stream") ? httpUrl : (httpUrl + "/stream"));
            String localhostStreamUrl = null;
            boolean isLocal = false;
            try {
                URI u = URI.create(streamPathUrl);
                localhostStreamUrl = "http://127.0.0.1:" + u.getPort() + u.getPath();
                isLocal = isLocalAddress(u.getHost());
            } catch (Throwable ignored) {}

            String activeUrl = (isLocal && localhostStreamUrl != null) ? localhostStreamUrl : streamPathUrl;
            System.out.println("[SpatialStream-Receiver] Starting 30+ FPS receiver for " + activeUrl + " (isLocal=" + isLocal + ")");

            int consecutiveErrors = 0;
            while (running && !screen.isClosing && !screen.isFullyClosed()) {
                HttpURLConnection conn = null;
                try {
                    URI uri = URI.create(activeUrl);
                    conn = (HttpURLConnection) uri.toURL().openConnection();
                    conn.setConnectTimeout(2500);
                    conn.setReadTimeout(6000); // Continuous stream read timeout
                    conn.setRequestMethod("GET");
                    conn.connect();

                    int code = conn.getResponseCode();
                    if (code == 200) {
                        consecutiveErrors = 0;
                        try (InputStream in = new BufferedInputStream(conn.getInputStream(), 65536)) {
                            while (running && !screen.isClosing && !screen.isFullyClosed()) {
                                byte[] frameBytes = readMultipartFrame(in);
                                if (frameBytes == null) break; // stream ended or disconnected
                                if (frameBytes.length > 80) { // ignore placeholder
                                    NativeImage img = NativeImage.read(new ByteArrayInputStream(frameBytes));
                                    if (img != null) {
                                        NativeImage old = pendingFrame.getAndSet(img);
                                        if (old != null) {
                                            old.close();
                                        }
                                        Minecraft.getInstance().execute(this::applyPendingFrame);
                                    }
                                }
                            }
                        }
                    } else if (localhostStreamUrl != null && !activeUrl.equals(localhostStreamUrl)) {
                        activeUrl = localhostStreamUrl;
                    }
                } catch (Throwable t) {
                    consecutiveErrors++;
                    if (consecutiveErrors >= 2) {
                        if (localhostStreamUrl != null && !activeUrl.equals(localhostStreamUrl)) {
                            System.out.println("[SpatialStream-Receiver] Primary stream reconnecting via localhost: " + localhostStreamUrl);
                            activeUrl = localhostStreamUrl;
                        } else if (!activeUrl.equals(streamPathUrl)) {
                            System.out.println("[SpatialStream-Receiver] Localhost reconnecting via LAN: " + streamPathUrl);
                            activeUrl = streamPathUrl;
                        }
                        consecutiveErrors = 0;
                    } else if (consecutiveErrors % 10 == 1) {
                        System.out.println("[SpatialStream-Receiver] Stream connection retry (" + activeUrl + "): " + t.getMessage());
                    }
                } finally {
                    if (conn != null) {
                        try { conn.disconnect(); } catch (Throwable ignored) {}
                    }
                }

                if (running && !screen.isClosing && !screen.isFullyClosed()) {
                    try {
                        Thread.sleep(150); // brief pause before reconnecting if stream dropped
                    } catch (InterruptedException e) {
                        break;
                    }
                }
            }
            System.out.println("[SpatialStream-Receiver] Stopped receiver for screen " + screen.getId());
        }

        private static byte[] readMultipartFrame(InputStream in) throws IOException {
            int contentLength = -1;
            String line;
            while ((line = readAsciiLine(in)) != null) {
                if (line.isEmpty() || line.equals("\r")) {
                    if (contentLength > 0) break;
                    continue;
                }
                String lower = line.toLowerCase(Locale.ROOT);
                if (lower.startsWith("content-length:")) {
                    try {
                        contentLength = Integer.parseInt(line.substring(15).trim());
                    } catch (NumberFormatException ignored) {}
                }
            }
            if (contentLength <= 0) return null;

            byte[] data = in.readNBytes(contentLength);
            // Read trailing CRLF
            readAsciiLine(in);
            return data;
        }

        private static String readAsciiLine(InputStream in) throws IOException {
            StringBuilder sb = new StringBuilder(64);
            int c;
            while ((c = in.read()) != -1) {
                if (c == '\n') break;
                if (c != '\r') {
                    sb.append((char) c);
                }
            }
            if (c == -1 && sb.length() == 0) return null;
            return sb.toString();
        }

        private void applyPendingFrame() {
            NativeImage img = pendingFrame.getAndSet(null);
            if (img != null) {
                updateTexture(img);
            }
        }

        private void updateTexture(NativeImage image) {
            try {
                int w = image.getWidth();
                int h = image.getHeight();
                if (screen.streamTexture == null || screen.streamTexture.getWidth(0) != w || screen.streamTexture.getHeight(0) != h) {
                    if (screen.streamTextureView != null) screen.streamTextureView.close();
                    if (screen.streamTexture != null) screen.streamTexture.close();

                    screen.streamTexture = RenderSystem.getDevice().createTexture(
                        "SpatialStreamViewer",
                        GpuTexture.USAGE_COPY_DST
                            | GpuTexture.USAGE_COPY_SRC
                            | GpuTexture.USAGE_TEXTURE_BINDING
                            | GpuTexture.USAGE_RENDER_ATTACHMENT,
                        GpuFormat.RGBA8_UNORM,
                        w,
                        h,
                        1,
                        1
                    );
                    screen.streamTextureView = RenderSystem.getDevice().createTextureView(screen.streamTexture);
                }
                RenderSystem.getDevice().createCommandEncoder().writeToTexture(screen.streamTexture, image);
            } catch (Throwable t) {
                System.err.println("[SpatialStream-Receiver] Texture update error: " + t.getMessage());
                t.printStackTrace();
            } finally {
                image.close();
            }
        }
    }
}
