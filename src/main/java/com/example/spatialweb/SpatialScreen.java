package com.example.spatialweb;

import net.dimaskama.mcef.api.MCEFApi;
import net.dimaskama.mcef.api.MCEFBrowser;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

public class SpatialScreen {
    public final UUID id;
    public UUID ownerUuid;
    public String ownerName = "Player";
    public boolean isLocked = false;
    public float lockButtonHoverProgress = 0.0f;
    public UUID followingPlayerUuid = null;

    public Vec3 position;
    public float width = 2.4f;
    public float height = 1.35f;
    public final Quaternionf rotation = new Quaternionf();
    private final Vector3f rightVec = new Vector3f(1, 0, 0);
    private final Vector3f upVec = new Vector3f(0, 1, 0);
    private final Vector3f normalVec = new Vector3f(0, 0, 1);
    public MCEFBrowser browser;
    public volatile Throwable browserError;
    public String currentUrl;
    public enum VoiceMicMode {
        OFF("Off"),
        NEARBY("Nearby + Me"),
        OWNER_ONLY("Owner Only");

        public final String label;
        VoiceMicMode(String label) {
            this.label = label;
        }
        public VoiceMicMode next() {
            VoiceMicMode[] vals = values();
            return vals[(ordinal() + 1) % vals.length];
        }
    }

    public enum CamResolution {
        P360("360p", 640, 360),
        P720("720p", 1280, 720),
        P1080("1080p", 1920, 1080);

        public final String label;
        public final int width;
        public final int height;
        CamResolution(String label, int width, int height) {
            this.label = label;
            this.width = width;
            this.height = height;
        }
        public CamResolution next() {
            CamResolution[] vals = values();
            return vals[(ordinal() + 1) % vals.length];
        }
        public static CamResolution fromOrdinal(int ord) {
            CamResolution[] vals = values();
            return vals[Math.clamp(ord, 0, vals.length - 1)];
        }
    }

    public enum CamFps {
        FPS_15(15),
        FPS_30(30),
        FPS_60(60);

        public final int fps;
        CamFps(int fps) { this.fps = fps; }
        public CamFps next() {
            CamFps[] vals = values();
            return vals[(ordinal() + 1) % vals.length];
        }
        public static CamFps fromOrdinal(int ord) {
            CamFps[] vals = values();
            return vals[Math.clamp(ord, 0, vals.length - 1)];
        }
    }

    public volatile boolean isStreamViewer = false;
    public volatile boolean isStreamBroadcasting = false;
    public volatile VoiceMicMode voiceMicMode = VoiceMicMode.OFF;
    public volatile float voiceMicGain = 1.0f;   // 0.25 .. 2.0
    public volatile boolean voiceCamEnabled = false;
    public volatile boolean camAlwaysOn = false; // false = Auto (players in front), true = Always ON
    public volatile float camFov = 72.0f;        // 50.0 .. 100.0 degrees
    public volatile CamResolution camResolution = CamResolution.P720;
    public volatile CamFps camFps = CamFps.FPS_30;
    public volatile int camViewChunks = 6;
    public volatile String originalWebUrl = "https://www.google.com";
    public volatile boolean browserInitDeferred = false;
    public volatile boolean paintSkipActive = false;
    private int lastAppliedBrowserFps = -1;
    private long lastAdaptiveCheckMs = 0L;
    private long lastAutoResizeMs = 0L;
    private int currentAutoTier = -1;
    private boolean lastWindowActive = true;
    private Vec3 lastFollowTargetPos = null;
    private Vec3 lastFollowEyePos = null;
    public com.mojang.renderpearl.api.textures.GpuTexture streamTexture;
    public com.mojang.renderpearl.api.textures.GpuTextureView streamTextureView;

    public com.mojang.renderpearl.api.textures.GpuTextureView getActiveTextureView() {
        if (this.isStreamViewer) {
            if (this.streamTextureView != null) {
                return this.streamTextureView;
            }
            // Stream frame hasn't arrived yet; retain browser view so screen doesn't go blank
            return (this.browser != null) ? this.browser.getTextureView() : null;
        }
        if (this.browser != null) {
            var browserView = this.browser.getTextureView();
            if (browserView != null) {
                // Browser is ready and painting! Safely dispose of lingering stream texture
                if (this.streamTextureView != null) {
                    try { this.streamTextureView.close(); } catch (Throwable ignored) {}
                    this.streamTextureView = null;
                }
                if (this.streamTexture != null) {
                    try { this.streamTexture.close(); } catch (Throwable ignored) {}
                    this.streamTexture = null;
                }
                return browserView;
            }
        }
        // Browser is still initializing; retain last stream frame so screen never disappears!
        if (this.streamTextureView != null) {
            return this.streamTextureView;
        }
        return null;
    }

    public boolean hasActiveTexture() {
        return getActiveTextureView() != null;
    }
    public float screenVolume = 1.0f;
    public float audioMaxDistance = 24.0f;
    public long lastWebClickAtMs = 0L;
    private long lastFocusBridgeUpdate;
    private long lastAudioUpdateMs = 0L;
    private float lastSentAudioGain = -1.0f;
    private float lastSentAudioPan = -99.0f;
    private float lastSentAudioCutoff = -1.0f;
    private SoundPhysicsBridge.Acoustics cachedAcoustics = SoundPhysicsBridge.DEFAULT_ACOUSTICS;
    private long lastAcousticsEvalMs = 0L;
    private double lastAcousticsEyeX = Double.NaN, lastAcousticsEyeY = Double.NaN, lastAcousticsEyeZ = Double.NaN;
    private double lastAcousticsPosX = Double.NaN, lastAcousticsPosY = Double.NaN, lastAcousticsPosZ = Double.NaN;
    public int lastBrowserWidth = -1;
    public int lastBrowserHeight = -1;
    private long lastBrowserResizeAtMs = 0L;
    public int lastMouseX = Integer.MIN_VALUE;
    public int lastMouseY = Integer.MIN_VALUE;
    public boolean isPointerLocked = false;
    public boolean isCursorHidden = false;
    public double lockedCursorX = -1.0;
    public double lockedCursorY = -1.0;

    public static final int PIXELS_PER_UNIT = 450;
    public static final int MIN_BROWSER_WIDTH = 256;
    public static final int MAX_BROWSER_WIDTH = 3840;
    public static final int MIN_BROWSER_HEIGHT = 144;
    public static final int MAX_BROWSER_HEIGHT = 2160;
    public static final int AUTO_MAX_WIDTH = 2560;
    public static final int AUTO_MAX_HEIGHT = 1440;
    private static final double DEFAULT_SCREEN_DIAGONAL = Math.hypot(2.4, 1.35);
    public static final float ROTATION_GRID_DEGREES = 10.0f;
    public static final double HANDLE_POPUP_DISTANCE = 6.0;
    public static final long ROTATION_IDLE_TIMEOUT_MS = 5000L;

    public enum BrowserResolutionMode {
        LOW("Low", "480p", 480),
        MEDIUM("Medium", "720p", 720),
        HIGH("High", "1080p", 1080),
        CUSTOM("Custom", "Custom", 0);

        public final String label;
        public final String tag;
        public final int targetHeight;

        BrowserResolutionMode(String label, String tag, int targetHeight) {
            this.label = label;
            this.tag = tag;
            this.targetHeight = targetHeight;
        }

        public static BrowserResolutionMode fromName(String raw) {
            if (raw == null || raw.isBlank()) return MEDIUM;
            try {
                return valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                return MEDIUM;
            }
        }
    }

    public BrowserResolutionMode browserResMode = BrowserResolutionMode.MEDIUM;
    public boolean autoResolutionEnabled = true;
    public int customBrowserWidth = 1280;
    public int customBrowserHeight = 720;

    public enum HitZone { NONE, WEB, FRAME_MARGIN, TOP_BAR, MINIMIZE_BAR, FOLLOW_BUTTON, LOCK_BUTTON, CORNER_TL, CORNER_TR, CORNER_BL, CORNER_BR, CALL_OVERLAY, CALL_CAM_BTN, CALL_MIC_BTN, CALL_END_BTN, CALL_REQ_POPUP, CALL_REQ_ACCEPT_BTN, CALL_REQ_DECLINE_BTN, CALL_REQ_CANCEL_BTN }
    public enum RotAxis { NONE, X, Y, Z }

    public RotAxis currentRotAxis = RotAxis.NONE;
    public long lastRotationActivityMs = 0L;
    public float yawDeg = 0.0f;
    public float pitchDeg = 0.0f;
    public float rollDeg = 0.0f;
    public float rotationStepDegrees = 10.0f;
    public float axisBaselineDeg = 0.0f;
    public float axisDeltaDeg = 0.0f;

    // Follow mode: follows player position (and optionally facing direction)
    public boolean isFollowingPlayer = false;
    public boolean isFollowingFacing = false;
    public Vec3 followOffset = null;
    public Vec3 followFacingLocalOffset = null;
    public final Quaternionf followFacingRelRot = new Quaternionf();
    private boolean hasPreFollowRotation = false;
    private float preFollowYawDeg = 0.0f;
    private float preFollowPitchDeg = 0.0f;
    private float preFollowRollDeg = 0.0f;
    public float followButtonHoverProgress = 0.0f;

    // Block grid snapping (1 = per block, 2 = per half-block, 4 = per quarter-block, etc.)
    public boolean gridSnapEnabled = false;
    public float gridSubdivisions = 1.0f;

    public boolean isDraggingMove = false;
    public HitZone activeResizeCorner = HitZone.NONE;
    public double dragDistance = 2.5;
    private Vec3 resizeAnchor;
    private Vec3 resizeGrabOffset;
    private float resizeInitialWidth;
    private float resizeInitialHeight;
    private Vec3 moveGrabOffset;

    // Per-screen visual customization
    public boolean borderEnabled = false;
    public int borderColor = 0xFFFFFF;
    public float borderOpacity = 0.92f;
    public float borderThickness = 0.015f;
    public int highlightColor = 0xFFFFFF;
    public int chromeColor = 0xFFFFFF;

    // Spawn / close popup animation & per-handle animations
    public float screenLifeProgress = 0.0f;
    public boolean isClosing = false;
    public float topBarPopupProgress = 0.0f;
    public final float[] cornerPopupProgress = new float[4];
    private final boolean[] nearCornerScratch = new boolean[4];
    public float focusGlowProgress = 0.0f;
    public float topBarHoverProgress = 0.0f;
    public final float[] cornerHoverProgress = new float[4];
    public float callCamHoverProgress = 0.0f;
    public float callMicHoverProgress = 0.0f;
    public float callEndHoverProgress = 0.0f;
    public float callReqAcceptHoverProgress = 0.0f;
    public float callReqDeclineHoverProgress = 0.0f;
    public float callReqCancelHoverProgress = 0.0f;
    public boolean isMinimized = false;
    public float minimizeProgress = 0.0f;
    public float minimizeBarPopupProgress = 0.0f;
    public float minimizeBarHoverProgress = 0.0f;
    private long lastAnimUpdateNanos = 0L;

    // World dimension tag (e.g. "minecraft:overworld", "minecraft:the_nether", "minecraft:the_end")
    public String dimension = "minecraft:overworld";

    public record RayHit(SpatialScreen screen, double distance, float u, float v, HitZone zone) {}
    public record CallBannerLayout(float pillHalfW, float pillY0, float pillY1, float sideGap, float sideBtnW, float btnY0, float btnY1) {}

