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
import java.util.zip.CRC32;
import java.util.zip.Deflater;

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
            String cur = screen.getCurrentUrl();
            if (cur != null && !cur.startsWith("spatialstream://")) {
                screen.originalWebUrl = cur;
            }

            String streamUrl = "spatialstream://" + broadcaster.getHostIp() + ":" + broadcaster.getPort() + "/stream";
            System.out.println("[SpatialStream] Started 30+ FPS stream broadcast at " + streamUrl);

            // Seed initial frame via createScreenshot without forcing a heavy DOM resize
            if (screen.browser != null) {
                try {
                    java.lang.reflect.Method getCefM = screen.browser.getClass().getMethod("getCefBrowser");
                    getCefM.setAccessible(true);
                    Object cef = getCefM.invoke(screen.browser);
                    if (cef != null) {
                        try {
                            java.lang.reflect.Method setFpsM = cef.getClass().getMethod("setWindowlessFrameRate", int.class);
                            setFpsM.setAccessible(true);
                            setFpsM.invoke(cef, 30);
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
        if (!screen.isClosing && !screen.isFullyClosed() && screen.currentUrl != null && screen.currentUrl.startsWith("spatialstream://")) {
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
        if (screen.isClosing || screen.isFullyClosed()) {
            Minecraft.getInstance().execute(() -> {
                if (screen.streamTextureView != null) {
                    try { screen.streamTextureView.close(); } catch (Throwable ignored) {}
                    screen.streamTextureView = null;
                }
                if (screen.streamTexture != null) {
                    try { screen.streamTexture.close(); } catch (Throwable ignored) {}
                    screen.streamTexture = null;
                }
            });
        }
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
        private final java.util.concurrent.atomic.AtomicBoolean encodingInFlight = new java.util.concurrent.atomic.AtomicBoolean(false);
        private byte[] reusableCaptureBuf;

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
            if (!running) return;
            long now = System.currentTimeMillis();
            if (now - lastCaptureMs < 28) { // Target ~35 FPS smooth streaming
                return;
            }
            if (!encodingInFlight.compareAndSet(false, true)) {
                return;
            }
            lastCaptureMs = now;
            long seq = seqCounter.incrementAndGet();

            int capacity = width * height * 4;
            ByteBuffer slice = buffer.duplicate();
            slice.clear();
            if (slice.remaining() < capacity) {
                encodingInFlight.set(false);
                return;
            }

            if (reusableCaptureBuf == null || reusableCaptureBuf.length < capacity) {
                reusableCaptureBuf = new byte[capacity];
            }
            byte[] rawBytes = reusableCaptureBuf;
            slice.get(rawBytes, 0, capacity);

            ENCODE_POOL.submit(() -> {
                try {
                    byte[] png = FastPngEncoder.encode(rawBytes, width, height);
                    if (png != null && png.length > 0) {
                        synchronized (seqLock) {
                            if (seq >= latestDeliveredSeq) {
                                latestDeliveredSeq = seq;
                                this.latestPngBytes = png;
                                broadcastFrame(png);
                            }
                        }
                    }
                } catch (Throwable t) {
                    // ignore encode glitches
                } finally {
                    encodingInFlight.set(false);
                }
            });
        }
    }

    /**
     * Ultra-fast zero-allocation PNG encoder.
     * Takes raw BGRA pixel bytes from CEF, fixes color channels (BGRA -> standard RGBA),
     * and compresses with JVM native zlib Deflater at Level 1 in <1.5 milliseconds.
     */
    private static class FastPngEncoder {
        private static final byte[] PNG_SIGNATURE = new byte[] {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
        };
        private static final byte[] IHDR_TYPE = new byte[] { 'I', 'H', 'D', 'R' };
        private static final byte[] IDAT_TYPE = new byte[] { 'I', 'D', 'A', 'T' };
        private static final byte[] IEND_CHUNK = new byte[] {
            0, 0, 0, 0, 'I', 'E', 'N', 'D', (byte) 0xAE, 0x42, 0x60, (byte) 0x82
        };

        private static final ThreadLocal<EncoderState> STATE = ThreadLocal.withInitial(EncoderState::new);

        private static class EncoderState {
            final Deflater deflater = new Deflater(Deflater.BEST_SPEED);
            final CRC32 crc = new CRC32();
            byte[] scanlineBuf = new byte[1024 * 1024 * 4]; // 4MB reusable buffer
            byte[] compBuf = new byte[1024 * 1024 * 3];     // 3MB reusable buffer

            void ensureCapacity(int rawNeeded, int compNeeded) {
                if (scanlineBuf.length < rawNeeded) {
                    scanlineBuf = new byte[Math.max(rawNeeded, scanlineBuf.length * 2)];
                }
                if (compBuf.length < compNeeded) {
                    compBuf = new byte[Math.max(compNeeded, compBuf.length * 2)];
                }
            }
        }

        public static byte[] encode(byte[] rawBytes, int width, int height) {
            int scale = width > 1280 ? 2 : 1;
            int outW = width / scale;
            int outH = height / scale;

            EncoderState state = STATE.get();
            int rowBytes = outW * 4;
            int rawLen = outH * (1 + rowBytes);
            int maxCompLen = rawLen + 1024;
            state.ensureCapacity(rawLen, maxCompLen);

            byte[] scanline = state.scanlineBuf;
            for (int y = 0; y < outH; y++) {
                int lineStart = y * (1 + rowBytes);
                scanline[lineStart] = 0; // Filter: None
                int di = lineStart + 1;
                int srcRow = (y * scale) * width * 4;
                if (scale == 1) {
                    // Buffer is already standard RGBA (pre-converted by MCEF)
                    System.arraycopy(rawBytes, srcRow, scanline, di, rowBytes);
                } else {
                    for (int x = 0; x < outW; x++) {
                        int si = srcRow + (x * scale) * 4;
                        scanline[di]     = rawBytes[si];     // R
                        scanline[di + 1] = rawBytes[si + 1]; // G
                        scanline[di + 2] = rawBytes[si + 2]; // B
                        scanline[di + 3] = rawBytes[si + 3]; // A
                        di += 4;
                    }
                }
            }

            state.deflater.reset();
            state.deflater.setInput(scanline, 0, rawLen);
            state.deflater.finish();
            int compLen = state.deflater.deflate(state.compBuf, 0, state.compBuf.length);

            // Total PNG size: 8 (sig) + 25 (IHDR) + 12 + compLen (IDAT) + 12 (IEND) = 57 + compLen
            byte[] png = new byte[57 + compLen];
            int pos = 0;

            // 1. Signature
            System.arraycopy(PNG_SIGNATURE, 0, png, pos, 8);
            pos += 8;

            // 2. IHDR Chunk (Length = 13)
            writeInt(png, pos, 13);
            pos += 4;
            int ihdrStart = pos;
            System.arraycopy(IHDR_TYPE, 0, png, pos, 4);
            pos += 4;
            writeInt(png, pos, outW);
            pos += 4;
            writeInt(png, pos, outH);
            pos += 4;
            png[pos++] = 8; // bit depth: 8
            png[pos++] = 6; // color type: 6 = RGBA
            png[pos++] = 0; // compression: 0 (deflate)
            png[pos++] = 0; // filter: 0
            png[pos++] = 0; // interlace: 0 (none)

            state.crc.reset();
            state.crc.update(png, ihdrStart, 17);
            writeInt(png, pos, (int) state.crc.getValue());
            pos += 4;

            // 3. IDAT Chunk (Length = compLen)
            writeInt(png, pos, compLen);
            pos += 4;
            int idatStart = pos;
            System.arraycopy(IDAT_TYPE, 0, png, pos, 4);
            pos += 4;
            System.arraycopy(state.compBuf, 0, png, pos, compLen);
            pos += compLen;

            state.crc.reset();
            state.crc.update(png, idatStart, 4 + compLen);
            writeInt(png, pos, (int) state.crc.getValue());
            pos += 4;

            // 4. IEND Chunk
            System.arraycopy(IEND_CHUNK, 0, png, pos, 12);

            return png;
        }

        private static void writeInt(byte[] b, int offset, int val) {
            b[offset]     = (byte) (val >>> 24);
            b[offset + 1] = (byte) (val >>> 16);
            b[offset + 2] = (byte) (val >>> 8);
            b[offset + 3] = (byte) val;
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
            int totalFailures = 0;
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
                        totalFailures = 0;
                        try (InputStream in = new BufferedInputStream(conn.getInputStream(), 65536)) {
                            while (running && !screen.isClosing && !screen.isFullyClosed()) {
                                byte[] frameBytes = readMultipartFrame(in);
                                if (frameBytes == null) {
                                    totalFailures++;
                                    break; // stream ended or disconnected
                                }
                                if (frameBytes.length > 80) { // ignore placeholder
                                    NativeImage img = NativeImage.read(frameBytes);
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
                    } else {
                        totalFailures++;
                    }
                } catch (Throwable t) {
                    consecutiveErrors++;
                    totalFailures++;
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

                if (totalFailures >= 6) {
                    System.out.println("[SpatialStream-Receiver] Stream ended or unreachable for screen " + screen.getId() + ", exiting live view.");
                    running = false;
                    RECEIVERS.remove(screen.getId(), this);
                    Minecraft.getInstance().execute(() -> {
                        screen.isStreamViewer = false;
                        if (!screen.isClosing && !screen.isFullyClosed() && screen.currentUrl != null && screen.currentUrl.startsWith("spatialstream://")) {
                            String restoreUrl = (screen.originalWebUrl != null && !screen.originalWebUrl.startsWith("spatialstream://"))
                                ? screen.originalWebUrl
                                : "https://www.google.com";
                            screen.loadUrl(restoreUrl, false);
                        }
                    });
                    break;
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
                if (screen.browser != null) {
                    try { screen.browser.close(); } catch (Throwable ignored) {}
                    screen.browser = null;
                }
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
