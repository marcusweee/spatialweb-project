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
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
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
    private static final ExecutorService ENCODE_POOL = newTimedPool(2, "SpatialStream-Encoder");
    private static final ExecutorService DECODE_POOL = newTimedPool(1, "SpatialStream-Decoder");

    private static ExecutorService newTimedPool(int threads, String name) {
        ThreadPoolExecutor exec = new ThreadPoolExecutor(
            threads,
            threads,
            15L,
            TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(),
            r -> {
                Thread t = new Thread(r, name);
                t.setDaemon(true);
                return t;
            }
        );
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    public static boolean hasActiveBroadcasters() {
        return !BROADCASTERS.isEmpty();
    }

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
            boolean useRelay = com.example.spatialweb.network.SpatialClientNetworking.isServerAvailable();
            StreamBroadcaster broadcaster = new StreamBroadcaster(screen, useRelay);
            if (!useRelay) {
                broadcaster.start();
            }
            BROADCASTERS.put(screen.getId(), broadcaster);
            screen.isStreamBroadcasting = true;
            screen.isStreamViewer = false;
            String cur = screen.getCurrentUrl();
            if (cur != null && !cur.startsWith("spatialstream://")) {
                screen.originalWebUrl = cur;
            }

            String streamUrl = useRelay
                ? ("spatialstream://relay/" + screen.getId())
                : ("spatialstream://" + broadcaster.getHostIp() + ":" + broadcaster.getPort() + "/stream");
            System.out.println("[SpatialStream] Started " + (useRelay ? "server-relayed" : "30+ FPS LAN") + " stream broadcast at " + streamUrl);

            if (screen.browser != null) {
                SpatialBrowserKeyBridge.setBroadcastAudioCapture(screen.browser, true);
            }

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
        if (screen.browser != null) {
            SpatialBrowserKeyBridge.setBroadcastAudioCapture(screen.browser, false);
        }
        if (!screen.isClosing && !screen.isFullyClosed() && screen.currentUrl != null && screen.currentUrl.startsWith("spatialstream://")) {
            screen.loadUrl(screen.originalWebUrl != null ? screen.originalWebUrl : "https://www.google.com", true);
        }
    }

    public static boolean isCefBrowserBroadcasting(Object cefBrowser) {
        if (BROADCASTERS.isEmpty() || cefBrowser == null) return false;
        for (StreamBroadcaster b : BROADCASTERS.values()) {
            if (matchesCefBrowser(b.screen, cefBrowser)) return true;
        }
        return false;
    }

    public static void onBrowserAudio(Object cefBrowser, byte[] pcmBytes) {
        if (BROADCASTERS.isEmpty() || cefBrowser == null || pcmBytes == null || pcmBytes.length == 0) return;
        for (StreamBroadcaster b : BROADCASTERS.values()) {
            if (matchesCefBrowser(b.screen, cefBrowser)) {
                b.broadcastAudio(pcmBytes);
                break;
            }
        }
    }

    public static void onRelayPacket(UUID screenId, byte kind, byte[] data) {
        if (screenId == null || data == null || data.length == 0) return;
        StreamReceiver r = RECEIVERS.get(screenId);
        if (r != null) {
            r.onRelayPacket(kind, data);
        }
    }

    public static void updateReceiverAudio(UUID screenId, float gain, float pan, float cutoff) {
        if (screenId == null) return;
        StreamReceiver r = RECEIVERS.get(screenId);
        if (r != null) {
            r.updateAudioParams(gain, pan, cutoff);
        }
    }

    private static boolean matchesCefBrowser(SpatialScreen screen, Object cefBrowser) {
        if (screen == null || screen.browser == null || cefBrowser == null) return false;
        if (screen.browser == cefBrowser) return true;
        return SpatialBrowserKeyBridge.getCefBrowser(screen.browser) == cefBrowser;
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

        private static class AudioClient {
            final ArrayBlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(32);
            volatile boolean open = true;

            void pushAudio(byte[] pcm) {
                if (!open) return;
                while (!queue.offer(pcm)) {
                    queue.poll();
                }
            }
        }

        private final CopyOnWriteArrayList<AudioClient> audioClients = new CopyOnWriteArrayList<>();
        private final boolean relayMode;

        public StreamBroadcaster(SpatialScreen screen, boolean relayMode) {
            this.screen = screen;
            this.relayMode = relayMode;
            this.hostIp = relayMode ? "relay" : resolveHostIp();
        }

        public void setInitialScreenshot(BufferedImage img) {
            if (this.latestPngBytes != null || img == null) return;
            ENCODE_POOL.submit(() -> {
                if (this.latestPngBytes != null) return;
                try {
                    if (relayMode) {
                        byte[] jpeg = FastJpegEncoder.encodeBufferedImage(img);
                        if (jpeg != null && jpeg.length > 0 && jpeg.length <= 256 * 1024 && this.latestPngBytes == null) {
                            this.latestPngBytes = jpeg;
                            com.example.spatialweb.network.SpatialClientNetworking.sendStreamRelay(
                                screen.getId(),
                                com.example.spatialweb.network.SpatialStreamC2SPayload.KIND_VIDEO_JPEG,
                                jpeg
                            );
                        }
                        return;
                    }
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

            server.createContext("/audio", exchange -> {
                exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
                exchange.getResponseHeaders().set("Cache-Control", "no-cache, private, no-transform");
                exchange.sendResponseHeaders(200, 0);

                BufferedOutputStream os = new BufferedOutputStream(exchange.getResponseBody(), 16384);
                AudioClient client = new AudioClient();
                audioClients.add(client);
                try {
                    while (running && client.open) {
                        byte[] pcm = client.queue.poll(500, TimeUnit.MILLISECONDS);
                        if (pcm != null && pcm.length > 0) {
                            os.write(pcm);
                            os.flush();
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    client.open = false;
                    audioClients.remove(client);
                    try { os.close(); } catch (Throwable ignored) {}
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
            for (AudioClient client : audioClients) {
                client.open = false;
            }
            audioClients.clear();
        }

        public void broadcastAudio(byte[] pcm) {
            if (!running || pcm == null || pcm.length == 0) return;
            if (relayMode) {
                if (pcm.length <= 32768) {
                    com.example.spatialweb.network.SpatialClientNetworking.sendStreamRelay(
                        screen.getId(),
                        com.example.spatialweb.network.SpatialStreamC2SPayload.KIND_AUDIO_PCM,
                        pcm
                    );
                }
                return;
            }
            if (audioClients.isEmpty()) return;
            for (AudioClient client : audioClients) {
                client.pushAudio(pcm);
            }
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
            long minIntervalMs = relayMode ? 65 : 28; // ~15 FPS over server relay, ~35 FPS over LAN
            if (now - lastCaptureMs < minIntervalMs) {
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
                    if (relayMode) {
                        byte[] jpeg = FastJpegEncoder.encode(rawBytes, width, height);
                        if (jpeg != null && jpeg.length > 0 && jpeg.length <= 256 * 1024) {
                            synchronized (seqLock) {
                                if (seq >= latestDeliveredSeq) {
                                    latestDeliveredSeq = seq;
                                    this.latestPngBytes = jpeg;
                                    com.example.spatialweb.network.SpatialClientNetworking.sendStreamRelay(
                                        screen.getId(),
                                        com.example.spatialweb.network.SpatialStreamC2SPayload.KIND_VIDEO_JPEG,
                                        jpeg
                                    );
                                }
                            }
                        }
                    } else {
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

    // --- Fast JPEG Encoder for Server-Relayed Streams ---
    private static class FastJpegEncoder {
        private static final int MAX_WIDTH = 854;
        private static final float QUALITY = 0.70f;
        private static final ThreadLocal<JpegState> STATE = ThreadLocal.withInitial(JpegState::new);

        private static class JpegState {
            BufferedImage rgbImage;
            int[] rgbPixels;
            final ByteArrayOutputStream baos = new ByteArrayOutputStream(65536);
            final javax.imageio.ImageWriter writer;
            final javax.imageio.plugins.jpeg.JPEGImageWriteParam param;

            JpegState() {
                javax.imageio.ImageWriter w = null;
                javax.imageio.plugins.jpeg.JPEGImageWriteParam p = null;
                try {
                    var iter = ImageIO.getImageWritersByFormatName("jpeg");
                    if (iter.hasNext()) {
                        w = iter.next();
                        p = new javax.imageio.plugins.jpeg.JPEGImageWriteParam(null);
                        p.setCompressionMode(javax.imageio.ImageWriteParam.MODE_EXPLICIT);
                        p.setCompressionQuality(QUALITY);
                    }
                } catch (Throwable ignored) {}
                this.writer = w;
                this.param = p;
            }
        }

        static byte[] encode(byte[] rawRgba, int width, int height) {
            if (rawRgba == null || width <= 0 || height <= 0) return null;
            int outW = width > MAX_WIDTH ? MAX_WIDTH : width;
            int outH = width > MAX_WIDTH ? Math.max(1, (int) Math.round((double) height * MAX_WIDTH / width)) : height;
            JpegState st = STATE.get();
            if (st.writer == null) return null;
            if (st.rgbImage == null || st.rgbImage.getWidth() != outW || st.rgbImage.getHeight() != outH) {
                st.rgbImage = new BufferedImage(outW, outH, BufferedImage.TYPE_INT_RGB);
                st.rgbPixels = ((DataBufferInt) st.rgbImage.getRaster().getDataBuffer()).getData();
            }
            int[] dst = st.rgbPixels;
            if (outW == width && outH == height) {
                int total = width * height;
                for (int i = 0; i < total; i++) {
                    int si = i * 4;
                    dst[i] = ((rawRgba[si] & 0xff) << 16) | ((rawRgba[si + 1] & 0xff) << 8) | (rawRgba[si + 2] & 0xff);
                }
            } else {
                for (int y = 0; y < outH; y++) {
                    int sy = (y * height) / outH;
                    int srcRow = sy * width;
                    int dstRow = y * outW;
                    for (int x = 0; x < outW; x++) {
                        int sx = (x * width) / outW;
                        int si = (srcRow + sx) * 4;
                        dst[dstRow + x] = ((rawRgba[si] & 0xff) << 16) | ((rawRgba[si + 1] & 0xff) << 8) | (rawRgba[si + 2] & 0xff);
                    }
                }
            }
            return writeJpeg(st, st.rgbImage);
        }

        static byte[] encodeBufferedImage(BufferedImage src) {
            if (src == null) return null;
            int w = src.getWidth();
            int h = src.getHeight();
            int outW = w > MAX_WIDTH ? MAX_WIDTH : w;
            int outH = w > MAX_WIDTH ? Math.max(1, (int) Math.round((double) h * MAX_WIDTH / w)) : h;
            JpegState st = STATE.get();
            if (st.writer == null) return null;
            if (st.rgbImage == null || st.rgbImage.getWidth() != outW || st.rgbImage.getHeight() != outH) {
                st.rgbImage = new BufferedImage(outW, outH, BufferedImage.TYPE_INT_RGB);
                st.rgbPixels = ((DataBufferInt) st.rgbImage.getRaster().getDataBuffer()).getData();
            }
            var g = st.rgbImage.createGraphics();
            try {
                g.drawImage(src, 0, 0, outW, outH, null);
            } finally {
                g.dispose();
            }
            return writeJpeg(st, st.rgbImage);
        }

        private static byte[] writeJpeg(JpegState st, BufferedImage img) {
            try {
                st.baos.reset();
                try (javax.imageio.stream.MemoryCacheImageOutputStream ios = new javax.imageio.stream.MemoryCacheImageOutputStream(st.baos)) {
                    st.writer.setOutput(ios);
                    st.writer.write(null, new javax.imageio.IIOImage(img, null, null), st.param);
                    ios.flush();
                } finally {
                    st.writer.setOutput(null);
                }
                return st.baos.toByteArray();
            } catch (Throwable t) {
                return null;
            }
        }
    }

    private static final class JpegDecoderState {
        javax.imageio.ImageReader reader;
        boolean readerChecked = false;
        int[] rgbScratch = null;

        BufferedImage decode(byte[] data) throws IOException {
            if (!this.readerChecked) {
                this.readerChecked = true;
                var iter = ImageIO.getImageReadersByFormatName("jpeg");
                if (iter.hasNext()) {
                    this.reader = iter.next();
                }
            }
            if (this.reader != null) {
                try (var iis = new javax.imageio.stream.MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
                    this.reader.setInput(iis, true, true);
                    return this.reader.read(0);
                } catch (Throwable t) {
                    try { this.reader.dispose(); } catch (Throwable ignored) {}
                    this.reader = null;
                    this.readerChecked = false;
                } finally {
                    if (this.reader != null) {
                        try { this.reader.setInput(null); } catch (Throwable ignored) {}
                    }
                }
            }
            return ImageIO.read(new ByteArrayInputStream(data));
        }

        int[] ensureScratch(int len) {
            if (this.rgbScratch == null || this.rgbScratch.length < len) {
                this.rgbScratch = new int[len];
            }
            return this.rgbScratch;
        }
    }

    private static final ThreadLocal<JpegDecoderState> RELAY_JPEG_DECODER = ThreadLocal.withInitial(JpegDecoderState::new);

    // --- Receiver Class ---
    private static class StreamReceiver {
        private final SpatialScreen screen;
        private final String streamUrl;
        private final boolean isRelay;
        private volatile boolean running = true;
        private Thread thread;
        private Thread audioThread;
        private volatile float audioGain = 0.0f;
        private volatile float audioPan = 0.0f;
        private volatile float audioCutoff = 20000.0f;
        private final AtomicReference<NativeImage> pendingFrame = new AtomicReference<>(null);
        private final ArrayBlockingQueue<byte[]> relayAudioQueue = new ArrayBlockingQueue<>(32);
        private final java.util.concurrent.atomic.AtomicBoolean decodeInFlight = new java.util.concurrent.atomic.AtomicBoolean(false);
        private volatile boolean loggedFirstRelayFrame = false;

        public StreamReceiver(SpatialScreen screen, String streamUrl) {
            this.screen = screen;
            this.streamUrl = streamUrl;
            this.isRelay = streamUrl != null && streamUrl.startsWith("spatialstream://relay/");
        }

        public void updateAudioParams(float gain, float pan, float cutoff) {
            this.audioGain = Math.clamp(gain, 0.0f, 1.0f);
            this.audioPan = Math.clamp(pan, -1.0f, 1.0f);
            this.audioCutoff = Math.clamp(cutoff, 300.0f, 22000.0f);
        }

        public void start() {
            screen.isStreamViewer = true;
            if (isRelay) {
                audioThread = new Thread(this::relayAudioLoop, "SpatialStream-RelayAudio-" + screen.getId());
                audioThread.setDaemon(true);
                audioThread.start();
                return;
            }
            thread = new Thread(this::receiveLoop, "SpatialStream-Receiver-" + screen.getId());
            thread.setDaemon(true);
            thread.start();

            audioThread = new Thread(this::audioReceiveLoop, "SpatialStream-AudioReceiver-" + screen.getId());
            audioThread.setDaemon(true);
            audioThread.start();
        }

        public void onRelayPacket(byte kind, byte[] data) {
            if (!running || !isRelay || data == null || data.length == 0) return;
            if (kind == com.example.spatialweb.network.SpatialStreamC2SPayload.KIND_VIDEO_JPEG) {
                if (!decodeInFlight.compareAndSet(false, true)) {
                    return;
                }
                DECODE_POOL.submit(() -> {
                    try {
                        JpegDecoderState dec = RELAY_JPEG_DECODER.get();
                        BufferedImage bi = dec.decode(data);
                        if (bi != null && running && !screen.isClosing && !screen.isFullyClosed()) {
                            int w = bi.getWidth();
                            int h = bi.getHeight();
                            NativeImage ni = new NativeImage(w, h, false);
                            if (bi.getType() == BufferedImage.TYPE_3BYTE_BGR
                                && bi.getRaster().getDataBuffer() instanceof java.awt.image.DataBufferByte dbb) {
                                byte[] bgr = dbb.getData();
                                int expected = w * h * 3;
                                if (bgr.length >= expected) {
                                    int idx = 0;
                                    for (int y = 0; y < h; y++) {
                                        for (int x = 0; x < w; x++) {
                                            int b = bgr[idx] & 0xFF;
                                            int g = bgr[idx + 1] & 0xFF;
                                            int r = bgr[idx + 2] & 0xFF;
                                            ni.setPixelABGR(x, y, 0xFF000000 | (b << 16) | (g << 8) | r);
                                            idx += 3;
                                        }
                                    }
                                }
                            } else {
                                int[] rgb = dec.ensureScratch(w * h);
                                bi.getRGB(0, 0, w, h, rgb, 0, w);
                                for (int y = 0; y < h; y++) {
                                    int row = y * w;
                                    for (int x = 0; x < w; x++) {
                                        ni.setPixel(x, y, rgb[row + x]);
                                    }
                                }
                            }
                            NativeImage prev = pendingFrame.getAndSet(ni);
                            if (prev != null) {
                                prev.close();
                            }
                            if (!loggedFirstRelayFrame) {
                                loggedFirstRelayFrame = true;
                                System.out.println("[SpatialStream-Receiver] First relayed frame received (" + w + "x" + h + ") for screen " + screen.getId());
                            }
                            Minecraft.getInstance().execute(this::applyPendingFrame);
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        decodeInFlight.set(false);
                    }
                });
            } else if (kind == com.example.spatialweb.network.SpatialStreamC2SPayload.KIND_AUDIO_PCM) {
                while (!relayAudioQueue.offer(data)) {
                    relayAudioQueue.poll();
                }
            }
        }

        private void relayAudioLoop() {
            javax.sound.sampled.AudioFormat outFmt = new javax.sound.sampled.AudioFormat(24000.0f, 16, 2, true, false);
            javax.sound.sampled.SourceDataLine line = null;
            byte[] outBuf = new byte[16384];
            double lpState = 0.0;
            try {
                while (running && !screen.isClosing && !screen.isFullyClosed()) {
                    byte[] pcm = relayAudioQueue.poll(500, TimeUnit.MILLISECONDS);
                    if (pcm == null || pcm.length < 2) continue;
                    if (line == null) {
                        javax.sound.sampled.DataLine.Info info = new javax.sound.sampled.DataLine.Info(javax.sound.sampled.SourceDataLine.class, outFmt);
                        if (javax.sound.sampled.AudioSystem.isLineSupported(info)) {
                            line = (javax.sound.sampled.SourceDataLine) javax.sound.sampled.AudioSystem.getLine(info);
                            line.open(outFmt, 16384);
                            line.start();
                        }
                    }
                    if (line == null) continue;
                    int samples = pcm.length / 2;
                    if (outBuf.length < samples * 4) {
                        outBuf = new byte[samples * 4];
                    }
                    float g = this.audioGain;
                    float p = this.audioPan;
                    float c = this.audioCutoff;
                    float leftGain = g * Math.min(1.0f, 1.0f - p);
                    float rightGain = g * Math.min(1.0f, 1.0f + p);
                    double rc = 1.0 / (2.0 * Math.PI * c);
                    double dt = 1.0 / 24000.0;
                    double alpha = (c >= 19000.0f) ? 1.0 : (dt / (rc + dt));
                    for (int i = 0; i < samples; i++) {
                        int idx = i * 2;
                        short mono = (short) ((pcm[idx] & 0xff) | ((pcm[idx + 1] & 0xff) << 8));
                        lpState = lpState + alpha * (mono - lpState);
                        int lVal = Math.clamp((int) Math.round(lpState * leftGain), -32768, 32767);
                        int rVal = Math.clamp((int) Math.round(lpState * rightGain), -32768, 32767);
                        int oIdx = i * 4;
                        outBuf[oIdx] = (byte) (lVal & 0xff);
                        outBuf[oIdx + 1] = (byte) ((lVal >> 8) & 0xff);
                        outBuf[oIdx + 2] = (byte) (rVal & 0xff);
                        outBuf[oIdx + 3] = (byte) ((rVal >> 8) & 0xff);
                    }
                    line.write(outBuf, 0, samples * 4);
                }
            } catch (InterruptedException ignored) {
            } catch (Throwable ignored) {
            } finally {
                if (line != null) {
                    try { line.stop(); line.close(); } catch (Throwable ignored) {}
                }
            }
        }

        public void stop() {
            running = false;
            if (thread != null) {
                thread.interrupt();
                thread = null;
            }
            if (audioThread != null) {
                audioThread.interrupt();
                audioThread = null;
            }
            NativeImage leftover = pendingFrame.getAndSet(null);
            if (leftover != null) {
                leftover.close();
            }
        }

        private void audioReceiveLoop() {
            String httpUrl = streamUrl.replace("spatialstream://", "http://");
            String audioPathUrl = httpUrl.endsWith("/frame") ? httpUrl.replace("/frame", "/audio")
                : (httpUrl.endsWith("/stream") ? httpUrl.replace("/stream", "/audio") : (httpUrl + "/audio"));
            String localhostAudioUrl = null;
            boolean isLocal = false;
            try {
                URI u = URI.create(audioPathUrl);
                localhostAudioUrl = "http://127.0.0.1:" + u.getPort() + u.getPath();
                isLocal = isLocalAddress(u.getHost());
            } catch (Throwable ignored) {}

            String activeUrl = (isLocal && localhostAudioUrl != null) ? localhostAudioUrl : audioPathUrl;
            javax.sound.sampled.AudioFormat outFmt = new javax.sound.sampled.AudioFormat(24000.0f, 16, 2, true, false);
            javax.sound.sampled.SourceDataLine line = null;
            byte[] inBuf = new byte[4096];
            byte[] outBuf = new byte[8192];
            double lpState = 0.0;
            int consecutiveErrors = 0;

            try {
                while (running && !screen.isClosing && !screen.isFullyClosed()) {
                    HttpURLConnection conn = null;
                    try {
                        URI uri = URI.create(activeUrl);
                        conn = (HttpURLConnection) uri.toURL().openConnection();
                        conn.setConnectTimeout(2500);
                        conn.setReadTimeout(6000);
                        conn.setRequestMethod("GET");
                        conn.connect();

                        if (conn.getResponseCode() == 200) {
                            consecutiveErrors = 0;
                            if (line == null) {
                                javax.sound.sampled.DataLine.Info info = new javax.sound.sampled.DataLine.Info(javax.sound.sampled.SourceDataLine.class, outFmt);
                                if (javax.sound.sampled.AudioSystem.isLineSupported(info)) {
                                    line = (javax.sound.sampled.SourceDataLine) javax.sound.sampled.AudioSystem.getLine(info);
                                    line.open(outFmt, 16384);
                                    line.start();
                                }
                            }
                            try (InputStream in = new BufferedInputStream(conn.getInputStream(), 8192)) {
                                int leftoverByte = -1;
                                while (running && !screen.isClosing && !screen.isFullyClosed()) {
                                    int n = in.read(inBuf, 0, inBuf.length);
                                    if (n < 0) break;
                                    if (n == 0 || line == null) continue;

                                    int offset = 0;
                                    int totalBytes = n;
                                    if (leftoverByte >= 0) {
                                        short s = (short) ((leftoverByte & 0xff) | ((inBuf[0] & 0xff) << 8));
                                        leftoverByte = -1;
                                        offset = 1;
                                        totalBytes--;
                                        lpState = writeSpatialStereoSample(s, lpState, outBuf, 0);
                                        line.write(outBuf, 0, 4);
                                    }
                                    if ((totalBytes & 1) != 0) {
                                        leftoverByte = inBuf[offset + totalBytes - 1] & 0xff;
                                        totalBytes--;
                                    }
                                    int samples = totalBytes / 2;
                                    if (samples > 0) {
                                        float g = this.audioGain;
                                        float p = this.audioPan;
                                        float c = this.audioCutoff;
                                        float leftGain = g * Math.min(1.0f, 1.0f - p);
                                        float rightGain = g * Math.min(1.0f, 1.0f + p);
                                        double rc = 1.0 / (2.0 * Math.PI * c);
                                        double dt = 1.0 / 24000.0;
                                        double alpha = (c >= 19000.0f) ? 1.0 : (dt / (rc + dt));

                                        for (int i = 0; i < samples; i++) {
                                            int idx = offset + i * 2;
                                            short mono = (short) ((inBuf[idx] & 0xff) | ((inBuf[idx + 1] & 0xff) << 8));
                                            lpState = lpState + alpha * (mono - lpState);
                                            int lVal = Math.clamp((int) Math.round(lpState * leftGain), -32768, 32767);
                                            int rVal = Math.clamp((int) Math.round(lpState * rightGain), -32768, 32767);
                                            int oIdx = i * 4;
                                            outBuf[oIdx] = (byte) (lVal & 0xff);
                                            outBuf[oIdx + 1] = (byte) ((lVal >> 8) & 0xff);
                                            outBuf[oIdx + 2] = (byte) (rVal & 0xff);
                                            outBuf[oIdx + 3] = (byte) ((rVal >> 8) & 0xff);
                                        }
                                        line.write(outBuf, 0, samples * 4);
                                    }
                                }
                            }
                        } else {
                            consecutiveErrors++;
                        }
                    } catch (Throwable ignored) {
                        consecutiveErrors++;
                        if (consecutiveErrors >= 2) {
                            if (localhostAudioUrl != null && !activeUrl.equals(localhostAudioUrl)) {
                                activeUrl = localhostAudioUrl;
                            } else if (!activeUrl.equals(audioPathUrl)) {
                                activeUrl = audioPathUrl;
                            }
                            consecutiveErrors = 0;
                        }
                    } finally {
                        if (conn != null) {
                            try { conn.disconnect(); } catch (Throwable ignored) {}
                        }
                    }
                    if (running && !screen.isClosing && !screen.isFullyClosed()) {
                        try { Thread.sleep(200); } catch (InterruptedException e) { break; }
                    }
                }
            } finally {
                if (line != null) {
                    try { line.stop(); line.close(); } catch (Throwable ignored) {}
                }
            }
        }

        private double writeSpatialStereoSample(short mono, double lpState, byte[] out, int outOffset) {
            float g = this.audioGain;
            float p = this.audioPan;
            float c = this.audioCutoff;
            double rc = 1.0 / (2.0 * Math.PI * c);
            double dt = 1.0 / 24000.0;
            double alpha = (c >= 19000.0f) ? 1.0 : (dt / (rc + dt));
            lpState = lpState + alpha * (mono - lpState);
            int lVal = Math.clamp((int) Math.round(lpState * g * Math.min(1.0f, 1.0f - p)), -32768, 32767);
            int rVal = Math.clamp((int) Math.round(lpState * g * Math.min(1.0f, 1.0f + p)), -32768, 32767);
            out[outOffset] = (byte) (lVal & 0xff);
            out[outOffset + 1] = (byte) ((lVal >> 8) & 0xff);
            out[outOffset + 2] = (byte) (rVal & 0xff);
            out[outOffset + 3] = (byte) ((rVal >> 8) & 0xff);
            return lpState;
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
                RenderSystem.getDevice().createCommandEncoder().writeToTexture(screen.streamTexture, image.getPixelBytes(), 0, 0, 0, 0, w, h);
            } catch (Throwable t) {
                System.err.println("[SpatialStream-Receiver] Texture update error: " + t.getMessage());
                t.printStackTrace();
            } finally {
                image.close();
            }
        }
    }
}