    public CallBannerLayout computeCallBannerLayout(float lifeScale) {
        float sf = getScaleFactor();
        float halfH = (this.height * 0.5f) * lifeScale;
        float borderOff = (this.borderEnabled && this.borderOpacity > 0.002f) ? this.borderThickness : 0.0f;
        float glowStartH = halfH + borderOff;
        float gap = getHandleGap();
        float thick = getHandleThickness();
        float barT = Math.clamp(this.topBarPopupProgress, 0.0f, 1.0f);
        float topBarLift = barT * (thick + 0.022f * sf);
        float pillY0 = this.isMinimized
            ? (-glowStartH - gap + 0.024f * sf)
            : (glowStartH + gap + 0.015f * sf + topBarLift);
        float pillH = 0.125f * sf;
        float pillY1 = pillY0 + pillH;
        float pillHalfW = Math.clamp(this.width * 0.20f, 0.26f * sf, 0.44f * sf);
        float sideGap = 0.024f * sf;
        float sideBtnW = 0.195f * sf;
        float btnH = 0.095f * sf;
        float btnCenterY = (pillY0 + pillY1) * 0.5f;
        float btnY0 = btnCenterY - btnH * 0.5f;
        float btnY1 = btnCenterY + btnH * 0.5f;
        return new CallBannerLayout(pillHalfW, pillY0, pillY1, sideGap, sideBtnW, btnY0, btnY1);
    }

    public SpatialScreen(Vec3 pos, Vec3 facingPoint, String url) {
        this(UUID.randomUUID(), pos, facingPoint, url);
    }

    public SpatialScreen(UUID id, Vec3 pos, Vec3 facingPoint, String url) {
        this.id = id != null ? id : UUID.randomUUID();
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.player != null) {
            this.ownerUuid = mc.player.getUUID();
            this.ownerName = mc.player.getName().getString();
        } else {
            this.ownerUuid = UUID.randomUUID();
            this.ownerName = "Player";
        }
        this.position = pos;
        this.currentUrl = normalizeUrl(url);
        Vec3 dir = facingPoint.subtract(pos);
        if (dir.lengthSqr() > 1e-6) {
            Vec3 norm = dir.normalize();
            float rawYaw = (float) Math.toDegrees(Math.atan2(norm.x, norm.z));
            float rawPitch = (float) Math.toDegrees(Math.asin(Math.clamp(-norm.y, -1.0, 1.0)));
            this.yawDeg = snapToGrid(rawYaw);
            this.pitchDeg = snapToGrid(rawPitch);
        }
        this.rollDeg = 0.0f;
        updateRotationFromAngles();

        if (mc != null && mc.level != null) {
            this.dimension = mc.level.dimension().identifier().toString();
        }

        initBrowser();
    }

    public SpatialScreen(
        Vec3 pos,
        float yaw,
        float pitch,
        float roll,
        float width,
        float height,
        String url,
        String dimension
    ) {
        this(UUID.randomUUID(), null, null, false, pos, yaw, pitch, roll, width, height, url, dimension);
    }

    public SpatialScreen(
        UUID id,
        UUID ownerUuid,
        String ownerName,
        boolean isLocked,
        Vec3 pos,
        float yaw,
        float pitch,
        float roll,
        float width,
        float height,
        String url,
        String dimension
    ) {
        this.id = id != null ? id : UUID.randomUUID();
        Minecraft mc = Minecraft.getInstance();
        if (ownerUuid != null) {
            this.ownerUuid = ownerUuid;
            this.ownerName = (ownerName != null && !ownerName.isBlank()) ? ownerName : "Player";
        } else if (mc != null && mc.player != null) {
            this.ownerUuid = mc.player.getUUID();
            this.ownerName = mc.player.getName().getString();
        } else {
            this.ownerUuid = UUID.randomUUID();
            this.ownerName = (ownerName != null && !ownerName.isBlank()) ? ownerName : "Player";
        }
        this.isLocked = isLocked;
        this.position = pos;
        this.yawDeg = yaw;
        this.pitchDeg = pitch;
        this.rollDeg = roll;
        this.width = Math.clamp(width, 0.4f, 16.0f);
        this.height = Math.clamp(height, 0.225f, 9.0f);
        this.currentUrl = normalizeUrl(url);
        this.dimension = (dimension != null && !dimension.isBlank()) ? dimension : "minecraft:overworld";
        updateRotationFromAngles();

        initBrowser(true);
    }

    private void initBrowser() {
        initBrowser(false);
    }

    private void initBrowser(boolean allowDefer) {
        if (this.currentUrl != null && this.currentUrl.startsWith("spatialstream://")) {
            this.isStreamViewer = true;
            this.browserInitDeferred = false;
            SpatialStreamManager.startReceiving(this, this.currentUrl);
            return;
        }
        if (allowDefer) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.level != null && mc.player != null) {
                String curDim = mc.level.dimension().identifier().toString();
                double wakeDist = SpatialWorldRenderer.getMaxRenderDistance(mc) + 12.0;
                boolean differentDim = this.dimension != null && !curDim.equals(this.dimension);
                boolean tooFar = this.position != null && this.position.distanceToSqr(mc.player.position()) > wakeDist * wakeDist;
                if (this.isMinimized || differentDim || tooFar) {
                    this.browserInitDeferred = true;
                    return;
                }
            }
        }
        this.browserInitDeferred = false;
        SpatialWebClient.MCEF_INITIALIZATION.getFuture()
            .thenAccept(api -> Minecraft.getInstance().execute(() -> {
                try {
                    if (this.isClosing || this.isFullyClosed() || this.browser != null) {
                        return;
                    }
                    if (allowDefer && this.isMinimized) {
                        this.browserInitDeferred = true;
                        return;
                    }
                    int pxW = computeTargetBrowserWidth();
                    int pxH = computeTargetBrowserHeight();
                    this.browser = api.createBrowser(this.currentUrl, false);
                    this.browser.resize(pxW, pxH);
                    SpatialBrowserKeyBridge.setBrowserFrameRate(this.browser, 30);
                    this.lastAppliedBrowserFps = 30;
                    this.lastBrowserWidth = pxW;
                    this.lastBrowserHeight = pxH;
                    this.lastBrowserResizeAtMs = System.currentTimeMillis();
                    SpatialBrowserKeyBridge.installFocusTracker(this.browser);
                    System.out.println("[SpatialWeb] Browser initialized for " + this.currentUrl + " in " + this.dimension);
                } catch (Throwable error) {
                    this.browserError = error;
                    System.err.println("[SpatialWeb] Browser creation failed for " + this.currentUrl);
                    error.printStackTrace();
                }
            }))
            .exceptionally(error -> {
                this.browserError = error;
                System.err.println("[SpatialWeb] MCEF initialization failed before browser creation");
                error.printStackTrace();
                return null;
            });
    }

    public String getCurrentUrl() {
        if (this.isStreamBroadcasting && this.originalWebUrl != null) {
            return this.originalWebUrl;
        }
        if (this.isStreamViewer || (this.currentUrl != null && this.currentUrl.startsWith("spatialstream://"))) {
            return this.currentUrl != null ? this.currentUrl : "https://www.google.com";
        }
        String live = SpatialBrowserKeyBridge.getUrl(browser);
        if (live != null && !live.isBlank()) {
            this.currentUrl = live;
        }
        return this.currentUrl != null ? this.currentUrl : "https://www.google.com";
    }

    public volatile String lastRemoteNavigatedUrl = null;
    public volatile String lastSyncedUrl = "https://www.google.com";
    public volatile String pendingDebouncedUrl = null;
    public volatile long pendingDebounceDeadlineMs = 0L;

    public void flushPendingDebouncedUrl() {
        if (this.pendingDebouncedUrl != null) {
            String debounced = this.pendingDebouncedUrl;
            this.pendingDebouncedUrl = null;
            if (!SpatialScreen.isSamePageOrVideo(this.lastSyncedUrl, debounced)) {
                this.lastSyncedUrl = debounced;
                if (com.example.spatialweb.network.SpatialClientNetworking.isServerAvailable() && canLocalPlayerModify()) {
                    com.example.spatialweb.network.SpatialClientNetworking.sendNavigateUrl(this.id, debounced);
                }
            }
        }
    }

    public void loadUrl(String rawInput) {
        loadUrl(rawInput, true);
    }

    public void loadUrl(String rawInput, boolean syncToServer) {
        if (this.isClosing || this.isFullyClosed()) return;
        String normalized = normalizeUrl(rawInput);
        if (normalized.isEmpty()) return;

        if (normalized.startsWith("spatialstream://")) {
            this.currentUrl = normalized;
            this.lastSyncedUrl = normalized;
            if (!this.isStreamBroadcasting) {
                this.isStreamViewer = true;
                // Note: Defer closing browser until first stream frame arrives to prevent blank frame
                SpatialStreamManager.startReceiving(this, normalized);
            }
            if (syncToServer && com.example.spatialweb.network.SpatialClientNetworking.isServerAvailable() && canLocalPlayerModify()) {
                com.example.spatialweb.network.SpatialClientNetworking.sendNavigateUrl(this.id, normalized);
            }
            return;
        }

        boolean wasStreamViewer = this.isStreamViewer;
        if (wasStreamViewer) {
            this.isStreamViewer = false;
            SpatialStreamManager.stopReceiving(this);
        }

        this.currentUrl = normalized;
        this.lastSyncedUrl = normalized;

        if (this.isStreamBroadcasting) {
            this.originalWebUrl = normalized;
            if (this.browser != null) {
                SpatialBrowserKeyBridge.loadUrl(this.browser, normalized);
                this.lastSentAudioGain = -1.0f;
            }
            return;
        }

        if (this.browser != null) {
            String currentLiveUrl = SpatialBrowserKeyBridge.getUrl(this.browser);
            if (isSamePageOrVideo(currentLiveUrl, normalized)) {
                // Broadcaster or local player already rendering this page/video!
                // Do NOT reload or interrupt playback; simply update state and sync to server.
                if (syncToServer && com.example.spatialweb.network.SpatialClientNetworking.isServerAvailable() && canLocalPlayerModify()) {
                    com.example.spatialweb.network.SpatialClientNetworking.sendNavigateUrl(this.id, normalized);
                } else if (!syncToServer) {
                    // Already synced from remote server
                } else {
                    SpatialSessionManager.markDirty();
                }
                return;
            }
        }

        if (this.browser == null) {
            initBrowser(false);
        } else {
            SpatialBrowserKeyBridge.loadUrl(this.browser, normalized);
            this.lastSentAudioGain = -1.0f;
        }
        if (syncToServer && com.example.spatialweb.network.SpatialClientNetworking.isServerAvailable() && canLocalPlayerModify()) {
            com.example.spatialweb.network.SpatialClientNetworking.sendNavigateUrl(this.id, normalized);
        } else if (!syncToServer) {
            // Already synced from remote server
        } else {
            SpatialSessionManager.markDirty();
        }
    }

    public static boolean isSameUrl(String u1, String u2) {
        if (u1 == null && u2 == null) return true;
        if (u1 == null || u2 == null) return false;
        String s1 = normalizeUrl(u1).trim();
        String s2 = normalizeUrl(u2).trim();
        if (s1.equalsIgnoreCase(s2)) return true;
        while (s1.endsWith("/")) s1 = s1.substring(0, s1.length() - 1);
        while (s2.endsWith("/")) s2 = s2.substring(0, s2.length() - 1);
        return s1.equalsIgnoreCase(s2);
    }

    public static boolean isSamePageOrVideo(String u1, String u2) {
        if (isSameUrl(u1, u2)) return true;
        if (u1 == null || u2 == null) return false;
        String v1 = extractYoutubeVideoId(u1);
        String v2 = extractYoutubeVideoId(u2);
        if (v1 != null && v2 != null && !v1.isBlank() && v1.equals(v2)) {
            return true;
        }
        return false;
    }

    public static String extractYoutubeVideoId(String url) {
        if (url == null) return null;
        String lower = url.toLowerCase(java.util.Locale.ROOT);
        if (!lower.contains("youtube.com") && !lower.contains("youtu.be")) return null;
        try {
            if (lower.contains("youtu.be/")) {
                int idx = url.indexOf("youtu.be/");
                String sub = url.substring(idx + 9);
                int end = sub.length();
                for (int i = 0; i < sub.length(); i++) {
                    char c = sub.charAt(i);
                    if (c == '?' || c == '&' || c == '#' || c == '/') {
                        end = i;
                        break;
                    }
                }
                String id = sub.substring(0, end).trim();
                return id.isEmpty() ? null : id;
            }
            int vIdx = url.indexOf("v=");
            if (vIdx >= 0) {
                String sub = url.substring(vIdx + 2);
                int end = sub.length();
                for (int i = 0; i < sub.length(); i++) {
                    char c = sub.charAt(i);
                    if (c == '&' || c == '#' || c == '/') {
                        end = i;
                        break;
                    }
                }
                String id = sub.substring(0, end).trim();
                return id.isEmpty() ? null : id;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    public static boolean isSameHost(String u1, String u2) {
        if (u1 == null || u2 == null) return false;
        String h1 = extractHost(u1);
        String h2 = extractHost(u2);
        return h1 != null && !h1.isEmpty() && h1.equalsIgnoreCase(h2);
    }

    public static String extractHost(String url) {
        if (url == null) return "";
        try {
            int protoEnd = url.indexOf("://");
            String rest = protoEnd >= 0 ? url.substring(protoEnd + 3) : url;
            int slash = rest.indexOf("/");
            String hostAndPort = slash >= 0 ? rest.substring(0, slash) : rest;
            int colon = hostAndPort.indexOf(":");
            return colon >= 0 ? hostAndPort.substring(0, colon).toLowerCase(java.util.Locale.ROOT) : hostAndPort.toLowerCase(java.util.Locale.ROOT);
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static String normalizeUrl(String rawInput) {
        if (rawInput == null) return "https://www.google.com";
        String trimmed = rawInput.trim();
        if (trimmed.isEmpty()) return "https://www.google.com";
        String lower = trimmed.toLowerCase(java.util.Locale.ROOT);
        if (lower.equals("instagram.com") || lower.equals("www.instagram.com")
            || lower.equals("http://instagram.com") || lower.equals("http://instagram.com/")
            || lower.equals("https://instagram.com") || lower.equals("https://instagram.com/")) {
            return "https://www.instagram.com/";
        }
        if (lower.startsWith("spatialstream://") || lower.startsWith("http://") || lower.startsWith("https://")
            || lower.startsWith("file://") || lower.startsWith("about:")
            || lower.startsWith("data:")) {
            return trimmed;
        }
        if (!trimmed.contains(" ") && (trimmed.contains(".") || lower.startsWith("localhost"))) {
            return "https://" + trimmed;
        }
        return "https://www.google.com/search?q=" + URLEncoder.encode(trimmed, StandardCharsets.UTF_8);
    }

    /**
     * Computes the distance-based volume gain [0.0, 1.0] from a world position
     * to the closest point on this screen surface using {@link #audioMaxDistance}.
     */
    public float computeAudioDistanceGain(Vec3 listenerOrSpeakerPos) {
        if (listenerOrSpeakerPos == null || position == null || rightVec == null || upVec == null) {
            return 0.0f;
        }
        double relX = listenerOrSpeakerPos.x - position.x;
        double relY = listenerOrSpeakerPos.y - position.y;
        double relZ = listenerOrSpeakerPos.z - position.z;

        double localX = Math.clamp(relX * rightVec.x + relY * rightVec.y + relZ * rightVec.z, -width * 0.5, width * 0.5);
        double localY = Math.clamp(relX * upVec.x + relY * upVec.y + relZ * upVec.z, -height * 0.5, height * 0.5);

        double closestX = position.x + rightVec.x * localX + upVec.x * localY;
        double closestY = position.y + rightVec.y * localX + upVec.y * localY;
        double closestZ = position.z + rightVec.z * localX + upVec.z * localY;

        double dx = closestX - listenerOrSpeakerPos.x;
        double dy = closestY - listenerOrSpeakerPos.y;
        double dz = closestZ - listenerOrSpeakerPos.z;
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);

        float maxDist = Math.max(3.0f, audioMaxDistance);
        float refDist = Math.min(1.8f, maxDist * 0.25f);
        if (dist >= maxDist) {
            return 0.0f;
        }
        if (dist <= refDist) {
            return 1.0f;
        }
        float norm = (float) ((dist - refDist) / (maxDist - refDist));
        float inv = 1.0f - norm;
        return inv * inv;
    }

    public void updateSpatialAudio(Vec3 eyePos, Vec3 lookVec, float masterSoundVolume, double maxRenderDist) {
        boolean inCall = SpatialCallManager.isScreenInCall(this.id);
        if (browser == null && !isStreamViewer && !inCall) return;
        long now = System.currentTimeMillis();
        if (now - lastAudioUpdateMs < 100L) return;

        double relX = eyePos.x - position.x;
        double relY = eyePos.y - position.y;
        double relZ = eyePos.z - position.z;
        float distGain = computeAudioDistanceGain(eyePos);

        // Subtle muffling when standing behind the back of the screen
        double normalDot = relX * normalVec.x + relY * normalVec.y + relZ * normalVec.z;
        float facingFactor = normalDot < -0.15 ? 0.68f : 1.0f;

        float lifeGain = Math.clamp(screenLifeProgress, 0.0f, 1.0f);
        float renderDistGain = SpatialWorldRenderer.computeRenderDistanceAlpha(
            this,
            eyePos,
            maxRenderDist
        );

        float baseGain = distGain * facingFactor * screenVolume * masterSoundVolume * lifeGain * renderDistGain;
        if (!inCall && baseGain <= 0.001f) {
            lastAudioUpdateMs = now;
            if (lastSentAudioGain > 0.001f || lastSentAudioGain < 0.0f) {
                lastSentAudioGain = 0.0f;
                lastSentAudioPan = 0.0f;
                lastSentAudioCutoff = 20000.0f;
                if (isStreamViewer) {
                    SpatialStreamManager.updateReceiverAudio(this.id, 0.0f, 0.0f, 20000.0f);
                } else if (browser != null) {
                    SpatialBrowserKeyBridge.updateSpatialAudio(browser, 0.0f, 0.0f, 20000.0f);
                }
            }
            return;
        }

        // Sound Physics Remastered acoustics (block occlusion, lowpass filtering, and attenuation)
        SoundPhysicsBridge.Acoustics acoustics;
        if (SoundPhysicsBridge.isSoundPhysicsLoaded()) {
            double deX = eyePos.x - lastAcousticsEyeX;
            double deY = eyePos.y - lastAcousticsEyeY;
            double deZ = eyePos.z - lastAcousticsEyeZ;
            double dpX = position.x - lastAcousticsPosX;
            double dpY = position.y - lastAcousticsPosY;
            double dpZ = position.z - lastAcousticsPosZ;
            boolean moved = Double.isNaN(lastAcousticsEyeX)
                || (deX * deX + deY * deY + deZ * deZ) > 0.0225
                || (dpX * dpX + dpY * dpY + dpZ * dpZ) > 0.0225;
            if (moved || (now - lastAcousticsEvalMs) >= 160L) {
                cachedAcoustics = SoundPhysicsBridge.evaluate(this.position, eyePos, Minecraft.getInstance().level);
                lastAcousticsEvalMs = now;
                lastAcousticsEyeX = eyePos.x;
                lastAcousticsEyeY = eyePos.y;
                lastAcousticsEyeZ = eyePos.z;
                lastAcousticsPosX = position.x;
                lastAcousticsPosY = position.y;
                lastAcousticsPosZ = position.z;
            }
            acoustics = cachedAcoustics;
        } else {
            acoustics = SoundPhysicsBridge.DEFAULT_ACOUSTICS;
        }

        float targetGain = Math.clamp(baseGain * acoustics.gainFactor(), 0.0f, 1.0f);

        // If screen has been muted and remains muted, sleep audio updates completely
        if (targetGain <= 0.001f && lastSentAudioGain <= 0.001f && !inCall) {
            lastAudioUpdateMs = now;
            return;
        }

        float targetCutoff = acoustics.cutoffFrequency();

        // Stereo left/right pan in [-1, 1] relative to player's horizontal look direction
        // In Minecraft (+X East, +Z South), player's right-ear vector is (-look.z, 0, look.x)
        double lookHorizLen = Math.sqrt(lookVec.x * lookVec.x + lookVec.z * lookVec.z);
        float rightEarX = lookHorizLen > 1e-4 ? (float) (-lookVec.z / lookHorizLen) : 1.0f;
        float rightEarZ = lookHorizLen > 1e-4 ? (float) (lookVec.x / lookHorizLen) : 0.0f;

        double toCenterX = position.x - eyePos.x;
        double toCenterZ = position.z - eyePos.z;
        double horizDist = Math.sqrt(toCenterX * toCenterX + toCenterZ * toCenterZ);
        double rightProj = (toCenterX * rightEarX + toCenterZ * rightEarZ) / Math.max(horizDist, 1.35);
        float targetPan = Math.clamp((float) rightProj, -1.0f, 1.0f);

        if (inCall) {
            SpatialCallManager.updateScreenSpatialAudio(this.id, targetGain, targetPan, targetCutoff);
        }

        boolean changed = Math.abs(targetGain - lastSentAudioGain) >= 0.008f
            || Math.abs(targetPan - lastSentAudioPan) >= 0.015f
            || Math.abs(targetCutoff - lastSentAudioCutoff) >= 120.0f;
        if (changed || (now - lastAudioUpdateMs) >= 5000L) {
            lastAudioUpdateMs = now;
            lastSentAudioGain = targetGain;
            lastSentAudioPan = targetPan;
            lastSentAudioCutoff = targetCutoff;
            float browserGain = inCall ? 0.0f : targetGain;
            if (isStreamViewer) {
                SpatialStreamManager.updateReceiverAudio(this.id, browserGain, targetPan, targetCutoff);
            } else if (browser != null) {
                SpatialBrowserKeyBridge.updateSpatialAudio(browser, browserGain, targetPan, targetCutoff);
            }
        }
    }

    public void forceSpatialAudioSync() {
        this.lastSentAudioGain = -1.0f;
        this.lastSentAudioPan = -99.0f;
        this.lastSentAudioCutoff = -1.0f;
        this.lastAudioUpdateMs = 0L;
    }

    public void updateTextInputFocus() {
        if (browser == null || paintSkipActive) return;
        long now = System.currentTimeMillis();
        if (SpatialManager.keyboardFocusedScreen != this && (now - this.lastWebClickAtMs) > 5000L) {
            return;
        }
        if (now - lastFocusBridgeUpdate >= 900L) {
            lastFocusBridgeUpdate = now;
            SpatialBrowserKeyBridge.pollTextInputFocus(browser);
        }
    }

    public void moveMouseIfChanged(int bx, int by) {
        if (browser == null) return;
        if (bx != lastMouseX || by != lastMouseY) {
            lastMouseX = bx;
            lastMouseY = by;
            browser.onMouseMoved(bx, by);
        }
    }

    public Vector3f getRight() { return rightVec; }
    public Vector3f getUp() { return upVec; }
    public Vector3f getNormal() { return normalVec; }

    public static final float BASE_HANDLE_GAP = 0.045f;
    public static final float BASE_HANDLE_THICKNESS = 0.032f;
    public static final float BASE_CORNER_ARM_LENGTH = 0.24f;
    public static final float BASE_TOP_BAR_HALF_WIDTH = 0.28f;
    public static final float BASE_BOTTOM_BAR_HALF_WIDTH = 0.18f;

    public static final float HANDLE_GAP = BASE_HANDLE_GAP;
    public static final float HANDLE_THICKNESS = BASE_HANDLE_THICKNESS;
    public static final float CORNER_ARM_LENGTH = BASE_CORNER_ARM_LENGTH;
    public static final float TOP_BAR_HALF_WIDTH = BASE_TOP_BAR_HALF_WIDTH;
    public static final float BOTTOM_BAR_HALF_WIDTH = BASE_BOTTOM_BAR_HALF_WIDTH;

    public float getScaleFactor() {
        float minDim = Math.min(width, height);
        return Math.clamp(minDim / 0.85f, 0.45f, 1.25f);
    }

    public float getHandleThickness() {
        return BASE_HANDLE_THICKNESS * getScaleFactor();
    }

    public float getHandleGap() {
        return BASE_HANDLE_GAP * getScaleFactor();
    }

    public float getCornerArmLength() {
        float maxArm = Math.min(width * 0.5f, height * 0.5f) * 0.55f;
        float desired = BASE_CORNER_ARM_LENGTH * getScaleFactor();
        return Math.clamp(Math.min(desired, maxArm), 0.05f, 0.32f);
    }

    public float getFollowButtonSize() {
        return getHandleThickness() * 1.15f;
    }

    public float getFollowButtonGap() {
        return 0.012f * getScaleFactor();
    }

    public float getTopBarHalfWidth() {
        float scale = getScaleFactor();
        float btnSize = getFollowButtonSize();
        float btnGap = getFollowButtonGap();
        float armL = getCornerArmLength();
        float maxHalfW = Math.max(0.06f, (width * 0.5f) - armL * 0.45f - (btnGap + btnSize));
        float desired = BASE_TOP_BAR_HALF_WIDTH * scale;
        return Math.clamp(Math.min(desired, maxHalfW), getHandleThickness() * 2.0f, BASE_TOP_BAR_HALF_WIDTH * 1.5f);
    }

    public float getFollowButtonCenterX() {
        return getTopBarHalfWidth() + getFollowButtonGap() + getFollowButtonSize() * 0.5f;
    }

    public float getBottomBarHalfWidth() {
        float scale = getScaleFactor();
        float armL = getCornerArmLength();
        float maxHalfW = Math.max(0.06f, (width * 0.5f) - armL * 0.45f);
        float desired = BASE_BOTTOM_BAR_HALF_WIDTH * scale;
        return Math.clamp(Math.min(desired, maxHalfW), getHandleThickness() * 2.5f, BASE_BOTTOM_BAR_HALF_WIDTH * 1.5f);
    }

    public UUID getId() { return id; }
    public UUID getOwnerUuid() { return ownerUuid; }
    public String getOwnerName() { return ownerName != null ? ownerName : "Player"; }
    public boolean isLocked() { return isLocked; }
    public void setLocked(boolean locked) { this.isLocked = locked; }
    public void toggleLock() { this.isLocked = !this.isLocked; }
    public float getLockButtonCenterX() { return -getFollowButtonCenterX(); }

    public boolean isLocalPlayerOwner() {
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.player == null) return true;
        return ownerUuid != null && ownerUuid.equals(client.player.getUUID());
    }

    public boolean isLocalPlayerOp() {
        Minecraft client = Minecraft.getInstance();
        if (client == null) return true;
        if (client.hasSingleplayerServer()) return true;
        return com.example.spatialweb.network.SpatialClientNetworking.isClientOp();
    }

    public boolean isLocalPlayerOwnerOrOp() {
        return isLocalPlayerOwner() || isLocalPlayerOp();
    }

    public boolean canLocalPlayerInteract() {
        return !isLocked || isLocalPlayerOwnerOrOp();
    }

    public boolean canLocalPlayerModify() {
        return !isLocked || isLocalPlayerOwnerOrOp();
    }

    public boolean canLocalPlayerLock() {
        return isLocalPlayerOwnerOrOp();
    }

    public boolean canLocalPlayerDelete() {
        return isLocalPlayerOwnerOrOp();
    }

    public void toggleMinimized() {
        this.isMinimized = !this.isMinimized;
        if (this.isMinimized) {
            this.currentRotAxis = RotAxis.NONE;
            this.isDraggingMove = false;
            this.activeResizeCorner = HitZone.NONE;
        }
        SpatialSessionManager.markDirty();
    }

    public void adjustDragDistance(double delta) {
        this.dragDistance = Math.clamp(this.dragDistance + delta, 0.6, 30.0);
        Minecraft client = Minecraft.getInstance();
        if (client.player != null) {
            Vec3 eye = client.player.getEyePosition(1.0f);
            Vec3 look = client.player.getViewVector(1.0f);
            updateDragAndResize(eye, look);
        }
    }

    public void adjustDistanceAlongLook(double delta) {
        Minecraft client = Minecraft.getInstance();
        if (client.player == null) return;
        Vec3 eye = client.player.getEyePosition(1.0f);
        Vec3 toScreen = this.position.subtract(eye);
        double currentDist = toScreen.length();
        if (currentDist > 1e-4) {
            Vec3 dir = toScreen.normalize();
            double newDist = Math.clamp(currentDist + delta, 0.6, 30.0);
            Vec3 rawPos = eye.add(dir.scale(newDist));
            this.position = gridSnapEnabled ? snapVec3ToBlockGrid(rawPos, gridSubdivisions) : rawPos;
            this.dragDistance = newDist;
            this.lastFollowTargetPos = null;
        this.lastFollowEyePos = null;
        refreshFollowAnchorFromPlayer();
            SpatialSessionManager.markDirty();
            com.example.spatialweb.network.SpatialClientNetworking.sendThrottledUpdateTransform(this);
        }
    }

    public void beginClose() {
        this.isClosing = true;
        this.currentRotAxis = RotAxis.NONE;
        this.isDraggingMove = false;
        this.activeResizeCorner = HitZone.NONE;
        this.isMinimized = false;
        this.isFollowingPlayer = false;
        this.isFollowingFacing = false;
        this.followOffset = null;
        this.followFacingLocalOffset = null;
        this.lastFollowTargetPos = null;
        this.lastFollowEyePos = null;
    }

    public boolean isFullyClosed() {
        return this.isClosing && this.screenLifeProgress <= 0.002f;
    }

    public RayHit raycast(Vec3 rayOrigin, Vec3 rayDir, double maxDist) {
        if (isClosing || screenLifeProgress < 0.15f) return null;
        Vector3f n = normalVec;
        double denom = rayDir.x * n.x + rayDir.y * n.y + rayDir.z * n.z;
        if (Math.abs(denom) < 1e-6) return null;

        double dx = position.x - rayOrigin.x;
        double dy = position.y - rayOrigin.y;
        double dz = position.z - rayOrigin.z;
        double t = (dx * n.x + dy * n.y + dz * n.z) / denom;
        if (t < 0 || t > maxDist) return null;

        double relX = (rayOrigin.x + rayDir.x * t) - position.x;
        double relY = (rayOrigin.y + rayDir.y * t) - position.y;
        double relZ = (rayOrigin.z + rayDir.z * t) - position.z;

        Vector3f rVec = rightVec;
        Vector3f uVec = upVec;
        double localX = relX * rVec.x + relY * rVec.y + relZ * rVec.z;
        double localY = relX * uVec.x + relY * uVec.y + relZ * uVec.z;

        double halfW = width * 0.5;
        double halfH = height * 0.5;
        double borderOff = (borderEnabled && borderOpacity > 0.002f) ? borderThickness : 0.0;
        double handleHalfW = halfW + borderOff;
        double handleHalfH = halfH + borderOff;

        float u = (float) ((localX + halfW) / width);
        float v = (float) ((halfH - localY) / height);

        if (SpatialCallManager.getIncomingRequest(this.id) != null
            || SpatialCallManager.getOutgoingRequest(this.id) != null) {
            CallBannerLayout bl = computeCallBannerLayout(1.0f);
            double hitPad = 0.015 * getScaleFactor();
            boolean incoming = SpatialCallManager.getIncomingRequest(this.id) != null;
            if (incoming) {
                if (localX >= -bl.pillHalfW() - bl.sideGap() - bl.sideBtnW() - hitPad
                    && localX <= -bl.pillHalfW() - bl.sideGap() + hitPad
                    && localY >= bl.btnY0() - hitPad && localY <= bl.btnY1() + hitPad) {
                    return new RayHit(this, t, u, v, HitZone.CALL_REQ_ACCEPT_BTN);
                }
                if (localX >= bl.pillHalfW() + bl.sideGap() - hitPad
                    && localX <= bl.pillHalfW() + bl.sideGap() + bl.sideBtnW() + hitPad
                    && localY >= bl.btnY0() - hitPad && localY <= bl.btnY1() + hitPad) {
                    return new RayHit(this, t, u, v, HitZone.CALL_REQ_DECLINE_BTN);
                }
            } else {
                if (localX >= bl.pillHalfW() + bl.sideGap() - hitPad
                    && localX <= bl.pillHalfW() + bl.sideGap() + bl.sideBtnW() + hitPad
                    && localY >= bl.btnY0() - hitPad && localY <= bl.btnY1() + hitPad) {
                    return new RayHit(this, t, u, v, HitZone.CALL_REQ_CANCEL_BTN);
                }
            }
            if (Math.abs(localX) <= bl.pillHalfW() + hitPad
                && localY >= bl.pillY0() - hitPad && localY <= bl.pillY1() + hitPad) {
                return new RayHit(this, t, u, v, HitZone.CALL_REQ_POPUP);
            }
        }

        if (t <= HANDLE_POPUP_DISTANCE) {
            HitZone handleZone = classifyHandleZone(localX, localY, handleHalfW, handleHalfH);
            if (handleZone != HitZone.NONE) {
                return new RayHit(this, t, u, v, handleZone);
            }
        }

        if (isMinimized || minimizeProgress > 0.05f) {
            return null;
        }

        if (Math.abs(localX) > halfW || Math.abs(localY) > halfH) {
            double margin = getHandleGap() + getHandleThickness() + 0.16 * getScaleFactor();
            if (t <= HANDLE_POPUP_DISTANCE
                && Math.abs(localX) <= handleHalfW + margin
                && Math.abs(localY) <= handleHalfH + margin
                && isNearAnyHandle(localX, localY, handleHalfW, handleHalfH)) {
                return new RayHit(this, t, u, v, HitZone.FRAME_MARGIN);
            }
            return null;
        }

        if (SpatialCallManager.isScreenInCall(this.id)) {
            if (v >= SpatialCallManager.CTRL_BAR_V_MIN && v <= SpatialCallManager.CTRL_BAR_V_MAX) {
                if (u >= SpatialCallManager.CAM_BTN_U_MIN && u <= SpatialCallManager.CAM_BTN_U_MAX) {
                    return new RayHit(this, t, u, v, HitZone.CALL_CAM_BTN);
                }
                if (u >= SpatialCallManager.MIC_BTN_U_MIN && u <= SpatialCallManager.MIC_BTN_U_MAX) {
                    return new RayHit(this, t, u, v, HitZone.CALL_MIC_BTN);
                }
                if (u >= SpatialCallManager.END_BTN_U_MIN && u <= SpatialCallManager.END_BTN_U_MAX) {
                    return new RayHit(this, t, u, v, HitZone.CALL_END_BTN);
                }
            }
            return new RayHit(this, t, u, v, HitZone.CALL_OVERLAY);
        }

        return new RayHit(this, t, u, v, HitZone.WEB);
    }

    public void updateAnimations(RayHit hitOnThisScreen, HitZone activeOrHoveredZone, boolean keyboardFocused) {
        long now = System.nanoTime();
        float dt = lastAnimUpdateNanos == 0L ? 0.016f : (now - lastAnimUpdateNanos) * 1.0e-9f;
        lastAnimUpdateNanos = now;
        dt = Math.clamp(dt, 0.0005f, 0.08f);

        float lifeTarget = isClosing ? 0.0f : 1.0f;
        float lifeSpeed = isClosing ? 4.8f : 3.6f;
        screenLifeProgress = approach(screenLifeProgress, lifeTarget, dt * lifeSpeed);

        if (pendingDebouncedUrl != null && System.currentTimeMillis() >= pendingDebounceDeadlineMs) {
            flushPendingDebouncedUrl();
        }

        if (currentRotAxis != RotAxis.NONE
            && System.currentTimeMillis() - lastRotationActivityMs >= ROTATION_IDLE_TIMEOUT_MS) {
            currentRotAxis = RotAxis.NONE;
            axisDeltaDeg = 0.0f;
            com.example.spatialweb.network.SpatialClientNetworking.sendUpdateTransform(this);
        }

        boolean canShowHandles = !isClosing && screenLifeProgress > 0.65f;
        boolean nearBar = false;
        boolean nearMinBar = isMinimized;
        boolean[] nearCorner = nearCornerScratch;
        java.util.Arrays.fill(nearCorner, false);

        if (canShowHandles) {
            if (!isMinimized) {
                if (isDraggingMove || currentRotAxis != RotAxis.NONE || activeOrHoveredZone == HitZone.TOP_BAR || activeOrHoveredZone == HitZone.FOLLOW_BUTTON || activeOrHoveredZone == HitZone.LOCK_BUTTON) {
                    nearBar = true;
                }
                if (activeResizeCorner != HitZone.NONE) {
                    int idx = cornerIndex(activeResizeCorner);
                    if (idx >= 0) nearCorner[idx] = true;
                }
            }
            if (activeOrHoveredZone == HitZone.MINIMIZE_BAR) {
                nearMinBar = true;
            }
            if (hitOnThisScreen != null && hitOnThisScreen.distance() <= HANDLE_POPUP_DISTANCE) {
                double borderOff = (borderEnabled && borderOpacity > 0.002f) ? borderThickness : 0.0;
                double halfW = width * 0.5 + borderOff;
                double halfH = height * 0.5 + borderOff;
                double localX = (hitOnThisScreen.u() - 0.5f) * width;
                double localY = (0.5f - hitOnThisScreen.v()) * height;

                if (!isMinimized) {
                    if (isNearTopBar(localX, localY, halfW, halfH)) {
                        nearBar = true;
                    }
                    if (isNearCorner(localX, localY, halfW, halfH, -1, 1)) nearCorner[0] = true;
                    if (isNearCorner(localX, localY, halfW, halfH, 1, 1)) nearCorner[1] = true;
                    if (isNearCorner(localX, localY, halfW, halfH, -1, -1)) nearCorner[2] = true;
                    if (isNearCorner(localX, localY, halfW, halfH, 1, -1)) nearCorner[3] = true;
                }
                if (isNearMinimizeBar(localX, localY, halfW, halfH)) {
                    nearMinBar = true;
                }
            }
        }

        topBarPopupProgress = approach(
            topBarPopupProgress,
            nearBar ? 1.0f : 0.0f,
            dt * (nearBar ? 4.8f : 5.5f)
        );
        for (int i = 0; i < 4; i++) {
            cornerPopupProgress[i] = approach(
                cornerPopupProgress[i],
                nearCorner[i] ? 1.0f : 0.0f,
                dt * (nearCorner[i] ? 4.8f : 5.5f)
            );
        }

        minimizeProgress = approach(
            minimizeProgress,
            isMinimized ? 1.0f : 0.0f,
            dt * 5.0f
        );

        minimizeBarPopupProgress = approach(
            minimizeBarPopupProgress,
            (nearMinBar || isMinimized || minimizeProgress > 0.01f) ? 1.0f : 0.0f,
            dt * (nearMinBar || isMinimized ? 5.5f : 4.5f)
        );

        float glowTarget = (!isClosing && keyboardFocused && !isMinimized) ? 1.0f : 0.0f;
        focusGlowProgress = approach(focusGlowProgress, glowTarget, dt * 6.5f);

        float hoverSpeed = 8.5f;
        topBarHoverProgress = approach(
            topBarHoverProgress,
            activeOrHoveredZone == HitZone.TOP_BAR ? 1.0f : 0.0f,
            dt * hoverSpeed
        );
        followButtonHoverProgress = approach(
            followButtonHoverProgress,
            activeOrHoveredZone == HitZone.FOLLOW_BUTTON ? 1.0f : 0.0f,
            dt * hoverSpeed
        );
        lockButtonHoverProgress = approach(
            lockButtonHoverProgress,
            activeOrHoveredZone == HitZone.LOCK_BUTTON ? 1.0f : 0.0f,
            dt * hoverSpeed
        );
        minimizeBarHoverProgress = approach(
            minimizeBarHoverProgress,
            activeOrHoveredZone == HitZone.MINIMIZE_BAR ? 1.0f : 0.0f,
            dt * hoverSpeed
        );
        callCamHoverProgress = approach(
            callCamHoverProgress,
            activeOrHoveredZone == HitZone.CALL_CAM_BTN ? 1.0f : 0.0f,
            dt * hoverSpeed
        );
        callMicHoverProgress = approach(
            callMicHoverProgress,
            activeOrHoveredZone == HitZone.CALL_MIC_BTN ? 1.0f : 0.0f,
            dt * hoverSpeed
        );
        callEndHoverProgress = approach(
            callEndHoverProgress,
            activeOrHoveredZone == HitZone.CALL_END_BTN ? 1.0f : 0.0f,
            dt * hoverSpeed
        );
        callReqAcceptHoverProgress = approach(
            callReqAcceptHoverProgress,
            activeOrHoveredZone == HitZone.CALL_REQ_ACCEPT_BTN ? 1.0f : 0.0f,
            dt * hoverSpeed
        );
        callReqDeclineHoverProgress = approach(
            callReqDeclineHoverProgress,
            activeOrHoveredZone == HitZone.CALL_REQ_DECLINE_BTN ? 1.0f : 0.0f,
            dt * hoverSpeed
        );
        callReqCancelHoverProgress = approach(
            callReqCancelHoverProgress,
            activeOrHoveredZone == HitZone.CALL_REQ_CANCEL_BTN ? 1.0f : 0.0f,
            dt * hoverSpeed
        );
        cornerHoverProgress[0] = approach(
            cornerHoverProgress[0],
            activeOrHoveredZone == HitZone.CORNER_TL ? 1.0f : 0.0f,
            dt * hoverSpeed
        );
        cornerHoverProgress[1] = approach(
            cornerHoverProgress[1],
            activeOrHoveredZone == HitZone.CORNER_TR ? 1.0f : 0.0f,
            dt * hoverSpeed
        );
        cornerHoverProgress[2] = approach(
            cornerHoverProgress[2],
            activeOrHoveredZone == HitZone.CORNER_BL ? 1.0f : 0.0f,
            dt * hoverSpeed
        );
        cornerHoverProgress[3] = approach(
            cornerHoverProgress[3],
            activeOrHoveredZone == HitZone.CORNER_BR ? 1.0f : 0.0f,
            dt * hoverSpeed
        );
    }

    private static int cornerIndex(HitZone zone) {
        return switch (zone) {
            case CORNER_TL -> 0;
            case CORNER_TR -> 1;
            case CORNER_BL -> 2;
            case CORNER_BR -> 3;
            default -> -1;
        };
    }

    private boolean isNearTopBar(double localX, double localY, double halfW, double halfH) {
        float sf = getScaleFactor();
        double horizReach = getTopBarHalfWidth() + getFollowButtonGap() + getFollowButtonSize() + 0.12 * sf;
        double minY = halfH - 0.20 * sf;
        double maxY = halfH + getHandleGap() + getHandleThickness() + 0.14 * sf;
        return Math.abs(localX) <= horizReach && localY >= minY && localY <= maxY;
    }

    private boolean isNearMinimizeBar(double localX, double localY, double halfW, double halfH) {
        float sf = getScaleFactor();
        double horizReach = getBottomBarHalfWidth() + 0.12 * sf;
        double bottomBarCenterY = -halfH - getHandleGap() - getHandleThickness() * 0.5;
        double minY = bottomBarCenterY - getHandleThickness() * 0.5 - 0.12 * sf;
        double maxY = -halfH + 0.18 * sf;
        return Math.abs(localX) <= horizReach && localY >= minY && localY <= maxY;
    }

    private boolean isNearCorner(double localX, double localY, double halfW, double halfH, int signX, int signY) {
        float sf = getScaleFactor();
        double armL = getCornerArmLength();
        double cx = localX * signX;
        double cy = localY * signY;
        double minX = halfW - armL - 0.12 * sf;
        double maxX = halfW + getHandleGap() + getHandleThickness() + 0.12 * sf;
        double minY = halfH - armL - 0.12 * sf;
        double maxY = halfH + getHandleGap() + getHandleThickness() + 0.12 * sf;
        return cx >= minX && cx <= maxX && cy >= minY && cy <= maxY;
    }

    private boolean isNearAnyHandle(double localX, double localY, double halfW, double halfH) {
        if (isNearTopBar(localX, localY, halfW, halfH)) return true;
        if (isNearMinimizeBar(localX, localY, halfW, halfH)) return true;
        return isNearCorner(localX, localY, halfW, halfH, -1, 1)
            || isNearCorner(localX, localY, halfW, halfH, 1, 1)
            || isNearCorner(localX, localY, halfW, halfH, -1, -1)
            || isNearCorner(localX, localY, halfW, halfH, 1, -1);
    }

    private static float approach(float current, float target, float maxDelta) {
        if (current < target) {
            return Math.min(target, current + maxDelta);
        }
        if (current > target) {
            return Math.max(target, current - maxDelta);
        }
        return target;
    }

    private HitZone classifyHandleZone(double localX, double localY, double halfW, double halfH) {
        float sf = getScaleFactor();
        double pad = 0.035 * sf;
        float thick = getHandleThickness();
        float gap = getHandleGap();
        float topHalfW = getTopBarHalfWidth();
        float bottomHalfW = getBottomBarHalfWidth();
        float armL = getCornerArmLength();

        // Bottom minimize bar
        double bottomBarCenterY = -halfH - gap - thick * 0.5;
        if (Math.abs(localX) <= bottomHalfW + pad
            && Math.abs(localY - bottomBarCenterY) <= thick * 0.5 + pad) {
            return HitZone.MINIMIZE_BAR;
        }

        if (isMinimized) {
            return HitZone.NONE;
        }

        double topBarCenterY = halfH + gap + thick * 0.5;

        // Follow Mode Button (placed just on the right side of the top move bar)
        double followBtnCenterX = getFollowButtonCenterX();
        double followBtnHalfSize = getFollowButtonSize() * 0.5;
        if (localX > topHalfW + 0.002
            && Math.abs(localX - followBtnCenterX) <= followBtnHalfSize + pad
            && Math.abs(localY - topBarCenterY) <= followBtnHalfSize + pad) {
            return HitZone.FOLLOW_BUTTON;
        }

        // Lock Button (placed symmetrically on the left side of the top move bar)
        double lockBtnCenterX = getLockButtonCenterX();
        if (localX < -topHalfW - 0.002
            && Math.abs(localX - lockBtnCenterX) <= followBtnHalfSize + pad
            && Math.abs(localY - topBarCenterY) <= followBtnHalfSize + pad) {
            return HitZone.LOCK_BUTTON;
        }

        // Top move bar
        if (Math.abs(localX) <= topHalfW + pad
            && Math.abs(localY - topBarCenterY) <= thick * 0.5 + pad) {
            return HitZone.TOP_BAR;
        }

        double absX = Math.abs(localX);
        double absY = Math.abs(localY);
        double outerX = halfW + gap + thick;
        double outerY = halfH + gap + thick;
        double innerCornerX = halfW + gap;
        double innerCornerY = halfH + gap;
        double armMinX = outerX - armL;
        double armMinY = outerY - armL;

        boolean onHorizontalLeg = absX >= armMinX - pad && absX <= outerX + pad
            && absY >= innerCornerY - pad && absY <= outerY + pad;
        boolean onVerticalLeg = absY >= armMinY - pad && absY <= outerY + pad
            && absX >= innerCornerX - pad && absX <= outerX + pad;

        if (onHorizontalLeg || onVerticalLeg) {
            if (localX < 0 && localY > 0) return HitZone.CORNER_TL;
            if (localX > 0 && localY > 0) return HitZone.CORNER_TR;
            if (localX < 0) return HitZone.CORNER_BL;
            return HitZone.CORNER_BR;
        }

        return HitZone.NONE;
    }

    public void cycleRotationAxis() {
        boolean wasFollowing = this.isFollowingPlayer;
        this.isFollowingPlayer = false;
        this.isFollowingFacing = false;
        this.followOffset = null;
        this.followFacingLocalOffset = null;
        this.lastFollowTargetPos = null;
        this.lastFollowEyePos = null;
        if (wasFollowing) {
            restoreAfterFollowStop();
        }
        currentRotAxis = switch (currentRotAxis) {
            case NONE -> RotAxis.X;
            case X -> RotAxis.Y;
            case Y -> RotAxis.Z;
            case Z -> RotAxis.NONE;
        };
        axisDeltaDeg = 0.0f;
        if (currentRotAxis != RotAxis.NONE) {
            axisBaselineDeg = getActiveAxisAngle();
            lastRotationActivityMs = System.currentTimeMillis();
        } else {
            com.example.spatialweb.network.SpatialClientNetworking.sendUpdateTransform(this);
        }
    }

    public float getActiveAxisAngle() {
        return switch (currentRotAxis) {
            case X -> pitchDeg;
            case Y -> yawDeg;
            case Z -> rollDeg;
            case NONE -> 0.0f;
        };
    }

    public void rotateOnActiveAxis(float degrees) {
        float gridStep = Math.clamp(rotationStepDegrees, 0.1f, 180.0f);
        float step = Math.signum(degrees) * gridStep;
        if (step == 0.0f) return;
        lastRotationActivityMs = System.currentTimeMillis();
        switch (currentRotAxis) {
            case X -> {
                float prev = pitchDeg;
                pitchDeg = Math.clamp(snapToStep(pitchDeg + step, gridStep), -80.0f, 80.0f);
                axisDeltaDeg += (pitchDeg - prev);
            }
            case Y -> {
                float nextUnwrapped = snapToStep(yawDeg + step, gridStep);
                float actualStep = nextUnwrapped - yawDeg;
                yawDeg = wrapDegrees(nextUnwrapped);
                axisDeltaDeg += actualStep;
            }
            case Z -> {
                float nextUnwrapped = snapToStep(rollDeg + step, gridStep);
                float actualStep = nextUnwrapped - rollDeg;
                rollDeg = wrapDegrees(nextUnwrapped);
                axisDeltaDeg += actualStep;
            }
            default -> {}
        }
        updateRotationFromAngles();
        com.example.spatialweb.network.SpatialClientNetworking.sendUpdateTransform(this);
    }

    public void updateRotationFromAngles() {
        this.rotation.identity()
            .rotateY((float) Math.toRadians(yawDeg))
            .rotateX((float) Math.toRadians(pitchDeg))
            .rotateZ((float) Math.toRadians(rollDeg));
        this.rotation.transform(1.0f, 0.0f, 0.0f, this.rightVec);
        this.rotation.transform(0.0f, 1.0f, 0.0f, this.upVec);
        this.rotation.transform(0.0f, 0.0f, 1.0f, this.normalVec);
    }

    public static float snapToGrid(float degrees) {
        return snapToStep(degrees, ROTATION_GRID_DEGREES);
    }

    public static float snapToStep(float degrees, float step) {
        float safeStep = Math.max(0.1f, step);
        return Math.round(degrees / safeStep) * safeStep;
    }

    public void resetRotation() {
        this.yawDeg = 0.0f;
        this.pitchDeg = 0.0f;
        this.rollDeg = 0.0f;
        this.axisDeltaDeg = 0.0f;
        this.preFollowYawDeg = 0.0f;
        this.preFollowPitchDeg = 0.0f;
        this.preFollowRollDeg = 0.0f;
        updateRotationFromAngles();
        if (this.isFollowingFacing) {
            this.lastFollowTargetPos = null;
        this.lastFollowEyePos = null;
        refreshFollowAnchorFromPlayer();
        }
        SpatialSessionManager.markDirty();
        com.example.spatialweb.network.SpatialClientNetworking.sendUpdateTransform(this);
    }

    private void restoreAfterFollowStop() {
        if (this.hasPreFollowRotation) {
            this.yawDeg = this.preFollowYawDeg;
            this.pitchDeg = this.preFollowPitchDeg;
            this.rollDeg = this.preFollowRollDeg;
            this.hasPreFollowRotation = false;
            updateRotationFromAngles();
        }
        if (this.gridSnapEnabled) {
            snapPositionToGrid();
        }
    }

    public void snapPositionToGrid() {
        if (!gridSnapEnabled) return;
        this.position = snapVec3ToBlockGrid(this.position, this.gridSubdivisions);
    }

    public static Vec3 snapVec3ToBlockGrid(Vec3 pos, float subdivisionsPerBlock) {
        double subdiv = Math.clamp(subdivisionsPerBlock, 0.1, 64.0);
        return new Vec3(
            Math.round(pos.x * subdiv) / subdiv,
            Math.round(pos.y * subdiv) / subdiv,
            Math.round(pos.z * subdiv) / subdiv
        );
    }

    private static float wrapDegrees(float degrees) {
        float wrapped = degrees % 360.0f;
        if (wrapped >= 180.0f) wrapped -= 360.0f;
        if (wrapped < -180.0f) wrapped += 360.0f;
        return wrapped;
    }

    public void updateDragAndResize(Vec3 rayOrigin, Vec3 rayDir) {
        if (isDraggingMove) {
            Vec3 hit = rayOrigin.add(rayDir.scale(dragDistance));
            Vec3 rawPos = hit.add(moveGrabOffset == null ? Vec3.ZERO : moveGrabOffset);
            this.position = gridSnapEnabled ? snapVec3ToBlockGrid(rawPos, gridSubdivisions) : rawPos;
            this.lastFollowTargetPos = null;
        this.lastFollowEyePos = null;
        refreshFollowAnchorFromPlayer();
        } else if (activeResizeCorner != HitZone.NONE && resizeAnchor != null) {
            Vector3f n = normalVec;
            double denom = rayDir.x * n.x + rayDir.y * n.y + rayDir.z * n.z;
            if (Math.abs(denom) > 0.02) {
                // Intersect ray with the screen plane passing through the fixed anchor
                double dx = resizeAnchor.x - rayOrigin.x;
                double dy = resizeAnchor.y - rayOrigin.y;
                double dz = resizeAnchor.z - rayOrigin.z;
                double t = (dx * n.x + dy * n.y + dz * n.z) / denom;
                if (t > 0.2 && t < 35.0) {
                    Vec3 rawHit = rayOrigin.add(rayDir.scale(t));
                    Vec3 cornerHit = rawHit.add(resizeGrabOffset != null ? resizeGrabOffset : Vec3.ZERO);

                    int signX = (activeResizeCorner == HitZone.CORNER_TR || activeResizeCorner == HitZone.CORNER_BR) ? 1 : -1;
                    int signY = (activeResizeCorner == HitZone.CORNER_TL || activeResizeCorner == HitZone.CORNER_TR) ? 1 : -1;

                    Vector3f r = rightVec;
                    Vector3f u = upVec;

                    Vec3 d = cornerHit.subtract(resizeAnchor);
                    double projX = (d.x * r.x + d.y * r.y + d.z * r.z) * signX;
                    double projY = (d.x * u.x + d.y * u.y + d.z * u.z) * signY;

                    float targetW = (float) Math.clamp(projX, 0.5, 12.0);
                    float targetH = (float) Math.clamp(projY, 0.35, 8.5);

                    if (gridSnapEnabled) {
                        float grid = Math.max(0.1f, 1.0f / gridSubdivisions);
                        targetW = snapToStep(targetW, grid);
                        targetH = snapToStep(targetH, grid);
                    }

                    this.width = targetW;
                    this.height = targetH;

                    // Center is derived strictly from fixed anchor, ensuring zero drift
                    this.position = resizeAnchor.add(
                        r.x * (signX * targetW * 0.5) + u.x * (signY * targetH * 0.5),
                        r.y * (signX * targetW * 0.5) + u.y * (signY * targetH * 0.5),
                        r.z * (signX * targetW * 0.5) + u.z * (signY * targetH * 0.5)
                    );

                    this.lastFollowTargetPos = null;
        this.lastFollowEyePos = null;
        refreshFollowAnchorFromPlayer();

                    syncBrowserSizeThrottled(false);
                }
            }
        }
    }

    private static int clampEven(int value, int min, int max) {
        int clamped = Math.clamp(value, min, max);
        if ((clamped & 1) != 0 && clamped < max) {
            clamped++;
        }
        return clamped;
    }

    private static int snapTo16(int value, int min, int max) {
        int snapped = ((value + 8) / 16) * 16;
        return clampEven(snapped, min, max);
    }

    private static int computeSafeMinHeight(BrowserResolutionMode tier, int step) {
        BrowserResolutionMode safeTier = (tier != null && tier != BrowserResolutionMode.CUSTOM) ? tier : BrowserResolutionMode.MEDIUM;
        if (step <= 0) {
            return switch (safeTier) {
                case HIGH -> 720;
                case MEDIUM -> 640;
                default -> 480;
            };
        }
        if (step == 1) {
            return switch (safeTier) {
                case HIGH -> 720;
                case MEDIUM -> 624;
                default -> 432;
            };
        }
        return MIN_BROWSER_HEIGHT;
    }

    private long computeAspectBoundDimensions(int desiredH, int minH, int maxW, int maxH, boolean snap16) {
        int h = Math.clamp(desiredH, minH, maxH);
        float aspect = this.width / Math.max(0.1f, this.height);
        int rawW = Math.round(h * aspect);
        int w = snap16 ? snapTo16(rawW, MIN_BROWSER_WIDTH, maxW) : clampEven(rawW, MIN_BROWSER_WIDTH, maxW);
        if (rawW > maxW) {
            int scaledH = Math.round(maxW / Math.max(0.1f, aspect));
            h = snap16 ? snapTo16(scaledH, MIN_BROWSER_HEIGHT, maxH) : clampEven(scaledH, MIN_BROWSER_HEIGHT, maxH);
        }
        return (((long) w) << 32) | (h & 0xFFFFFFFFL);
    }

    public int computeSizeAwareBaseHeight(BrowserResolutionMode tier) {
        BrowserResolutionMode safeTier = (tier != null && tier != BrowserResolutionMode.CUSTOM) ? tier : BrowserResolutionMode.MEDIUM;
        double diag = Math.hypot(Math.max(0.35, this.width), Math.max(0.35, this.height));
        double sizeFactor = Math.clamp(Math.pow(diag / DEFAULT_SCREEN_DIAGONAL, 0.55), 0.50, 1.55);
        int scaled = (int) Math.round(safeTier.targetHeight * sizeFactor);
        int minSafeH = computeSafeMinHeight(safeTier, 0);
        return snapTo16(Math.max(scaled, minSafeH), minSafeH, AUTO_MAX_HEIGHT);
    }

    private long computeTargetDimensionsPacked() {
        if (this.browserResMode == BrowserResolutionMode.CUSTOM) {
            int cw = Math.clamp(this.customBrowserWidth, MIN_BROWSER_WIDTH, MAX_BROWSER_WIDTH);
            int ch = Math.clamp(this.customBrowserHeight, MIN_BROWSER_HEIGHT, MAX_BROWSER_HEIGHT);
            return (((long) cw) << 32) | (ch & 0xFFFFFFFFL);
        }
        BrowserResolutionMode safeMode = this.browserResMode != null ? this.browserResMode : BrowserResolutionMode.MEDIUM;
        boolean auto = this.autoResolutionEnabled;
        int desiredH = auto ? computeSizeAwareBaseHeight(safeMode) : safeMode.targetHeight;
        int minH = auto ? computeSafeMinHeight(safeMode, 0) : MIN_BROWSER_HEIGHT;
        int maxW = auto ? AUTO_MAX_WIDTH : MAX_BROWSER_WIDTH;
        int maxH = auto ? AUTO_MAX_HEIGHT : MAX_BROWSER_HEIGHT;
        return computeAspectBoundDimensions(desiredH, minH, maxW, maxH, auto);
    }

    public int computeTargetBrowserWidth() {
        return (int) (computeTargetDimensionsPacked() >>> 32);
    }

    public int computeTargetBrowserHeight() {
        return (int) computeTargetDimensionsPacked();
    }

    public int getAutoTierHeight(BrowserResolutionMode tier, int step) {
        int baseH = computeSizeAwareBaseHeight(tier);
        int clampedStep = Math.clamp(step, 0, 2);
        double distFactor = switch (clampedStep) {
            case 0 -> 1.0;
            case 1 -> 0.85;
            default -> 0.60;
        };
        int minSafeH = computeSafeMinHeight(tier, clampedStep);
        return snapTo16(Math.max(minSafeH, (int) Math.round(baseH * distFactor)), minSafeH, AUTO_MAX_HEIGHT);
    }

    public void setBrowserResolutionPreset(BrowserResolutionMode mode) {
        BrowserResolutionMode nextMode = (mode != null ? mode : BrowserResolutionMode.MEDIUM);
        if (nextMode == BrowserResolutionMode.CUSTOM) {
            nextMode = BrowserResolutionMode.MEDIUM;
        }
        this.browserResMode = nextMode;
        this.customBrowserWidth = computeTargetBrowserWidth();
        this.customBrowserHeight = computeTargetBrowserHeight();
        this.currentAutoTier = -1;
        this.lastAutoResizeMs = 0L;
        this.lastAdaptiveCheckMs = 0L;
        syncBrowserSizeThrottled(true);
        SpatialManager.setLocalScreenResolution(this.id, this.browserResMode, this.customBrowserWidth, this.customBrowserHeight, this.autoResolutionEnabled);
        SpatialSessionManager.markDirty();
    }

    public void setAutoResolutionEnabled(boolean enabled) {
        this.autoResolutionEnabled = enabled;
        if (enabled && this.browserResMode == BrowserResolutionMode.CUSTOM) {
            this.browserResMode = BrowserResolutionMode.MEDIUM;
        }
        this.currentAutoTier = -1;
        this.lastAutoResizeMs = 0L;
        this.lastAdaptiveCheckMs = 0L;
        syncBrowserSizeThrottled(true);
        SpatialManager.setLocalScreenResolution(this.id, this.browserResMode, this.customBrowserWidth, this.customBrowserHeight, this.autoResolutionEnabled);
        SpatialSessionManager.markDirty();
    }

    public void setCustomBrowserResolution(int targetW, int targetH) {
        this.autoResolutionEnabled = false;
        this.browserResMode = BrowserResolutionMode.CUSTOM;
        this.customBrowserWidth = Math.clamp(targetW, MIN_BROWSER_WIDTH, MAX_BROWSER_WIDTH);
        this.customBrowserHeight = Math.clamp(targetH, MIN_BROWSER_HEIGHT, MAX_BROWSER_HEIGHT);
        this.currentAutoTier = -1;
        syncBrowserSizeThrottled(true);
        SpatialManager.setLocalScreenResolution(this.id, this.browserResMode, this.customBrowserWidth, this.customBrowserHeight, false);
        SpatialSessionManager.markDirty();
    }

    private void applyBrowserDimensions(int pxW, int pxH, long now) {
        if (this.browser == null) return;
        int oldW = this.lastBrowserWidth;
        int oldH = this.lastBrowserHeight;
        this.lastBrowserWidth = pxW;
        this.lastBrowserHeight = pxH;
        this.lastBrowserResizeAtMs = now;
        this.browser.resize(pxW, pxH);
        if (this.lockedCursorX >= 0.0 && oldW > 0) {
            this.lockedCursorX = Math.clamp(this.lockedCursorX * (pxW / (double) oldW), 0.0, Math.max(0, pxW - 1));
        }
        if (this.lockedCursorY >= 0.0 && oldH > 0) {
            this.lockedCursorY = Math.clamp(this.lockedCursorY * (pxH / (double) oldH), 0.0, Math.max(0, pxH - 1));
        }
        this.lastMouseX = Integer.MIN_VALUE;
        this.lastMouseY = Integer.MIN_VALUE;
    }

    public void syncBrowserSizeThrottled(boolean force) {
        if (this.browser == null) return;
        int pxW = computeTargetBrowserWidth();
        int pxH = computeTargetBrowserHeight();
        if (pxW == lastBrowserWidth && pxH == lastBrowserHeight) return;

        long now = System.currentTimeMillis();
        if (!force) {
            int diffW = Math.abs(pxW - lastBrowserWidth);
            int diffH = Math.abs(pxH - lastBrowserHeight);
            if (now - lastBrowserResizeAtMs < 200L || (diffW < 24 && diffH < 24)) {
                return;
            }
        }
        applyBrowserDimensions(pxW, pxH, now);
    }

    public void updateAdaptivePerformance(
        Vec3 eyePos,
        Vec3 lookVec,
        String currentDim,
        double maxRenderDist,
        boolean isHovered,
        boolean isFocused,
        double emaFrameMs,
        int activeScreenCount,
        boolean windowActive,
        boolean windowIconified
    ) {
        boolean sameDim = currentDim == null || this.dimension == null || currentDim.equals(this.dimension);
        double dist = Math.sqrt(this.position.distanceToSqr(eyePos));
        boolean inCall = SpatialCallManager.isScreenInCall(this.id);
        boolean hidden = !sameDim || this.isMinimized || inCall || dist > maxRenderDist + 4.0;
        this.paintSkipActive = this.isClosing || hidden || (windowIconified && !this.isStreamBroadcasting);

        long now = System.currentTimeMillis();
        boolean windowFocusChanged = windowActive != this.lastWindowActive;
        if (windowFocusChanged) {
            this.lastWindowActive = windowActive;
        }
        if (!windowFocusChanged && (now - this.lastAdaptiveCheckMs < 150L)) {
            return;
        }
        this.lastAdaptiveCheckMs = now;

        if (this.browser == null && this.browserInitDeferred && !this.isClosing && !this.isStreamViewer && sameDim && !this.isMinimized && dist <= maxRenderDist + 8.0) {
            this.browserInitDeferred = false;
            initBrowser(false);
            return;
        }
        if (this.browser == null || this.isClosing) {
            return;
        }

        boolean behindCam = false;
        if (!isHovered && !isFocused && dist > 3.5 && dist > 1e-4) {
            double invD = 1.0 / dist;
            double dot = ((this.position.x - eyePos.x) * lookVec.x
                + (this.position.y - eyePos.y) * lookVec.y
                + (this.position.z - eyePos.z) * lookVec.z) * invD;
            behindCam = dot < -0.25;
        }

        boolean recentlyClicked = (now - this.lastWebClickAtMs) < 3500L;
        int desiredFps;
        if (hidden || (windowIconified && !this.isStreamBroadcasting)) {
            desiredFps = 1;
        } else if (!windowActive && !this.isStreamBroadcasting) {
            desiredFps = 2;
        } else if (this.isPointerLocked || ((isFocused || recentlyClicked) && emaFrameMs < 22.0)) {
            desiredFps = 60;
        } else if (this.isStreamBroadcasting || isFocused || isHovered || (now - this.lastWebClickAtMs) < 6000L) {
            desiredFps = 30;
        } else if (behindCam || dist > 18.0) {
            desiredFps = 5;
        } else if (dist <= 8.0) {
            desiredFps = emaFrameMs > 24.0 ? 15 : 24;
        } else {
            desiredFps = 12;
        }
        if (desiredFps != this.lastAppliedBrowserFps) {
            this.lastAppliedBrowserFps = desiredFps;
            SpatialBrowserKeyBridge.setBrowserFrameRate(this.browser, desiredFps);
        }

        if (!this.autoResolutionEnabled
            || this.browserResMode == BrowserResolutionMode.CUSTOM
            || hidden
            || behindCam
            || !windowActive
            || windowIconified
            || this.isStreamViewer
            || this.isStreamBroadcasting
            || this.isPointerLocked
            || this.isDraggingMove
            || this.activeResizeCorner != HitZone.NONE) {
            return;
        }

        double diag = Math.hypot(Math.max(0.35, this.width), Math.max(0.35, this.height));
        double sizeScale = Math.clamp(diag / DEFAULT_SCREEN_DIAGONAL, 0.70, 2.50);
        int tier;
        if (isHovered || isFocused || dist <= (this.currentAutoTier > 0 ? 9.0 : 11.0) * sizeScale) {
            tier = 0;
        } else if (dist <= (this.currentAutoTier > 1 ? 17.0 : 19.5) * sizeScale) {
            tier = 1;
        } else {
            tier = 2;
        }
        if (emaFrameMs > 34.0) {
            tier = Math.min(2, tier + 1);
        } else if (!isHovered && !isFocused && activeScreenCount >= 8) {
            tier = Math.min(2, tier + 1);
        }

        int desiredH = getAutoTierHeight(this.browserResMode, tier);
        int minSafeH = computeSafeMinHeight(this.browserResMode, tier);
        long packed = computeAspectBoundDimensions(desiredH, minSafeH, AUTO_MAX_WIDTH, AUTO_MAX_HEIGHT, true);
        int targetW = (int) (packed >>> 32);
        int targetH = (int) packed;
        boolean upscaling = (targetW > this.lastBrowserWidth || targetH > this.lastBrowserHeight);
        long minCooldownMs = upscaling ? 200L : 900L;
        if ((targetW != this.lastBrowserWidth || targetH != this.lastBrowserHeight)
            && (this.currentAutoTier < 0 || (now - this.lastAutoResizeMs) >= minCooldownMs)) {
            this.currentAutoTier = tier;
            this.lastAutoResizeMs = now;
            applyBrowserDimensions(targetW, targetH, now);
        }
    }

    public void beginMove(Vec3 hitPoint) {
        isDraggingMove = true;
        moveGrabOffset = position.subtract(hitPoint);
        this.lastFollowTargetPos = null;
        this.lastFollowEyePos = null;
    }

    public void beginResize(HitZone corner, Vec3 hitPoint) {
        this.activeResizeCorner = corner;
        this.lastFollowTargetPos = null;
        this.lastFollowEyePos = null;
        int signX = (corner == HitZone.CORNER_TR || corner == HitZone.CORNER_BR) ? 1 : -1;
        int signY = (corner == HitZone.CORNER_TL || corner == HitZone.CORNER_TR) ? 1 : -1;

        Vector3f r = rightVec;
        Vector3f u = upVec;

        // Fixed opposite corner anchor
        this.resizeAnchor = this.position.add(
            r.x * (-signX * width * 0.5f) + u.x * (-signY * height * 0.5f),
            r.y * (-signX * width * 0.5f) + u.y * (-signY * height * 0.5f),
            r.z * (-signX * width * 0.5f) + u.z * (-signY * height * 0.5f)
        );

        // Corner being dragged
        Vec3 currentCornerPos = this.position.add(
            r.x * (signX * width * 0.5f) + u.x * (signY * height * 0.5f),
            r.y * (signX * width * 0.5f) + u.y * (signY * height * 0.5f),
            r.z * (signX * width * 0.5f) + u.z * (signY * height * 0.5f)
        );

        if (hitPoint != null) {
            this.resizeGrabOffset = currentCornerPos.subtract(hitPoint);
        } else {
            this.resizeGrabOffset = Vec3.ZERO;
        }

        this.resizeInitialWidth = this.width;
        this.resizeInitialHeight = this.height;
    }

    public void beginResize(HitZone corner) {
        beginResize(corner, null);
    }

    public void endManipulation() {
        boolean wasResizing = activeResizeCorner != HitZone.NONE;
        activeResizeCorner = HitZone.NONE;
        isDraggingMove = false;
        resizeAnchor = null;
        resizeGrabOffset = null;
        moveGrabOffset = null;
        if (wasResizing) {
            this.lastAdaptiveCheckMs = 0L;
            syncBrowserSizeThrottled(true);
            this.currentAutoTier = 0;
            this.lastAutoResizeMs = System.currentTimeMillis();
        }
        this.lastFollowTargetPos = null;
        this.lastFollowEyePos = null;
        refreshFollowAnchorFromPlayer();
        SpatialSessionManager.markDirty();
        com.example.spatialweb.network.SpatialClientNetworking.sendThrottledUpdateTransform(this);
    }

    private static Quaternionf playerViewBasis(float yawDeg, float pitchDeg) {
        // Horizontal yaw only so Follow + Facing stays level and ignores looking up/down
        return new Quaternionf()
            .rotateY((float) Math.toRadians(-yawDeg));
    }

    private void captureFollowFacingAnchor(Vec3 eyePos, float playerYaw, float playerPitch) {
        Quaternionf playerBasis = playerViewBasis(playerYaw, playerPitch);
        Quaternionf invBasis = new Quaternionf(playerBasis).conjugate();
        Vec3 worldOffset = this.position.subtract(eyePos);
        Vector3f localOff = new Vector3f((float) worldOffset.x, (float) worldOffset.y, (float) worldOffset.z);
        invBasis.transform(localOff);
        this.followFacingLocalOffset = new Vec3(localOff.x, localOff.y, localOff.z);
        this.followFacingRelRot.set(invBasis).mul(this.rotation);
    }

    public void refreshFollowAnchorFromPlayer() {
        this.lastFollowTargetPos = null;
        this.lastFollowEyePos = null;
        if (!this.isFollowingPlayer) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        if (client.player != null) {
            float pt = client.getDeltaTracker().getGameTimeDeltaPartialTick(true);
            this.followOffset = this.position.subtract(client.player.getPosition(pt));
            if (this.isFollowingFacing) {
                captureFollowFacingAnchor(client.player.getEyePosition(pt), client.player.getViewYRot(pt), client.player.getViewXRot(pt));
            }
        }
    }

    public void toggleFollowMode() {
        this.isFollowingPlayer = !this.isFollowingPlayer;
        this.isFollowingFacing = false;
        this.followFacingLocalOffset = null;
        this.lastFollowTargetPos = null;
        this.lastFollowEyePos = null;
        if (this.isFollowingPlayer) {
            Minecraft client = Minecraft.getInstance();
            if (client.player != null) {
                float pt = client.getDeltaTracker().getGameTimeDeltaPartialTick(true);
                this.followOffset = this.position.subtract(client.player.getPosition(pt));
            }
        } else {
            this.followOffset = null;
            restoreAfterFollowStop();
        }
        SpatialSessionManager.markDirty();
        com.example.spatialweb.network.SpatialClientNetworking.sendThrottledUpdateTransform(this);
    }

    public void toggleFollowFacingMode() {
        this.lastFollowTargetPos = null;
        this.lastFollowEyePos = null;
        if (this.isFollowingPlayer && this.isFollowingFacing) {
            this.isFollowingPlayer = false;
            this.isFollowingFacing = false;
            this.followOffset = null;
            this.followFacingLocalOffset = null;
            restoreAfterFollowStop();
        } else {
            if (!this.isFollowingFacing) {
                this.preFollowYawDeg = this.yawDeg;
                this.preFollowPitchDeg = this.pitchDeg;
                this.preFollowRollDeg = this.rollDeg;
                this.hasPreFollowRotation = true;
            }
            this.isFollowingPlayer = true;
            this.isFollowingFacing = true;
            Minecraft client = Minecraft.getInstance();
            if (client.player != null) {
                float pt = client.getDeltaTracker().getGameTimeDeltaPartialTick(true);
                this.followOffset = this.position.subtract(client.player.getPosition(pt));
                captureFollowFacingAnchor(client.player.getEyePosition(pt), client.player.getViewYRot(pt), client.player.getViewXRot(pt));
            }
        }
        SpatialSessionManager.markDirty();
        com.example.spatialweb.network.SpatialClientNetworking.sendThrottledUpdateTransform(this);
    }

    public void updateFollow(Vec3 playerPos, float dt) {
        updateFollow(playerPos, playerPos.add(0.0, 1.62, 0.0), 0.0f, 0.0f, dt, true);
    }

    public void updateFollow(Vec3 playerPos, Vec3 eyePos, float playerYaw, float playerPitch, float dt) {
        updateFollow(playerPos, eyePos, playerYaw, playerPitch, dt, true);
    }

    public void updateFollow(Vec3 playerPos, Vec3 eyePos, float playerYaw, float playerPitch, float dt, boolean localPlayer) {
        if (!isFollowingPlayer || isClosing || isDraggingMove || activeResizeCorner != HitZone.NONE) {
            return;
        }

        if (isFollowingFacing) {
            if (followFacingLocalOffset == null) {
                captureFollowFacingAnchor(eyePos, playerYaw, playerPitch);
            }
            Quaternionf playerBasis = playerViewBasis(playerYaw, playerPitch);
            Vector3f rotatedOff = new Vector3f(
                (float) followFacingLocalOffset.x,
                (float) followFacingLocalOffset.y,
                (float) followFacingLocalOffset.z
            );
            playerBasis.transform(rotatedOff);
            Vec3 targetPos = eyePos.add(rotatedOff.x, rotatedOff.y, rotatedOff.z);
            Quaternionf targetRot = new Quaternionf(playerBasis).mul(followFacingRelRot);

            double distSq = this.position.distanceToSqr(targetPos);
            if (distSq > 256.0 || (localPlayer && this.lastFollowEyePos == null)) {
                this.position = targetPos;
                this.rotation.set(targetRot);
                this.lastFollowEyePos = eyePos;
            } else if (localPlayer) {
                // Feed-forward player translation 1:1 so fast flight/dashing has zero lag or tether jitter;
                // smoothly damp only the orbital/rotational offset
                Vec3 eyeDelta = eyePos.subtract(this.lastFollowEyePos);
                Vec3 carried = this.position.add(eyeDelta);
                double rotLerp = 1.0 - Math.exp(-20.0 * dt);
                this.position = carried.lerp(targetPos, rotLerp);
                this.rotation.nlerp(targetRot, (float) rotLerp);
                this.lastFollowEyePos = eyePos;
            } else {
                double lerp = 1.0 - Math.exp(-16.0 * dt);
                this.position = this.position.lerp(targetPos, lerp);
                this.rotation.nlerp(targetRot, (float) lerp);
            }

            this.rotation.transform(1.0f, 0.0f, 0.0f, this.rightVec);
            this.rotation.transform(0.0f, 1.0f, 0.0f, this.upVec);
            this.rotation.transform(0.0f, 0.0f, 1.0f, this.normalVec);
            Vector3f euler = this.rotation.getEulerAnglesYXZ(new Vector3f());
            this.pitchDeg = (float) Math.toDegrees(euler.x);
            this.yawDeg = (float) Math.toDegrees(euler.y);
            this.rollDeg = (float) Math.toDegrees(euler.z);
            this.followOffset = this.position.subtract(playerPos);
            return;
        }

        if (followOffset == null) {
            followOffset = this.position.subtract(playerPos);
        }

        Vec3 targetPos = playerPos.add(followOffset);
        double distSq = this.position.distanceToSqr(targetPos);

        // Immediate snap on large teleports / dimension travel or first frame
        if (distSq > 256.0 || (localPlayer && this.lastFollowTargetPos == null)) {
            this.position = targetPos;
            this.lastFollowTargetPos = targetPos;
            return;
        }

        if (localPlayer) {
            // Feed-forward player displacement 1:1 so high-speed movement has zero jitter
            Vec3 moveDelta = targetPos.subtract(this.lastFollowTargetPos);
            Vec3 carried = this.position.add(moveDelta);
            double settle = 1.0 - Math.exp(-18.0 * dt);
            this.position = carried.lerp(targetPos, settle);
            this.lastFollowTargetPos = targetPos;
        } else {
            this.position = this.position.lerp(targetPos, 1.0 - Math.exp(-16.0 * dt));
        }
        // Preserves player's custom orientation - does not follow camera look vector
    }

    public static float approachAngle(float current, float target, float maxDelta) {
        float diff = wrapDegrees(target - current);
        if (diff > maxDelta) {
            return current + maxDelta;
        }
        if (diff < -maxDelta) {
            return current - maxDelta;
        }
        return target;
    }

    public int toBrowserX(float u) {
        int bw = getBrowserWidth();
        return Math.clamp((int) (u * bw), 0, Math.max(0, bw - 1));
    }

    public int toBrowserY(float v) {
        int bh = getBrowserHeight();
        return Math.clamp((int) (v * bh), 0, Math.max(0, bh - 1));
    }

    public int getBrowserWidth() {
        return lastBrowserWidth > 0 ? lastBrowserWidth : computeTargetBrowserWidth();
    }

    public int getBrowserHeight() {
        return lastBrowserHeight > 0 ? lastBrowserHeight : computeTargetBrowserHeight();
    }

    public void close() {
        this.isClosing = true;
        if (SpatialCallManager.isScreenInCall(this.id)) {
            SpatialCallManager.leaveCall(this);
        }
        if (voiceMicMode != VoiceMicMode.OFF) {
            SpatialVoiceMicBridge.onScreenClosed(this);
        }
        if (voiceCamEnabled) {
            SpatialVoiceCamBridge.onScreenClosed(this);
        }
        if (isStreamBroadcasting) {
            SpatialStreamManager.stopBroadcasting(this);
        }
        if (isStreamViewer) {
            SpatialStreamManager.stopReceiving(this);
        }
        if (browser != null) {
            try { SpatialBrowserKeyBridge.executeJavaScript(browser, "window.onbeforeunload=null;", "spatialweb://close"); } catch (Throwable ignored) {}
            try { SpatialBrowserKeyBridge.loadUrl(browser, "about:blank"); } catch (Throwable ignored) {}
            try { browser.setFocus(false); } catch (Throwable ignored) {}
            try {
                java.lang.reflect.Method closeForce = browser.getClass().getMethod("close", boolean.class);
                closeForce.setAccessible(true);
                closeForce.invoke(browser, true);
            } catch (Throwable ignored) {
                try { browser.close(); } catch (Throwable ignored2) {}
            }
            browser = null;
        }
        if (streamTextureView != null) {
            try { streamTextureView.close(); } catch (Throwable ignored) {}
            streamTextureView = null;
        }
        if (streamTexture != null) {
            try { streamTexture.close(); } catch (Throwable ignored) {}
            streamTexture = null;
        }
    }
}
