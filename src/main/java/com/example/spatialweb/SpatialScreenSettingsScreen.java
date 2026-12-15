package com.example.spatialweb;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.awt.Color;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleFunction;

/**
 * Spatial-glass settings modal opened via Shift + Right-Click on a SpatialScreen.
 */
public class SpatialScreenSettingsScreen extends Screen {
    public enum ColorTarget {
        BORDER("Border Color"),
        HIGHLIGHT("Highlight Glow"),
        CHROME("Corner & Bar");

        public final String displayName;

        ColorTarget(String displayName) {
            this.displayName = displayName;
        }
    }

    public enum SettingsTab {
        WEB("Web & Stream"),
        APPEARANCE("Appearance"),
        CONTROLS("Controls & Audio"),
        MEET("Meet"),
        CALL("Screen Call");

        public final String displayName;

        SettingsTab(String displayName) {
            this.displayName = displayName;
        }
    }

    private enum ButtonStyle {
        DEFAULT,
        PRIMARY,
        SUCCESS,
        DANGER,
        AMBER,
        SUBTLE,
        SIDEBAR_ACTIVE,
        SIDEBAR_IDLE,
        SEGMENT_ACTIVE,
        SEGMENT_IDLE
    }

    private enum IconType {
        NONE,
        WEB,
        STYLE,
        CONTROLS,
        MEET,
        CALL,
        LOCK,
        UNLOCK,
        LIVE,
        STOP,
        BACK,
        FORWARD,
        RELOAD,
        RESET
    }

    private record InputWell(EditBox box, int x, int y, int w, int h, boolean editable, ColorTarget colorTarget) {}

    private static SettingsTab activeTab = SettingsTab.WEB;

    private static final int MAX_PANEL_WIDTH = 452;
    private static final int MAX_PANEL_HEIGHT = 258;
    private static final int SIDEBAR_WIDTH = 104;

    private static final float MIN_BORDER_THICK = 0.002f;
    private static final float MAX_BORDER_THICK = 0.065f;

    private static final float[] ROT_STEP_PRESETS = { 1.0f, 5.0f, 10.0f, 15.0f, 30.0f, 45.0f, 90.0f };
    private static final float[] GRID_SIZE_PRESETS = { 1.0f, 2.0f, 4.0f, 8.0f, 16.0f };

    private static final int[] COLOR_PRESETS = {
        0xFFFFFF, // Pure White
        0x38E2FF, // Ice Cyan
        0x4B8BFF, // Royal Blue
        0xA855F7, // Electric Violet
        0xFF4D94, // Neon Pink
        0xFF4D4D, // Crimson Red
        0xFF9233, // Sunset Orange
        0xFFD43B, // Warm Gold
        0x38E57D, // Mint Emerald
        0x1E2634  // Obsidian Slate
    };

    private static final String[] PRESET_NAMES = {
        "White", "Cyan", "Blue", "Violet", "Pink",
        "Red", "Orange", "Gold", "Mint", "Slate"
    };

    // Core glass palette
    private static final int COL_SHELL_TOP = 0xF00B111C;
    private static final int COL_SHELL_BOT = 0xF4080D16;
    private static final int COL_SIDEBAR_TOP = 0xEE070B12;
    private static final int COL_SIDEBAR_BOT = 0xF20A0F1A;
    private static final int COL_CARD_TOP = 0xC4111A29;
    private static final int COL_CARD_BOT = 0xC80D1522;
    private static final int COL_CARD_BORDER = 0x3264748B;
    private static final int COL_SHELL_BORDER = 0x3C94A3B8;
    private static final int COL_DIVIDER = 0x22FFFFFF;

    private static final int COL_TEXT_PRIMARY = 0xFFF8FAFC;
    private static final int COL_TEXT_BODY = 0xFFE2E8F0;
    private static final int COL_TEXT_KICKER = 0xFF7DD3FC;
    private static final int COL_TEXT_SECONDARY = 0xFF94A3B8;
    private static final int COL_TEXT_MUTED = 0xFF64748B;

    private static final int COL_ACCENT_CYAN = 0xFF38BDF8;
    private static final int COL_ACCENT_VIOLET = 0xFF818CF8;
    private static final int COL_EMERALD = 0xFF34D399;
    private static final int COL_AMBER = 0xFFFBBF24;
    private static final int COL_RED = 0xFFF87171;

    private final SpatialScreen targetScreen;
    private final List<InputWell> inputWells = new ArrayList<>();

    private EditBox urlBox;
    private EditBox resWidthBox;
    private EditBox resHeightBox;
    private EditBox rotStepBox;
    private EditBox gridSizeBox;
    private EditBox borderHexBox;
    private EditBox highlightHexBox;
    private EditBox chromeHexBox;

    private GlassButton resAutoBtn;
    private GlassButton resLowBtn;
    private GlassButton resMedBtn;
    private GlassButton resHighBtn;
    private GlassButton resApplyBtn;
    private String initialResWidthVal = "";
    private String initialResHeightVal = "";
    private GlassButton borderToggleBtn;
    private GlassButton gridSnapToggleBtn;
    private GlassButton rotStepPresetBtn;
    private GlassButton gridSizePresetBtn;
    private GlassButton borderPresetBtn;
    private GlassButton highlightPresetBtn;
    private GlassButton chromePresetBtn;
    private GlassButton targetBorderTabBtn;
    private GlassButton targetHighlightTabBtn;
    private GlassButton targetChromeTabBtn;

    private int panelX, panelY, panelW, panelH;
    private int mainX, mainW, bodyY;

    // Web tab resolution & broadcast card layout
    private int webCard1H, webCard2Y, webCard2H, webCard3Y, webCard3H;
    private int webResCustomRowY, webResSepX, webResPxX;

    // Appearance tab layout & color wheel state
    private int appearCardAY, appearCardBY, appearLeftW, appearPickerX, appearPickerW;
    private int colorRowX, colorRowW;
    private int borderRowY, highlightRowY, chromeRowY;
    private int borderSwatchX, highlightSwatchX, chromeSwatchX;
    private int pickerControlTopY;

    private ColorTarget activeColorTarget = ColorTarget.BORDER;
    private float wheelHue = 0.0f;
    private float wheelSaturation = 0.0f;
    private float wheelValue = 1.0f;
    private boolean draggingWheel = false;
    private boolean draggingValueBar = false;
    private boolean suppressHexResponder = false;
    private boolean suppressStepResponder = false;

    private int wheelCenterX, wheelCenterY;
    private int wheelRadius = 38;
    private int valueBarX, valueBarY;
    private static final int VALUE_BAR_W = 10;
    private long lastCustomizationSendMs = 0L;
    private long lastVoiceDeviceSendMs = 0L;
    private int callListScroll = 0;

    public void onCallDirectoryUpdated() {
        if (activeTab == SettingsTab.CALL) {
            this.clearWidgets();
            this.init();
        }
    }

    private boolean canShowCallTab() {
        return SpatialCallManager.isCallTabAvailable();
    }

    public SpatialScreenSettingsScreen(SpatialScreen targetScreen) {
        super(Component.literal("Spatial Screen Settings"));
        this.targetScreen = targetScreen;
        syncWheelFromTarget(this.activeColorTarget);
    }

    public boolean isAudioOnly() {
        return this.targetScreen != null && !this.targetScreen.canLocalPlayerModify();
    }

    @Override
    protected void init() {
        this.inputWells.clear();
        this.urlBox = null;
        this.resWidthBox = null;
        this.resHeightBox = null;
        this.resAutoBtn = null;
        this.resLowBtn = null;
        this.resMedBtn = null;
        this.resHighBtn = null;
        this.resApplyBtn = null;
        this.initialResWidthVal = "";
        this.initialResHeightVal = "";
        this.rotStepBox = null;
        this.gridSizeBox = null;
        this.borderHexBox = null;
        this.highlightHexBox = null;
        this.chromeHexBox = null;

        if (isAudioOnly()) {
            initAudioOnly();
        } else {
            initFullSettings();
        }
    }

    private void initAudioOnly() {
        this.panelW = 286;
        this.panelH = 166;
        this.panelX = Math.max(4, (this.width - this.panelW) / 2);
        this.panelY = Math.max(4, (this.height - this.panelH) / 2);

        int innerX = this.panelX + 12;
        int innerW = this.panelW - 24;

        this.addRenderableWidget(new GlassSlider(
            innerX,
            this.panelY + 74,
            innerW,
            22,
            "Volume",
            Math.clamp(this.targetScreen.screenVolume, 0.0f, 1.0f),
            v -> ((int) Math.round(v * 100.0)) + "%",
            v -> {
                targetScreen.screenVolume = (float) v;
                SpatialManager.setLocalScreenAudio(targetScreen.getId(), targetScreen.screenVolume, targetScreen.audioMaxDistance);
                targetScreen.forceSpatialAudioSync();
            }
        ));

        double initialDistNorm = Math.clamp((this.targetScreen.audioMaxDistance - 4.0f) / 44.0f, 0.0f, 1.0f);
        this.addRenderableWidget(new GlassSlider(
            innerX,
            this.panelY + 101,
            innerW,
            22,
            "Fade Distance",
            initialDistNorm,
            v -> ((int) Math.round(4.0 + v * 44.0)) + "m",
            v -> {
                targetScreen.audioMaxDistance = (float) (4.0 + v * 44.0);
                SpatialManager.setLocalScreenAudio(targetScreen.getId(), targetScreen.screenVolume, targetScreen.audioMaxDistance);
                targetScreen.forceSpatialAudioSync();
            }
        ));

        int btnY = this.panelY + 132;
        if (this.targetScreen.canLocalPlayerLock()) {
            int halfW = (innerW - 6) / 2;
            this.addRenderableWidget(new GlassButton(
                innerX, btnY, halfW, 22,
                Component.literal("Unlock"),
                ButtonStyle.AMBER,
                IconType.UNLOCK,
                false,
                () -> toggleScreenLock(false)
            ));
            this.addRenderableWidget(new GlassButton(
                innerX + halfW + 6, btnY, innerW - halfW - 6, 22,
                Component.literal("Done"),
                ButtonStyle.PRIMARY,
                IconType.NONE,
                false,
                this::onClose
            ));
        } else {
            int doneW = 110;
            this.addRenderableWidget(new GlassButton(
                innerX + (innerW - doneW) / 2, btnY, doneW, 22,
                Component.literal("Done"),
                ButtonStyle.PRIMARY,
                IconType.NONE,
                false,
                this::onClose
            ));
        }
    }

    private void initFullSettings() {
        this.panelW = Math.min(MAX_PANEL_WIDTH, Math.max(364, this.width - 16));
        this.panelH = Math.min(MAX_PANEL_HEIGHT, Math.max(232, this.height - 12));
        this.panelX = Math.max(4, (this.width - this.panelW) / 2);
        this.panelY = Math.max(4, (this.height - this.panelH) / 2);

        this.mainX = this.panelX + SIDEBAR_WIDTH + 10;
        this.mainW = this.panelW - SIDEBAR_WIDTH - 20;
        this.bodyY = this.panelY + 44;

        if (activeTab == SettingsTab.CALL && !canShowCallTab()) {
            activeTab = SettingsTab.WEB;
        }

        initSidebar();

        switch (activeTab) {
            case WEB -> initWebTab();
            case APPEARANCE -> initAppearanceTab();
            case CONTROLS -> initControlsTab();
            case MEET -> initMeetTab();
            case CALL -> initCallTab();
        }
    }

    private void initSidebar() {
        int navX = this.panelX + 8;
        int navW = SIDEBAR_WIDTH - 16;
        int navStartY = this.panelY + 42;
        int navGap = 3;
        boolean showCall = canShowCallTab();
        int btnH = showCall ? 20 : 22;

        int slot = 0;
        for (SettingsTab tab : SettingsTab.values()) {
            if (tab == SettingsTab.CALL && !showCall) continue;
            boolean selected = (tab == activeTab);
            IconType icon = switch (tab) {
                case WEB -> IconType.WEB;
                case APPEARANCE -> IconType.STYLE;
                case CONTROLS -> IconType.CONTROLS;
                case MEET -> IconType.MEET;
                case CALL -> IconType.CALL;
            };
            String shortLabel = switch (tab) {
                case WEB -> "Web";
                case APPEARANCE -> "Style";
                case CONTROLS -> "Controls";
                case MEET -> "Meet";
                case CALL -> "Call";
            };
            this.addRenderableWidget(new GlassButton(
                navX,
                navStartY + (slot++) * (btnH + navGap),
                navW,
                btnH,
                Component.literal(shortLabel),
                selected ? ButtonStyle.SIDEBAR_ACTIVE : ButtonStyle.SIDEBAR_IDLE,
                icon,
                true,
                () -> {
                    activeTab = tab;
                    if (tab == SettingsTab.CALL) {
                        com.example.spatialweb.network.SpatialClientNetworking.sendRequestCallDirectory();
                    }
                    this.clearWidgets();
                    this.init();
                }
            ));
        }

        int doneY = this.panelY + this.panelH - 27;
        if (this.targetScreen.canLocalPlayerLock()) {
            int lockY = this.panelY + this.panelH - 50;
            boolean locked = this.targetScreen.isLocked;
            this.addRenderableWidget(new GlassButton(
                navX,
                lockY,
                navW,
                19,
                Component.literal(locked ? "Unlock" : "Lock"),
                locked ? ButtonStyle.AMBER : ButtonStyle.SUBTLE,
                locked ? IconType.UNLOCK : IconType.LOCK,
                false,
                () -> toggleScreenLock(!locked)
            ));
        }

        this.addRenderableWidget(new GlassButton(
            navX,
            doneY,
            navW,
            19,
            Component.literal("Done"),
            ButtonStyle.PRIMARY,
            IconType.NONE,
            false,
            this::applyUrlAndClose
        ));
    }

    private void toggleScreenLock(boolean newLock) {
        targetScreen.setLocked(newLock);
        if (com.example.spatialweb.network.SpatialClientNetworking.isServerAvailable()) {
            com.example.spatialweb.network.SpatialClientNetworking.sendToggleLock(targetScreen.getId(), newLock);
        } else {
            SpatialSessionManager.markDirty();
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.playSound(
                newLock ? net.minecraft.sounds.SoundEvents.CHEST_LOCKED : net.minecraft.sounds.SoundEvents.IRON_TRAPDOOR_OPEN,
                1.0f,
                newLock ? 1.2f : 1.5f
            );
            mc.player.sendOverlayMessage(Component.literal(newLock ? "§6[SpatialWeb] §fScreen Locked" : "§a[SpatialWeb] §fScreen Unlocked"));
        }
        this.clearWidgets();
        this.init();
    }

    private String getPresetButtonLabel(SpatialScreen.BrowserResolutionMode tier, String shortName, boolean showTags) {
        if (!showTags) return shortName;
        int h = (this.targetScreen != null && this.targetScreen.autoResolutionEnabled)
            ? this.targetScreen.computeSizeAwareBaseHeight(tier)
            : tier.targetHeight;
        return shortName + " (" + h + "p)";
    }

    private void initWebTab() {
        int cardX = this.mainX;
        int innerX = cardX + 9;
        int innerW = this.mainW - 18;
        int card1Y = this.bodyY;
        int bottomEdge = this.panelY + this.panelH - 12;
        int availH = bottomEdge - this.bodyY;
        boolean compact = availH < 190;
        int cardGap = compact ? 4 : 6;
        this.webCard1H = compact ? 64 : 68;

        boolean isViewer = this.targetScreen.isStreamViewer;

        // Card 1: Address & Navigation
        // Row 1: URL input + Go button
        int row1Y = card1Y + 17;
        int goBtnW = 42;
        int urlW = innerW - goBtnW - 5;
        this.urlBox = createGlassEditBox(
            innerX,
            row1Y,
            urlW,
            19,
            "Website URL",
            2048,
            !isViewer,
            null
        );
        if (isViewer) {
            this.urlBox.setValue("Live Stream View-Only (" + this.targetScreen.getOwnerName() + ")");
        } else {
            this.urlBox.setValue(this.targetScreen.getCurrentUrl());
            this.urlBox.moveCursorToEnd(false);
            this.urlBox.setHighlightPos(0);
        }

        GlassButton goBtn = new GlassButton(
            innerX + urlW + 5,
            row1Y,
            goBtnW,
            19,
            Component.literal("Go"),
            ButtonStyle.PRIMARY,
            IconType.NONE,
            false,
            this::applyUrlAndClose
        );
        goBtn.active = !isViewer;
        this.addRenderableWidget(goBtn);

        // Row 2: Browser controls & quick bookmarks
        int row2Y = card1Y + (compact ? 40 : 42);
        int iconBtnW = 24;
        int iconGap = 4;
        GlassButton backBtn = new GlassButton(innerX, row2Y, iconBtnW, 19, Component.empty(), ButtonStyle.DEFAULT, IconType.BACK, false,
            () -> SpatialBrowserKeyBridge.goBack(this.targetScreen.browser));
        GlassButton fwdBtn = new GlassButton(innerX + iconBtnW + iconGap, row2Y, iconBtnW, 19, Component.empty(), ButtonStyle.DEFAULT, IconType.FORWARD, false,
            () -> SpatialBrowserKeyBridge.goForward(this.targetScreen.browser));
        GlassButton reloadBtn = new GlassButton(innerX + (iconBtnW + iconGap) * 2, row2Y, iconBtnW, 19, Component.empty(), ButtonStyle.DEFAULT, IconType.RELOAD, false,
            () -> SpatialBrowserKeyBridge.reload(this.targetScreen.browser));

        int bookmarksStartX = innerX + iconBtnW * 3 + iconGap * 2 + 8;
        int bookmarksAvailW = innerX + innerW - bookmarksStartX;
        int bmGap = 5;
        int bmW = (bookmarksAvailW - bmGap) / 2;

        GlassButton googleBtn = new GlassButton(bookmarksStartX, row2Y, bmW, 19, Component.literal("Google"), ButtonStyle.SUBTLE, IconType.NONE, false, () -> {
            this.urlBox.setValue("https://www.google.com");
            this.targetScreen.loadUrl("https://www.google.com");
        });
        GlassButton ytBtn = new GlassButton(bookmarksStartX + bmW + bmGap, row2Y, bookmarksAvailW - bmW - bmGap, 19, Component.literal("YouTube"), ButtonStyle.SUBTLE, IconType.NONE, false, () -> {
            this.urlBox.setValue("https://www.youtube.com");
            this.targetScreen.loadUrl("https://www.youtube.com");
        });

        if (isViewer) {
            backBtn.active = false;
            fwdBtn.active = false;
            reloadBtn.active = false;
            googleBtn.active = false;
            ytBtn.active = false;
        }
        this.addRenderableWidget(backBtn);
        this.addRenderableWidget(fwdBtn);
        this.addRenderableWidget(reloadBtn);
        this.addRenderableWidget(googleBtn);
        this.addRenderableWidget(ytBtn);

        // Card 2: Screen Resolution (Presets + Custom W x H)
        this.webCard2Y = card1Y + this.webCard1H + cardGap;
        this.webCard2H = compact ? 62 : 68;

        int presetY = this.webCard2Y + (compact ? 18 : 20);
        int presetGap = 4;
        boolean autoRes = this.targetScreen.autoResolutionEnabled;
        int autoW = innerW >= 255 ? 64 : 52;
        int tiersTotalW = innerW - autoW - presetGap;
        int presetW1 = (tiersTotalW - presetGap * 2) / 3;
        int presetW2 = presetW1;
        int presetW3 = tiersTotalW - presetW1 - presetW2 - presetGap * 2;
        boolean showTags = presetW1 >= 72;

        SpatialScreen.BrowserResolutionMode currentMode = this.targetScreen.browserResMode != null
            ? this.targetScreen.browserResMode
            : SpatialScreen.BrowserResolutionMode.MEDIUM;

        this.resAutoBtn = new GlassButton(
            innerX,
            presetY,
            autoW,
            18,
            Component.literal(autoRes ? "Auto: ON" : "Auto: OFF"),
            autoRes ? ButtonStyle.SUCCESS : ButtonStyle.SEGMENT_IDLE,
            IconType.NONE,
            false,
            this::toggleAutoResolution
        );
        int tiersStartX = innerX + autoW + presetGap;
        this.resLowBtn = new GlassButton(
            tiersStartX,
            presetY,
            presetW1,
            18,
            Component.literal(getPresetButtonLabel(SpatialScreen.BrowserResolutionMode.LOW, "Low", showTags)),
            currentMode == SpatialScreen.BrowserResolutionMode.LOW ? ButtonStyle.SEGMENT_ACTIVE : ButtonStyle.SEGMENT_IDLE,
            IconType.NONE,
            false,
            () -> selectResolutionPreset(SpatialScreen.BrowserResolutionMode.LOW)
        );
        this.resMedBtn = new GlassButton(
            tiersStartX + presetW1 + presetGap,
            presetY,
            presetW2,
            18,
            Component.literal(getPresetButtonLabel(SpatialScreen.BrowserResolutionMode.MEDIUM, "Med", showTags)),
            currentMode == SpatialScreen.BrowserResolutionMode.MEDIUM ? ButtonStyle.SEGMENT_ACTIVE : ButtonStyle.SEGMENT_IDLE,
            IconType.NONE,
            false,
            () -> selectResolutionPreset(SpatialScreen.BrowserResolutionMode.MEDIUM)
        );
        this.resHighBtn = new GlassButton(
            tiersStartX + presetW1 + presetW2 + presetGap * 2,
            presetY,
            presetW3,
            18,
            Component.literal(getPresetButtonLabel(SpatialScreen.BrowserResolutionMode.HIGH, "High", showTags)),
            currentMode == SpatialScreen.BrowserResolutionMode.HIGH ? ButtonStyle.SEGMENT_ACTIVE : ButtonStyle.SEGMENT_IDLE,
            IconType.NONE,
            false,
            () -> selectResolutionPreset(SpatialScreen.BrowserResolutionMode.HIGH)
        );
        if (isViewer) {
            this.resAutoBtn.active = false;
            this.resLowBtn.active = false;
            this.resMedBtn.active = false;
            this.resHighBtn.active = false;
        }
        this.addRenderableWidget(this.resAutoBtn);
        this.addRenderableWidget(this.resLowBtn);
        this.addRenderableWidget(this.resMedBtn);
        this.addRenderableWidget(this.resHighBtn);

        this.webResCustomRowY = presetY + (compact ? 21 : 23);
        int labelW = 42;
        int applyW = 52;
        int applyX = innerX + innerW - applyW;
        int pxW = 16;
        int sepW = 12;
        int boxW = Math.clamp((innerW - labelW - 4 - sepW - pxW - 6 - applyW) / 2, 34, 62);
        int wBoxX = innerX + labelW + 4;
        this.webResSepX = wBoxX + boxW;
        int hBoxX = this.webResSepX + sepW;
        this.webResPxX = hBoxX + boxW + 3;

        this.initialResWidthVal = Integer.toString(this.targetScreen.getBrowserWidth());
        this.initialResHeightVal = Integer.toString(this.targetScreen.getBrowserHeight());

        this.resWidthBox = createGlassEditBox(wBoxX, this.webResCustomRowY, boxW, 18, "Width", 4, !isViewer, null);
        this.resWidthBox.setValue(this.initialResWidthVal);
        attachDigitsOnlyResponder(this.resWidthBox);

        this.resHeightBox = createGlassEditBox(hBoxX, this.webResCustomRowY, boxW, 18, "Height", 4, !isViewer, null);
        this.resHeightBox.setValue(this.initialResHeightVal);
        attachDigitsOnlyResponder(this.resHeightBox);

        this.resApplyBtn = new GlassButton(
            applyX,
            this.webResCustomRowY,
            applyW,
            18,
            Component.literal("Apply"),
            currentMode == SpatialScreen.BrowserResolutionMode.CUSTOM ? ButtonStyle.PRIMARY : ButtonStyle.DEFAULT,
            IconType.NONE,
            false,
            this::applyCustomResolution
        );
        this.resApplyBtn.active = !isViewer;
        this.addRenderableWidget(this.resApplyBtn);

        // Card 3: Live Tab Broadcast
        this.webCard3Y = this.webCard2Y + this.webCard2H + cardGap;
        this.webCard3H = Math.max(38, bottomEdge - this.webCard3Y);
        if (!isViewer) {
            boolean broadcasting = this.targetScreen.isStreamBroadcasting;
            int streamBtnW = Math.min(116, innerW / 2);
            int streamBtnY = this.webCard3Y + this.webCard3H - 25;
            this.addRenderableWidget(new GlassButton(
                innerX + innerW - streamBtnW,
                streamBtnY,
                streamBtnW,
                19,
                Component.literal(broadcasting ? "Stop Broadcast" : "Start Broadcast"),
                broadcasting ? ButtonStyle.DANGER : ButtonStyle.SUCCESS,
                broadcasting ? IconType.STOP : IconType.LIVE,
                false,
                () -> {
                    if (this.targetScreen.isStreamBroadcasting) {
                        SpatialStreamManager.stopBroadcasting(this.targetScreen);
                    } else {
                        SpatialStreamManager.startBroadcasting(this.targetScreen);
                    }
                    this.clearWidgets();
                    this.init();
                }
            ));
        }

        if (this.urlBox != null && !isViewer) {
            this.setInitialFocus(this.urlBox);
        }
    }

    private void initAppearanceTab() {
        this.appearPickerW = (this.mainW >= 295) ? 124 : 108;
        this.wheelRadius = (this.mainW >= 295) ? 38 : 32;
        this.appearLeftW = this.mainW - this.appearPickerW - 8;
        this.appearPickerX = this.mainX + this.appearLeftW + 8;

        int leftInnerX = this.mainX + 8;
        int leftInnerW = this.appearLeftW - 16;

        // Card A: Frame Border
        this.appearCardAY = this.bodyY;
        this.borderToggleBtn = new GlassButton(
            this.mainX + this.appearLeftW - 54,
            this.appearCardAY + 5,
            46,
            14,
            getBorderToggleLabel(),
            this.targetScreen.borderEnabled ? ButtonStyle.SUCCESS : ButtonStyle.SUBTLE,
            IconType.NONE,
            false,
            () -> {
                this.targetScreen.borderEnabled = !this.targetScreen.borderEnabled;
                this.borderToggleBtn.setMessage(getBorderToggleLabel());
                this.borderToggleBtn.setStyle(this.targetScreen.borderEnabled ? ButtonStyle.SUCCESS : ButtonStyle.SUBTLE);
                syncCustomizationToServer();
            }
        );
        this.addRenderableWidget(this.borderToggleBtn);

        this.addRenderableWidget(new GlassSlider(
            leftInnerX,
            this.appearCardAY + 23,
            leftInnerW,
            20,
            "Opacity",
            Math.clamp(this.targetScreen.borderOpacity, 0.0f, 1.0f),
            v -> ((int) Math.round(v * 100.0)) + "%",
            v -> {
                targetScreen.borderOpacity = (float) v;
                syncCustomizationToServerThrottled();
            }
        ));

        double initialThickNorm = Math.clamp(
            (this.targetScreen.borderThickness - MIN_BORDER_THICK) / (MAX_BORDER_THICK - MIN_BORDER_THICK),
            0.0f,
            1.0f
        );
        this.addRenderableWidget(new GlassSlider(
            leftInnerX,
            this.appearCardAY + 47,
            leftInnerW,
            20,
            "Width",
            initialThickNorm,
            v -> {
                float val = (float) (MIN_BORDER_THICK + v * (MAX_BORDER_THICK - MIN_BORDER_THICK));
                return Math.round(val * 1000.0f) + "mm";
            },
            v -> {
                targetScreen.borderThickness = (float) (MIN_BORDER_THICK + v * (MAX_BORDER_THICK - MIN_BORDER_THICK));
                syncCustomizationToServerThrottled();
            }
        ));

        // Card B: Screen Colors
        this.appearCardBY = this.bodyY + 80;
        this.colorRowX = leftInnerX;
        this.colorRowW = leftInnerW;

        int hexW = (leftInnerW >= 165) ? 52 : 44;
        int labelSpace = (leftInnerW >= 165) ? 58 : 42;
        int controlsX = leftInnerX + labelSpace;
        int presetW = Math.max(32, leftInnerX + leftInnerW - (controlsX + hexW + 3));

        this.borderRowY = this.appearCardBY + 22;
        this.borderSwatchX = leftInnerX + 3;
        this.borderHexBox = createGlassEditBox(controlsX, this.borderRowY + 2, hexW, 18, "Border Hex", 7, true, ColorTarget.BORDER);
        this.borderHexBox.setValue("#" + formatHex(this.targetScreen.borderColor));
        attachHexResponder(this.borderHexBox, ColorTarget.BORDER);
        this.borderPresetBtn = new GlassButton(
            controlsX + hexW + 3,
            this.borderRowY + 2,
            presetW,
            18,
            Component.literal(findPresetName(this.targetScreen.borderColor)),
            ButtonStyle.SUBTLE,
            IconType.NONE,
            false,
            () -> {
                selectColorTarget(ColorTarget.BORDER);
                applyColorToTarget(ColorTarget.BORDER, nextPresetColor(this.targetScreen.borderColor), true, true);
            }
        );
        this.addRenderableWidget(this.borderPresetBtn);

        this.highlightRowY = this.appearCardBY + 49;
        this.highlightSwatchX = leftInnerX + 3;
        this.highlightHexBox = createGlassEditBox(controlsX, this.highlightRowY + 2, hexW, 18, "Glow Hex", 7, true, ColorTarget.HIGHLIGHT);
        this.highlightHexBox.setValue("#" + formatHex(this.targetScreen.highlightColor));
        attachHexResponder(this.highlightHexBox, ColorTarget.HIGHLIGHT);
        this.highlightPresetBtn = new GlassButton(
            controlsX + hexW + 3,
            this.highlightRowY + 2,
            presetW,
            18,
            Component.literal(findPresetName(this.targetScreen.highlightColor)),
            ButtonStyle.SUBTLE,
            IconType.NONE,
            false,
            () -> {
                selectColorTarget(ColorTarget.HIGHLIGHT);
                applyColorToTarget(ColorTarget.HIGHLIGHT, nextPresetColor(this.targetScreen.highlightColor), true, true);
            }
        );
        this.addRenderableWidget(this.highlightPresetBtn);

        this.chromeRowY = this.appearCardBY + 76;
        this.chromeSwatchX = leftInnerX + 3;
        this.chromeHexBox = createGlassEditBox(controlsX, this.chromeRowY + 2, hexW, 18, "Bar Hex", 7, true, ColorTarget.CHROME);
        this.chromeHexBox.setValue("#" + formatHex(this.targetScreen.chromeColor));
        attachHexResponder(this.chromeHexBox, ColorTarget.CHROME);
        this.chromePresetBtn = new GlassButton(
            controlsX + hexW + 3,
            this.chromeRowY + 2,
            presetW,
            18,
            Component.literal(findPresetName(this.targetScreen.chromeColor)),
            ButtonStyle.SUBTLE,
            IconType.NONE,
            false,
            () -> {
                selectColorTarget(ColorTarget.CHROME);
                applyColorToTarget(ColorTarget.CHROME, nextPresetColor(this.targetScreen.chromeColor), true, true);
            }
        );
        this.addRenderableWidget(this.chromePresetBtn);

        // Right Card: Color Picker Studio
        int pickerInnerX = this.appearPickerX + 8;
        int pickerInnerW = this.appearPickerW - 16;
        int tabY = this.bodyY + 21;
        int tabGap = 2;
        int tabW = (pickerInnerW - tabGap * 2) / 3;

        this.targetBorderTabBtn = new GlassButton(pickerInnerX, tabY, tabW, 16, Component.literal("Border"), ButtonStyle.SEGMENT_IDLE, IconType.NONE, false, () -> selectColorTarget(ColorTarget.BORDER));
        this.targetHighlightTabBtn = new GlassButton(pickerInnerX + tabW + tabGap, tabY, tabW, 16, Component.literal("Glow"), ButtonStyle.SEGMENT_IDLE, IconType.NONE, false, () -> selectColorTarget(ColorTarget.HIGHLIGHT));
        this.targetChromeTabBtn = new GlassButton(pickerInnerX + (tabW + tabGap) * 2, tabY, pickerInnerW - (tabW + tabGap) * 2, 16, Component.literal("Bar"), ButtonStyle.SEGMENT_IDLE, IconType.NONE, false, () -> selectColorTarget(ColorTarget.CHROME));
        this.addRenderableWidget(this.targetBorderTabBtn);
        this.addRenderableWidget(this.targetHighlightTabBtn);
        this.addRenderableWidget(this.targetChromeTabBtn);
        updateTargetTabLabels();

        int wheelGap = 7;
        int combinedW = this.wheelRadius * 2 + wheelGap + VALUE_BAR_W;
        int wheelStartX = this.appearPickerX + (this.appearPickerW - combinedW) / 2;
        this.pickerControlTopY = tabY + 23;
        this.wheelCenterX = wheelStartX + this.wheelRadius;
        this.wheelCenterY = this.pickerControlTopY + this.wheelRadius;
        this.valueBarX = this.wheelCenterX + this.wheelRadius + wheelGap;
        this.valueBarY = this.wheelCenterY - this.wheelRadius;
    }

    private void initControlsTab() {
        int cardX = this.mainX;
        int cardW = this.mainW;
        int innerX = cardX + 9;
        int innerW = cardW - 18;

        // Card 1: Spatial 3D Audio
        int card1Y = this.bodyY;
        int sliderW = (innerW - 6) / 2;
        this.addRenderableWidget(new GlassSlider(
            innerX,
            card1Y + 22,
            sliderW,
            21,
            "Volume",
            Math.clamp(this.targetScreen.screenVolume, 0.0f, 1.0f),
            v -> ((int) Math.round(v * 100.0)) + "%",
            v -> {
                targetScreen.screenVolume = (float) v;
                SpatialManager.setLocalScreenAudio(targetScreen.getId(), targetScreen.screenVolume, targetScreen.audioMaxDistance);
                targetScreen.forceSpatialAudioSync();
            }
        ));

        double initialDistNorm = Math.clamp((this.targetScreen.audioMaxDistance - 4.0f) / 44.0f, 0.0f, 1.0f);
        this.addRenderableWidget(new GlassSlider(
            innerX + sliderW + 6,
            card1Y + 22,
            innerW - sliderW - 6,
            21,
            "Fade Dist",
            initialDistNorm,
            v -> ((int) Math.round(4.0 + v * 44.0)) + "m",
            v -> {
                targetScreen.audioMaxDistance = (float) (4.0 + v * 44.0);
                SpatialManager.setLocalScreenAudio(targetScreen.getId(), targetScreen.screenVolume, targetScreen.audioMaxDistance);
                targetScreen.forceSpatialAudioSync();
            }
        ));

        // Card 2: Rotation & Grid Alignment
        int card2Y = this.bodyY + 76;
        int rotRowY = card2Y + 23;
        int rotLabelW = 54;
        int rotBoxW = 40;
        int rotPresetW = 44;

        this.rotStepBox = createGlassEditBox(innerX + rotLabelW, rotRowY, rotBoxW, 18, "Rot Step", 6, true, null);
        this.rotStepBox.setValue(formatNumber(this.targetScreen.rotationStepDegrees));
        this.rotStepBox.setResponder(text -> {
            if (this.suppressStepResponder) return;
            float parsed = parsePositiveFloat(text, -1.0f);
            if (parsed >= 0.1f && parsed <= 180.0f) {
                this.targetScreen.rotationStepDegrees = parsed;
                if (this.rotStepPresetBtn != null) {
                    this.rotStepPresetBtn.setMessage(Component.literal(formatNumber(parsed) + "°"));
                }
            }
        });

        int presetX = innerX + rotLabelW + rotBoxW + 4;
        this.rotStepPresetBtn = new GlassButton(
            presetX,
            rotRowY,
            rotPresetW,
            18,
            Component.literal(formatNumber(this.targetScreen.rotationStepDegrees) + "°"),
            ButtonStyle.SUBTLE,
            IconType.NONE,
            false,
            () -> {
                float next = nextPresetFloat(this.targetScreen.rotationStepDegrees, ROT_STEP_PRESETS);
                this.targetScreen.rotationStepDegrees = next;
                this.suppressStepResponder = true;
                this.rotStepBox.setValue(formatNumber(next));
                this.suppressStepResponder = false;
                this.rotStepPresetBtn.setMessage(Component.literal(formatNumber(next) + "°"));
            }
        );
        this.addRenderableWidget(this.rotStepPresetBtn);

        int resetX = presetX + rotPresetW + 6;
        int resetW = Math.max(66, innerX + innerW - resetX);
        this.addRenderableWidget(new GlassButton(
            resetX,
            rotRowY,
            resetW,
            18,
            Component.literal("Reset (0,0,0)"),
            ButtonStyle.DEFAULT,
            IconType.RESET,
            false,
            () -> {
                this.targetScreen.resetRotation();
                Minecraft mc = Minecraft.getInstance();
                if (mc.player != null) {
                    mc.player.playSound(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 1.0f, 1.2f);
                }
            }
        ));

        int gridRowY = card2Y + 66;
        int gridToggleW = 78;
        int gridBoxW = 40;
        int gridPresetW = 52;
        this.gridSnapToggleBtn = new GlassButton(
            innerX,
            gridRowY,
            gridToggleW,
            18,
            getGridSnapToggleLabel(),
            this.targetScreen.gridSnapEnabled ? ButtonStyle.SUCCESS : ButtonStyle.SUBTLE,
            IconType.NONE,
            false,
            () -> {
                this.targetScreen.gridSnapEnabled = !this.targetScreen.gridSnapEnabled;
                if (this.targetScreen.gridSnapEnabled) {
                    this.targetScreen.snapPositionToGrid();
                }
                this.gridSnapToggleBtn.setMessage(getGridSnapToggleLabel());
                this.gridSnapToggleBtn.setStyle(this.targetScreen.gridSnapEnabled ? ButtonStyle.SUCCESS : ButtonStyle.SUBTLE);
            }
        );
        this.addRenderableWidget(this.gridSnapToggleBtn);

        this.gridSizeBox = createGlassEditBox(innerX + gridToggleW + 5, gridRowY, gridBoxW, 18, "Grid Size", 5, true, null);
        this.gridSizeBox.setValue(formatNumber(this.targetScreen.gridSubdivisions));
        this.gridSizeBox.setResponder(text -> {
            if (this.suppressStepResponder) return;
            float parsed = parsePositiveFloat(text, -1.0f);
            if (parsed >= 0.1f && parsed <= 64.0f) {
                this.targetScreen.gridSubdivisions = parsed;
                if (this.targetScreen.gridSnapEnabled) {
                    this.targetScreen.snapPositionToGrid();
                }
                if (this.gridSizePresetBtn != null) {
                    this.gridSizePresetBtn.setMessage(Component.literal(formatGridLabel(parsed)));
                }
            }
        });

        this.gridSizePresetBtn = new GlassButton(
            innerX + gridToggleW + 5 + gridBoxW + 4,
            gridRowY,
            gridPresetW,
            18,
            Component.literal(formatGridLabel(this.targetScreen.gridSubdivisions)),
            ButtonStyle.SUBTLE,
            IconType.NONE,
            false,
            () -> {
                float next = nextPresetFloat(this.targetScreen.gridSubdivisions, GRID_SIZE_PRESETS);
                this.targetScreen.gridSubdivisions = next;
                if (this.targetScreen.gridSnapEnabled) {
                    this.targetScreen.snapPositionToGrid();
                }
                this.suppressStepResponder = true;
                this.gridSizeBox.setValue(formatNumber(next));
                this.suppressStepResponder = false;
                this.gridSizePresetBtn.setMessage(Component.literal(formatGridLabel(next)));
            }
        );
        this.addRenderableWidget(this.gridSizePresetBtn);
    }

    private void initMeetTab() {
        int cardX = this.mainX;
        int cardW = this.mainW;
        int innerX = cardX + 9;
        int innerW = cardW - 18;
        int halfW = (innerW - 6) / 2;

        boolean canEdit = !this.targetScreen.isStreamViewer && this.targetScreen.canLocalPlayerModify();
        boolean vcAvailable = SpatialVoiceMicBridge.isVoicechatAvailable();

        // Card 1: Virtual Call Devices (Mic Mode, Screen Cam, Mic Boost)
        int row1Y = this.bodyY + 20;
        int row2Y = this.bodyY + 43;

        double initialBoostNorm = Math.clamp((this.targetScreen.voiceMicGain - 0.25f) / 1.75f, 0.0f, 1.0f);
        GlassSlider micBoostSlider = new GlassSlider(
            innerX,
            row2Y,
            innerW,
            19,
            "Mic Boost",
            initialBoostNorm,
            v -> ((int) Math.round(25.0 + v * 175.0)) + "%",
            v -> targetScreen.voiceMicGain = (float) Math.clamp(0.25 + v * 1.75, 0.25, 2.0)
        );
        micBoostSlider.active = canEdit && vcAvailable && this.targetScreen.voiceMicMode != SpatialScreen.VoiceMicMode.OFF;

        ButtonStyle micStyle = (vcAvailable && this.targetScreen.voiceMicMode != SpatialScreen.VoiceMicMode.OFF)
            ? ButtonStyle.PRIMARY : ButtonStyle.SUBTLE;
        String micText = vcAvailable ? ("Mic: " + this.targetScreen.voiceMicMode.label) : "Mic: No VoiceChat";

        GlassButton[] micRef = new GlassButton[1];
        micRef[0] = new GlassButton(
            innerX,
            row1Y,
            halfW,
            19,
            Component.literal(micText),
            micStyle,
            IconType.NONE,
            false,
            () -> {
                if (!canEdit || !SpatialVoiceMicBridge.isVoicechatAvailable()) return;
                SpatialScreen.VoiceMicMode nextMode = this.targetScreen.voiceMicMode.next();
                SpatialVoiceMicBridge.setScreenVoiceMicMode(this.targetScreen, nextMode);
                micRef[0].setMessage(Component.literal("Mic: " + nextMode.label));
                micRef[0].setStyle(nextMode != SpatialScreen.VoiceMicMode.OFF ? ButtonStyle.PRIMARY : ButtonStyle.SUBTLE);
                micBoostSlider.active = canEdit && nextMode != SpatialScreen.VoiceMicMode.OFF;
            }
        );
        micRef[0].active = canEdit && vcAvailable;
        this.addRenderableWidget(micRef[0]);

        GlassButton[] camRef = new GlassButton[1];
        camRef[0] = new GlassButton(
            innerX + halfW + 6,
            row1Y,
            innerW - halfW - 6,
            19,
            Component.literal(this.targetScreen.voiceCamEnabled ? "Screen Cam: ON" : "Screen Cam: OFF"),
            this.targetScreen.voiceCamEnabled ? ButtonStyle.SUCCESS : ButtonStyle.SUBTLE,
            IconType.MEET,
            false,
            () -> {
                if (!canEdit) return;
                boolean nextCam = !this.targetScreen.voiceCamEnabled;
                SpatialVoiceCamBridge.setScreenVoiceCamEnabled(this.targetScreen, nextCam);
                camRef[0].setMessage(Component.literal(nextCam ? "Screen Cam: ON" : "Screen Cam: OFF"));
                camRef[0].setStyle(nextCam ? ButtonStyle.SUCCESS : ButtonStyle.SUBTLE);
            }
        );
        camRef[0].active = canEdit;
        this.addRenderableWidget(camRef[0]);
        this.addRenderableWidget(micBoostSlider);

        // Card 2: Screen Cam Quality & Range
        int card2Y = this.bodyY + 88;
        int camRow1Y = card2Y + 20;
        int triGap = 4;
        int triW = (innerW - triGap * 2) / 3;

        GlassButton[] resRef = new GlassButton[1];
        resRef[0] = new GlassButton(
            innerX,
            camRow1Y,
            triW,
            19,
            Component.literal("Res: " + this.targetScreen.camResolution.label),
            ButtonStyle.DEFAULT,
            IconType.NONE,
            false,
            () -> {
                if (!canEdit) return;
                SpatialScreen.CamResolution nextRes = this.targetScreen.camResolution.next();
                SpatialCallManager.setCallQuality(this.targetScreen, nextRes, this.targetScreen.camFps);
                resRef[0].setMessage(Component.literal("Res: " + nextRes.label));
            }
        );
        resRef[0].active = canEdit;
        this.addRenderableWidget(resRef[0]);

        GlassButton[] fpsRef = new GlassButton[1];
        fpsRef[0] = new GlassButton(
            innerX + triW + triGap,
            camRow1Y,
            triW,
            19,
            Component.literal("FPS: " + this.targetScreen.camFps.fps),
            ButtonStyle.DEFAULT,
            IconType.NONE,
            false,
            () -> {
                if (!canEdit) return;
                SpatialScreen.CamFps nextFps = this.targetScreen.camFps.next();
                SpatialCallManager.setCallQuality(this.targetScreen, this.targetScreen.camResolution, nextFps);
                fpsRef[0].setMessage(Component.literal("FPS: " + nextFps.fps));
            }
        );
        fpsRef[0].active = canEdit;
        this.addRenderableWidget(fpsRef[0]);

        GlassButton[] modeRef = new GlassButton[1];
        modeRef[0] = new GlassButton(
            innerX + (triW + triGap) * 2,
            camRow1Y,
            innerW - (triW + triGap) * 2,
            19,
            Component.literal(this.targetScreen.camAlwaysOn ? "Mode: Always" : "Mode: Auto"),
            this.targetScreen.camAlwaysOn ? ButtonStyle.SUCCESS : ButtonStyle.SUBTLE,
            IconType.NONE,
            false,
            () -> {
                if (!canEdit) return;
                boolean nextAlways = !this.targetScreen.camAlwaysOn;
                this.targetScreen.camAlwaysOn = nextAlways;
                modeRef[0].setMessage(Component.literal(nextAlways ? "Mode: Always" : "Mode: Auto"));
                modeRef[0].setStyle(nextAlways ? ButtonStyle.SUCCESS : ButtonStyle.SUBTLE);
            }
        );
        modeRef[0].active = canEdit;
        this.addRenderableWidget(modeRef[0]);

        int camRow2Y = card2Y + 44;
        double initialFovNorm = Math.clamp((this.targetScreen.camFov - 50.0f) / 50.0f, 0.0f, 1.0f);
        GlassSlider fovSlider = new GlassSlider(
            innerX,
            camRow2Y,
            halfW,
            20,
            "Cam FOV",
            initialFovNorm,
            v -> Math.clamp((int) Math.round(50.0 + v * 50.0), 50, 100) + "°",
            v -> targetScreen.camFov = (float) Math.clamp(Math.round(50.0 + v * 50.0), 50, 100)
        );
        fovSlider.active = canEdit;
        this.addRenderableWidget(fovSlider);

        double initialChunkNorm = Math.clamp((this.targetScreen.camViewChunks - 2.0) / 14.0, 0.0, 1.0);
        GlassSlider viewDistSlider = new GlassSlider(
            innerX + halfW + 6,
            camRow2Y,
            innerW - halfW - 6,
            20,
            "View Dist",
            initialChunkNorm,
            v -> Math.clamp((int) Math.round(2.0 + v * 14.0), 2, 16) + " ch",
            v -> {
                targetScreen.camViewChunks = Math.clamp((int) Math.round(2.0 + v * 14.0), 2, 16);
                if (targetScreen.voiceCamEnabled) {
                    long now = System.currentTimeMillis();
                    if (now - this.lastVoiceDeviceSendMs >= 200L) {
                        this.lastVoiceDeviceSendMs = now;
                        com.example.spatialweb.network.SpatialClientNetworking.sendVoiceDeviceState(targetScreen);
                    }
                }
            }
        );
        viewDistSlider.active = canEdit;
        this.addRenderableWidget(viewDistSlider);
    }

    private List<com.example.spatialweb.network.SpatialCallS2CPayload.CallScreenEntry> getFilteredCallEntries() {
        List<com.example.spatialweb.network.SpatialCallS2CPayload.CallScreenEntry> raw = SpatialCallManager.getDirectory();
        if (raw == null || raw.isEmpty()) return List.of();

        UUID selfId = this.targetScreen.getId();
        var selfEntry = SpatialCallManager.getEntry(selfId);
        UUID myCallId = (selfEntry != null) ? selfEntry.activeCallId() : null;

        Minecraft mc = Minecraft.getInstance();
        String playerDim = (mc != null && mc.level != null) ? mc.level.dimension().identifier().toString() : "";
        double px = (mc != null && mc.player != null) ? mc.player.getX() : this.targetScreen.position.x;
        double py = (mc != null && mc.player != null) ? mc.player.getY() : this.targetScreen.position.y;
        double pz = (mc != null && mc.player != null) ? mc.player.getZ() : this.targetScreen.position.z;

        List<com.example.spatialweb.network.SpatialCallS2CPayload.CallScreenEntry> filtered = new ArrayList<>();
        for (var e : raw) {
            if (!selfId.equals(e.screenId())) {
                filtered.add(e);
            }
        }
        filtered.sort(Comparator
            .<com.example.spatialweb.network.SpatialCallS2CPayload.CallScreenEntry>comparingInt(e -> {
                if (myCallId != null && myCallId.equals(e.activeCallId())) return 0;
                if (e.activeCallId() != null) return 1;
                if (playerDim.equals(e.dimension())) return 2;
                return 3;
            })
            .thenComparingDouble(e -> {
                double dx = e.x() - px, dy = e.y() - py, dz = e.z() - pz;
                return dx * dx + dy * dy + dz * dz;
            })
        );
        return filtered;
    }

    private int getCallCard1Height(boolean hasReq, boolean inCall) {
        if (inCall) {
            return ((this.panelY + this.panelH - 12) - this.bodyY) < 190 ? 70 : 74;
        }
        return hasReq ? 56 : 34;
    }

    private void initCallTab() {
        if (SpatialCallManager.getDirectory().isEmpty()) {
            com.example.spatialweb.network.SpatialClientNetworking.sendRequestCallDirectory();
        }
        int innerX = this.mainX + 9;
        int innerW = this.mainW - 18;
        boolean canEdit = !this.targetScreen.isStreamViewer && this.targetScreen.canLocalPlayerModify();
        boolean featureOn = SpatialCallManager.isFeatureEnabled();
        UUID selfId = this.targetScreen.getId();
        var selfEntry = SpatialCallManager.getEntry(selfId);
        boolean sourceOwnerCallsOn = selfEntry == null || selfEntry.ownerCallsEnabled();
        boolean inCall = selfEntry != null && selfEntry.activeCallId() != null;
        var incomingReq = SpatialCallManager.getIncomingRequest(selfId);
        var outgoingReq = (incomingReq == null) ? SpatialCallManager.getOutgoingRequest(selfId) : null;
        boolean hasReq = incomingReq != null || outgoingReq != null;

        // Card 1: Per-player Screen Calling lock toggle + active/pending call controls
        int card1Y = this.bodyY;
        int card1H = getCallCard1Height(hasReq, inCall);

        GlassButton featureBtn = new GlassButton(
            this.mainX + this.mainW - 80,
            card1Y + 5,
            72,
            14,
            Component.literal(featureOn ? "Calls: ON" : "Calls: OFF"),
            featureOn ? ButtonStyle.SUCCESS : ButtonStyle.SUBTLE,
            IconType.NONE,
            false,
            () -> SpatialCallManager.setFeatureEnabled(!SpatialCallManager.isFeatureEnabled())
        );
        this.addRenderableWidget(featureBtn);

        if (incomingReq != null) {
            int rowY = card1Y + 27;
            int gap = 6;
            int btnW = (innerW - gap) / 2;
            GlassButton acceptBtn = new GlassButton(
                innerX, rowY, btnW, 19,
                Component.literal("Accept Call"),
                ButtonStyle.SUCCESS,
                IconType.NONE, false,
                () -> SpatialCallManager.acceptCall(this.targetScreen)
            );
            acceptBtn.active = canEdit;
            this.addRenderableWidget(acceptBtn);

            GlassButton declineBtn = new GlassButton(
                innerX + btnW + gap, rowY, innerW - btnW - gap, 19,
                Component.literal("Decline"),
                ButtonStyle.DANGER,
                IconType.STOP, false,
                () -> SpatialCallManager.declineCall(this.targetScreen)
            );
            declineBtn.active = canEdit;
            this.addRenderableWidget(declineBtn);
        } else if (inCall) {
            int row1Y = card1Y + 21;
            int gap = 5;
            int btnW = (innerW - gap * 2) / 3;
            boolean vcAvailable = SpatialVoiceMicBridge.isVoicechatAvailable();
            boolean camOn = selfEntry.callCamEnabled();
            boolean micOn = selfEntry.callMicEnabled();

            GlassButton camBtn = new GlassButton(
                innerX, row1Y, btnW, 19,
                Component.literal(camOn ? "Cam: ON" : "Cam: OFF"),
                camOn ? ButtonStyle.PRIMARY : ButtonStyle.SUBTLE,
                IconType.MEET, false,
                () -> SpatialCallManager.toggleCallCam(this.targetScreen)
            );
            camBtn.active = canEdit;
            this.addRenderableWidget(camBtn);

            GlassButton micBtn = new GlassButton(
                innerX + btnW + gap, row1Y, btnW, 19,
                Component.literal(!vcAvailable ? "Mic: No VC" : (micOn ? "Mic: ON" : "Mic: OFF")),
                (vcAvailable && micOn) ? ButtonStyle.SUCCESS : ButtonStyle.SUBTLE,
                IconType.NONE, false,
                () -> SpatialCallManager.toggleCallMic(this.targetScreen)
            );
            micBtn.active = canEdit && vcAvailable;
            this.addRenderableWidget(micBtn);

            GlassButton leaveBtn = new GlassButton(
                innerX + (btnW + gap) * 2, row1Y, innerW - (btnW + gap) * 2, 19,
                Component.literal("Leave Call"),
                ButtonStyle.DANGER,
                IconType.STOP, false,
                () -> SpatialCallManager.leaveCall(this.targetScreen)
            );
            leaveBtn.active = canEdit;
            this.addRenderableWidget(leaveBtn);

            int row2Y = card1Y + (card1H >= 74 ? 46 : 44);
            int qGap = 5;
            int qW = (innerW - qGap) / 2;
            SpatialScreen.CamResolution curRes = this.targetScreen.camResolution != null
                ? this.targetScreen.camResolution
                : SpatialScreen.CamResolution.P720;
            SpatialScreen.CamFps curFps = this.targetScreen.camFps != null
                ? this.targetScreen.camFps
                : SpatialScreen.CamFps.FPS_30;

            GlassButton[] callResRef = new GlassButton[1];
            callResRef[0] = new GlassButton(
                innerX, row2Y, qW, 18,
                Component.literal("Cam Res: " + curRes.label),
                ButtonStyle.DEFAULT,
                IconType.NONE, false,
                () -> {
                    if (!canEdit) return;
                    SpatialScreen.CamResolution cur = this.targetScreen.camResolution != null
                        ? this.targetScreen.camResolution
                        : SpatialScreen.CamResolution.P720;
                    SpatialScreen.CamResolution nextRes = cur.next();
                    SpatialCallManager.setCallQuality(this.targetScreen, nextRes, this.targetScreen.camFps);
                    callResRef[0].setMessage(Component.literal("Cam Res: " + nextRes.label));
                }
            );
            callResRef[0].active = canEdit;
            this.addRenderableWidget(callResRef[0]);

            GlassButton[] callFpsRef = new GlassButton[1];
            callFpsRef[0] = new GlassButton(
                innerX + qW + qGap, row2Y, innerW - qW - qGap, 18,
                Component.literal("Cam FPS: " + curFps.fps),
                ButtonStyle.DEFAULT,
                IconType.NONE, false,
                () -> {
                    if (!canEdit) return;
                    SpatialScreen.CamFps cur = this.targetScreen.camFps != null
                        ? this.targetScreen.camFps
                        : SpatialScreen.CamFps.FPS_30;
                    SpatialScreen.CamFps nextFps = cur.next();
                    SpatialCallManager.setCallQuality(this.targetScreen, this.targetScreen.camResolution, nextFps);
                    callFpsRef[0].setMessage(Component.literal("Cam FPS: " + nextFps.fps));
                }
            );
            callFpsRef[0].active = canEdit;
            this.addRenderableWidget(callFpsRef[0]);
        } else if (outgoingReq != null) {
            int rowY = card1Y + 27;
            GlassButton cancelBtn = new GlassButton(
                innerX + innerW - 76, rowY, 76, 19,
                Component.literal("Cancel"),
                ButtonStyle.DANGER,
                IconType.STOP, false,
                () -> SpatialCallManager.cancelCall(this.targetScreen)
            );
            cancelBtn.active = canEdit;
            this.addRenderableWidget(cancelBtn);
        }

        // Card 2: Scrollable list of screens
        int card2Y = this.bodyY + card1H + 6;
        int bottomEdge = this.panelY + this.panelH - 12;
        int card2H = bottomEdge - card2Y;
        int maxRows = Math.max(2, (card2H - 26) / 26);

        var entries = getFilteredCallEntries();
        int maxScroll = Math.max(0, entries.size() - maxRows);
        this.callListScroll = Math.clamp(this.callListScroll, 0, maxScroll);

        if (maxScroll > 0) {
            GlassButton upBtn = new GlassButton(
                this.mainX + this.mainW - 38, card2Y + 5, 14, 13,
                Component.literal("^"), ButtonStyle.SUBTLE, IconType.NONE, false,
                () -> {
                    this.callListScroll = Math.max(0, this.callListScroll - 1);
                    this.clearWidgets();
                    this.init();
                }
            );
            upBtn.active = this.callListScroll > 0;
            this.addRenderableWidget(upBtn);

            GlassButton downBtn = new GlassButton(
                this.mainX + this.mainW - 22, card2Y + 5, 14, 13,
                Component.literal("v"), ButtonStyle.SUBTLE, IconType.NONE, false,
                () -> {
                    this.callListScroll = Math.min(maxScroll, this.callListScroll + 1);
                    this.clearWidgets();
                    this.init();
                }
            );
            downBtn.active = this.callListScroll < maxScroll;
            this.addRenderableWidget(downBtn);
        }

        int listStartY = card2Y + 22;
        int rowPitch = 26;
        int btnW = 54;
        UUID myCallId = (selfEntry != null) ? selfEntry.activeCallId() : null;

        int end = Math.min(entries.size(), this.callListScroll + maxRows);
        for (int i = this.callListScroll; i < end; i++) {
            var entry = entries.get(i);
            int rowY = listStartY + (i - this.callListScroll) * rowPitch;
            boolean sameCall = myCallId != null && myCallId.equals(entry.activeCallId());
            boolean targetInCall = entry.activeCallId() != null;
            boolean targetCallsOn = entry.ownerCallsEnabled();
            boolean isRingingTarget = outgoingReq != null && entry.screenId().equals(outgoingReq.targetScreenId());
            boolean targetBusyOther = !isRingingTarget && SpatialCallManager.getIncomingRequest(entry.screenId()) != null;

            String actionLabel;
            ButtonStyle btnStyle;
            boolean activeBtn;
            Runnable actionTask;
            UUID targetId = entry.screenId();

            if (sameCall) {
                actionLabel = "Joined";
                btnStyle = ButtonStyle.SUBTLE;
                activeBtn = false;
                actionTask = () -> {};
            } else if (isRingingTarget) {
                actionLabel = "Cancel";
                btnStyle = ButtonStyle.DANGER;
                activeBtn = canEdit;
                actionTask = () -> SpatialCallManager.cancelCall(this.targetScreen);
            } else if (targetBusyOther) {
                actionLabel = "Ringing";
                btnStyle = ButtonStyle.SUBTLE;
                activeBtn = false;
                actionTask = () -> {};
            } else if (!featureOn) {
                actionLabel = "Off";
                btnStyle = ButtonStyle.SUBTLE;
                activeBtn = false;
                actionTask = () -> {};
            } else if (!sourceOwnerCallsOn || (!targetCallsOn && !targetInCall)) {
                actionLabel = "Locked";
                btnStyle = ButtonStyle.SUBTLE;
                activeBtn = false;
                actionTask = () -> {};
            } else if (targetInCall) {
                actionLabel = "Join";
                btnStyle = ButtonStyle.SUCCESS;
                activeBtn = canEdit;
                actionTask = () -> SpatialCallManager.startOrJoinCall(this.targetScreen, targetId);
            } else if (inCall) {
                actionLabel = "Invite";
                btnStyle = ButtonStyle.PRIMARY;
                activeBtn = canEdit;
                actionTask = () -> SpatialCallManager.startOrJoinCall(this.targetScreen, targetId);
            } else {
                actionLabel = "Call";
                btnStyle = ButtonStyle.PRIMARY;
                activeBtn = canEdit;
                actionTask = () -> SpatialCallManager.startOrJoinCall(this.targetScreen, targetId);
            }

            GlassButton callBtn = new GlassButton(
                innerX + innerW - btnW - 4,
                rowY + 3,
                btnW,
                16,
                Component.literal(actionLabel),
                btnStyle,
                IconType.NONE,
                false,
                actionTask
            );
            callBtn.active = activeBtn;
            this.addRenderableWidget(callBtn);
        }
    }

    private EditBox createGlassEditBox(int wellX, int wellY, int wellW, int wellH, String label, int maxLen, boolean editable, ColorTarget target) {
        EditBox box = new EditBox(
            this.font,
            wellX + 6,
            wellY + (wellH - 8) / 2,
            Math.max(12, wellW - 12),
            12,
            Component.literal(label)
        );
        box.setBordered(false);
        box.setTextShadow(false);
        box.setMaxLength(maxLen);
        box.setTextColor(0xFFF1F5F9);
        box.setTextColorUneditable(COL_TEXT_SECONDARY);
        box.setEditable(editable);
        this.inputWells.add(new InputWell(box, wellX, wellY, wellW, wellH, editable, target));
        this.addRenderableWidget(box);
        return box;
    }

    private void attachHexResponder(EditBox box, ColorTarget target) {
        box.setResponder(text -> {
            if (this.suppressHexResponder) return;
            int parsed = parseHexColor(text);
            if (parsed >= 0) {
                applyColorToTarget(target, parsed, false, true);
            }
        });
    }

    private Component getBorderToggleLabel() {
        return Component.literal(this.targetScreen.borderEnabled ? "ON" : "OFF");
    }

    private Component getGridSnapToggleLabel() {
        return Component.literal("Grid: " + (this.targetScreen.gridSnapEnabled ? "ON" : "OFF"));
    }

    private static String formatNumber(float val) {
        if (Math.abs(val - Math.round(val)) < 0.01f) {
            return Integer.toString(Math.round(val));
        }
        return String.format(Locale.ROOT, "%.1f", val);
    }

    private static String formatGridLabel(float subdiv) {
        int rounded = Math.round(subdiv);
        if (Math.abs(subdiv - rounded) < 0.02f && rounded >= 1) {
            return rounded == 1 ? "1/1m" : ("1/" + rounded + "m");
        }
        return formatNumber(subdiv) + "x";
    }

    private static float parsePositiveFloat(String text, float fallback) {
        if (text == null) return fallback;
        String clean = text.trim();
        if (clean.isEmpty()) return fallback;
        try {
            float v = Float.parseFloat(clean);
            return Float.isFinite(v) && v > 0.0f ? v : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static float nextPresetFloat(float current, float[] presets) {
        for (int i = 0; i < presets.length; i++) {
            if (Math.abs(presets[i] - current) < 0.05f) {
                return presets[(i + 1) % presets.length];
            }
        }
        return presets[0];
    }

    private void selectColorTarget(ColorTarget target) {
        this.activeColorTarget = target;
        syncWheelFromTarget(target);
        updateTargetTabLabels();
    }

    private void updateTargetTabLabels() {
        if (this.targetBorderTabBtn != null) {
            this.targetBorderTabBtn.setStyle(this.activeColorTarget == ColorTarget.BORDER ? ButtonStyle.SEGMENT_ACTIVE : ButtonStyle.SEGMENT_IDLE);
        }
        if (this.targetHighlightTabBtn != null) {
            this.targetHighlightTabBtn.setStyle(this.activeColorTarget == ColorTarget.HIGHLIGHT ? ButtonStyle.SEGMENT_ACTIVE : ButtonStyle.SEGMENT_IDLE);
        }
        if (this.targetChromeTabBtn != null) {
            this.targetChromeTabBtn.setStyle(this.activeColorTarget == ColorTarget.CHROME ? ButtonStyle.SEGMENT_ACTIVE : ButtonStyle.SEGMENT_IDLE);
        }
    }

    private int getColorForTarget(ColorTarget target) {
        return switch (target) {
            case BORDER -> this.targetScreen.borderColor;
            case HIGHLIGHT -> this.targetScreen.highlightColor;
            case CHROME -> this.targetScreen.chromeColor;
        };
    }

    private void syncWheelFromTarget(ColorTarget target) {
        int rgb = getColorForTarget(target) & 0x00FFFFFF;
        int r = (rgb >>> 16) & 0xFF;
        int g = (rgb >>> 8) & 0xFF;
        int b = rgb & 0xFF;
        float[] hsv = Color.RGBtoHSB(r, g, b, null);
        this.wheelHue = hsv[0];
        this.wheelSaturation = hsv[1];
        this.wheelValue = hsv[2];
    }

    private void applyColorToTarget(ColorTarget target, int rgb, boolean updateHexBox, boolean syncWheel) {
        rgb = rgb & 0x00FFFFFF;
        switch (target) {
            case BORDER -> this.targetScreen.borderColor = rgb;
            case HIGHLIGHT -> this.targetScreen.highlightColor = rgb;
            case CHROME -> this.targetScreen.chromeColor = rgb;
        }
        if (updateHexBox) {
            EditBox box = switch (target) {
                case BORDER -> this.borderHexBox;
                case HIGHLIGHT -> this.highlightHexBox;
                case CHROME -> this.chromeHexBox;
            };
            if (box != null) {
                this.suppressHexResponder = true;
                box.setValue("#" + formatHex(rgb));
                this.suppressHexResponder = false;
            }
        }
        GlassButton presetBtn = switch (target) {
            case BORDER -> this.borderPresetBtn;
            case HIGHLIGHT -> this.highlightPresetBtn;
            case CHROME -> this.chromePresetBtn;
        };
        if (presetBtn != null) {
            presetBtn.setMessage(Component.literal(findPresetName(rgb)));
        }
        if (syncWheel) {
            syncWheelFromTarget(target);
        }
        syncCustomizationToServerThrottled();
    }

    private void syncCustomizationToServer() {
        if (this.targetScreen != null && this.targetScreen.canLocalPlayerModify()) {
            SpatialSessionManager.markDirty();
            if (com.example.spatialweb.network.SpatialClientNetworking.isServerAvailable()) {
                com.example.spatialweb.network.SpatialClientNetworking.sendUpdateCustomization(this.targetScreen);
            }
        }
    }

    private void syncCustomizationToServerThrottled() {
        long now = System.currentTimeMillis();
        if (now - lastCustomizationSendMs >= 60L) {
            lastCustomizationSendMs = now;
            syncCustomizationToServer();
        }
    }

    private static String formatHex(int rgb) {
        return String.format(Locale.ROOT, "%06X", rgb & 0x00FFFFFF);
    }

    private static int parseHexColor(String text) {
        if (text == null) return -1;
        String clean = text.trim();
        if (clean.startsWith("#")) clean = clean.substring(1);
        if (clean.length() != 6) return -1;
        try {
            return Integer.parseInt(clean, 16) & 0x00FFFFFF;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static int nextPresetColor(int currentRgb) {
        int masked = currentRgb & 0x00FFFFFF;
        for (int i = 0; i < COLOR_PRESETS.length; i++) {
            if (COLOR_PRESETS[i] == masked) {
                return COLOR_PRESETS[(i + 1) % COLOR_PRESETS.length];
            }
        }
        return COLOR_PRESETS[0];
    }

    private static String findPresetName(int currentRgb) {
        int masked = currentRgb & 0x00FFFFFF;
        for (int i = 0; i < COLOR_PRESETS.length; i++) {
            if (COLOR_PRESETS[i] == masked) {
                return PRESET_NAMES[i];
            }
        }
        return "Custom";
    }

    private void attachDigitsOnlyResponder(EditBox box) {
        box.setResponder(text -> {
            if (this.suppressStepResponder) return;
            StringBuilder digits = new StringBuilder(text.length());
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c >= '0' && c <= '9') {
                    digits.append(c);
                }
            }
            String clean = digits.toString();
            if (!clean.equals(text)) {
                this.suppressStepResponder = true;
                box.setValue(clean);
                this.suppressStepResponder = false;
            }
        });
    }

    private void toggleAutoResolution() {
        if (this.targetScreen == null || this.targetScreen.isStreamViewer) return;
        this.targetScreen.setAutoResolutionEnabled(!this.targetScreen.autoResolutionEnabled);
        this.suppressStepResponder = true;
        String wStr = Integer.toString(this.targetScreen.getBrowserWidth());
        String hStr = Integer.toString(this.targetScreen.getBrowserHeight());
        this.initialResWidthVal = wStr;
        this.initialResHeightVal = hStr;
        if (this.resWidthBox != null) {
            this.resWidthBox.setValue(wStr);
        }
        if (this.resHeightBox != null) {
            this.resHeightBox.setValue(hStr);
        }
        this.suppressStepResponder = false;
        updateResolutionControlStyles();
    }

    private void selectResolutionPreset(SpatialScreen.BrowserResolutionMode mode) {
        if (this.targetScreen == null || this.targetScreen.isStreamViewer) return;
        this.targetScreen.setBrowserResolutionPreset(mode);
        this.suppressStepResponder = true;
        String wStr = Integer.toString(this.targetScreen.getBrowserWidth());
        String hStr = Integer.toString(this.targetScreen.getBrowserHeight());
        this.initialResWidthVal = wStr;
        this.initialResHeightVal = hStr;
        if (this.resWidthBox != null) {
            this.resWidthBox.setValue(wStr);
        }
        if (this.resHeightBox != null) {
            this.resHeightBox.setValue(hStr);
        }
        this.suppressStepResponder = false;
        updateResolutionControlStyles();
    }

    private void applyCustomResolution() {
        if (this.targetScreen == null || this.targetScreen.isStreamViewer) return;
        if (this.resWidthBox == null || this.resHeightBox == null) return;
        int parsedW = parsePositiveInt(this.resWidthBox.getValue(), this.targetScreen.getBrowserWidth());
        int parsedH = parsePositiveInt(this.resHeightBox.getValue(), this.targetScreen.getBrowserHeight());
        this.targetScreen.setCustomBrowserResolution(parsedW, parsedH);
        this.suppressStepResponder = true;
        String wStr = Integer.toString(this.targetScreen.getBrowserWidth());
        String hStr = Integer.toString(this.targetScreen.getBrowserHeight());
        this.initialResWidthVal = wStr;
        this.initialResHeightVal = hStr;
        this.resWidthBox.setValue(wStr);
        this.resHeightBox.setValue(hStr);
        this.suppressStepResponder = false;
        updateResolutionControlStyles();
    }

    private void applyPendingCustomResolutionIfEdited() {
        if (this.targetScreen == null || this.targetScreen.isStreamViewer) return;
        if (this.resWidthBox == null || this.resHeightBox == null) return;
        String curWText = this.resWidthBox.getValue().trim();
        String curHText = this.resHeightBox.getValue().trim();
        if (curWText.equals(this.initialResWidthVal) && curHText.equals(this.initialResHeightVal)) {
            return;
        }
        int parsedW = parsePositiveInt(curWText, -1);
        int parsedH = parsePositiveInt(curHText, -1);
        if (parsedW > 0 && parsedH > 0) {
            int clampedW = Math.clamp(parsedW, SpatialScreen.MIN_BROWSER_WIDTH, SpatialScreen.MAX_BROWSER_WIDTH);
            int clampedH = Math.clamp(parsedH, SpatialScreen.MIN_BROWSER_HEIGHT, SpatialScreen.MAX_BROWSER_HEIGHT);
            if (clampedW != this.targetScreen.getBrowserWidth() || clampedH != this.targetScreen.getBrowserHeight()) {
                this.targetScreen.setCustomBrowserResolution(clampedW, clampedH);
            }
        }
    }

    private static int parsePositiveInt(String text, int fallback) {
        if (text == null) return fallback;
        String clean = text.trim();
        if (clean.isEmpty()) return fallback;
        try {
            int v = Integer.parseInt(clean);
            return v > 0 ? v : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private void updateResolutionControlStyles() {
        SpatialScreen.BrowserResolutionMode mode = this.targetScreen.browserResMode != null
            ? this.targetScreen.browserResMode
            : SpatialScreen.BrowserResolutionMode.MEDIUM;
        boolean autoRes = this.targetScreen.autoResolutionEnabled;
        int innerW = this.mainW - 18;
        int presetGap = 4;
        int autoW = innerW >= 255 ? 64 : 52;
        int tiersTotalW = innerW - autoW - presetGap;
        int presetW1 = (tiersTotalW - presetGap * 2) / 3;
        boolean showTags = presetW1 >= 72;
        if (this.resAutoBtn != null) {
            this.resAutoBtn.setMessage(Component.literal(autoRes ? "Auto: ON" : "Auto: OFF"));
            this.resAutoBtn.setStyle(autoRes ? ButtonStyle.SUCCESS : ButtonStyle.SEGMENT_IDLE);
        }
        if (this.resLowBtn != null) {
            this.resLowBtn.setMessage(Component.literal(getPresetButtonLabel(SpatialScreen.BrowserResolutionMode.LOW, "Low", showTags)));
            this.resLowBtn.setStyle(mode == SpatialScreen.BrowserResolutionMode.LOW ? ButtonStyle.SEGMENT_ACTIVE : ButtonStyle.SEGMENT_IDLE);
        }
        if (this.resMedBtn != null) {
            this.resMedBtn.setMessage(Component.literal(getPresetButtonLabel(SpatialScreen.BrowserResolutionMode.MEDIUM, "Med", showTags)));
            this.resMedBtn.setStyle(mode == SpatialScreen.BrowserResolutionMode.MEDIUM ? ButtonStyle.SEGMENT_ACTIVE : ButtonStyle.SEGMENT_IDLE);
        }
        if (this.resHighBtn != null) {
            this.resHighBtn.setMessage(Component.literal(getPresetButtonLabel(SpatialScreen.BrowserResolutionMode.HIGH, "High", showTags)));
            this.resHighBtn.setStyle(mode == SpatialScreen.BrowserResolutionMode.HIGH ? ButtonStyle.SEGMENT_ACTIVE : ButtonStyle.SEGMENT_IDLE);
        }
        if (this.resApplyBtn != null) {
            this.resApplyBtn.setStyle(mode == SpatialScreen.BrowserResolutionMode.CUSTOM ? ButtonStyle.PRIMARY : ButtonStyle.DEFAULT);
        }
    }

    private void applyUrlAndClose() {
        applyPendingCustomResolutionIfEdited();
        if (this.urlBox != null && !this.targetScreen.isStreamViewer) {
            String entered = this.urlBox.getValue().trim();
            String current = this.targetScreen.getCurrentUrl();
            if (!entered.isEmpty() && !SpatialScreen.isSamePageOrVideo(entered, current)) {
                this.targetScreen.loadUrl(entered);
            }
        }
        this.onClose();
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (isAudioOnly()) {
            return super.mouseClicked(event, doubleClick);
        }
        int button = event.button();
        if (button == InputConstants.MOUSE_BUTTON_LEFT || button == 0) {
            double mx = event.x();
            double my = event.y();

            if (activeTab == SettingsTab.APPEARANCE) {
                int labelHitW = Math.max(40, this.borderHexBox != null ? (this.borderHexBox.getX() - 8 - this.colorRowX) : 58);
                if (isInsideRect(mx, my, this.colorRowX, this.borderRowY, labelHitW, 22)) {
                    selectColorTarget(ColorTarget.BORDER);
                    return true;
                }
                if (isInsideRect(mx, my, this.colorRowX, this.highlightRowY, labelHitW, 22)) {
                    selectColorTarget(ColorTarget.HIGHLIGHT);
                    return true;
                }
                if (isInsideRect(mx, my, this.colorRowX, this.chromeRowY, labelHitW, 22)) {
                    selectColorTarget(ColorTarget.CHROME);
                    return true;
                }

                double dx = mx - this.wheelCenterX;
                double dy = my - this.wheelCenterY;
                if (dx * dx + dy * dy <= (this.wheelRadius + 5) * (this.wheelRadius + 5)) {
                    this.draggingWheel = true;
                    this.draggingValueBar = false;
                    this.setDragging(true);
                    this.setFocused(null);
                    updateWheelFromMouse(mx, my);
                    return true;
                }

                int valueBarH = this.wheelRadius * 2;
                if (isInsideRect(mx, my, this.valueBarX - 4, this.valueBarY - 4, VALUE_BAR_W + 8, valueBarH + 8)) {
                    this.draggingValueBar = true;
                    this.draggingWheel = false;
                    this.setDragging(true);
                    this.setFocused(null);
                    updateValueBarFromMouse(my);
                    return true;
                }
            }
        }

        boolean handled = super.mouseClicked(event, doubleClick);

        if (button == InputConstants.MOUSE_BUTTON_LEFT || button == 0) {
            double mx = event.x();
            double my = event.y();
            for (InputWell well : this.inputWells) {
                if (well.editable() && isInsideRect(mx, my, well.x(), well.y(), well.w(), well.h())) {
                    if (!well.box().isFocused()) {
                        this.setFocused(well.box());
                        well.box().moveCursorToEnd(false);
                    }
                    if (well.colorTarget() != null) {
                        selectColorTarget(well.colorTarget());
                    }
                    handled = true;
                    break;
                }
            }
        }

        if (activeTab == SettingsTab.APPEARANCE) {
            if (this.borderHexBox != null && this.borderHexBox.isFocused()) {
                selectColorTarget(ColorTarget.BORDER);
            } else if (this.highlightHexBox != null && this.highlightHexBox.isFocused()) {
                selectColorTarget(ColorTarget.HIGHLIGHT);
            } else if (this.chromeHexBox != null && this.chromeHexBox.isFocused()) {
                selectColorTarget(ColorTarget.CHROME);
            }
        }
        return handled;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (isAudioOnly()) {
            return super.mouseDragged(event, dragX, dragY);
        }
        if (activeTab == SettingsTab.APPEARANCE) {
            double mx = event.x();
            double my = event.y();
            if (this.draggingWheel) {
                updateWheelFromMouse(mx, my);
                return true;
            }
            if (this.draggingValueBar) {
                updateValueBarFromMouse(my);
                return true;
            }
        }
        return super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (isAudioOnly()) {
            return super.mouseReleased(event);
        }
        if (this.draggingWheel || this.draggingValueBar) {
            this.draggingWheel = false;
            this.draggingValueBar = false;
            this.setDragging(false);
            return true;
        }
        return super.mouseReleased(event);
    }

    private void updateWheelFromMouse(double mx, double my) {
        double dx = mx - this.wheelCenterX;
        double dy = my - this.wheelCenterY;
        double dist = Math.sqrt(dx * dx + dy * dy);
        this.wheelSaturation = Math.clamp((float) (dist / this.wheelRadius), 0.0f, 1.0f);
        double angle = Math.atan2(dy, dx);
        this.wheelHue = (float) ((angle / (Math.PI * 2.0)) + 1.0) % 1.0f;
        if (this.wheelValue < 0.04f) {
            this.wheelValue = 1.0f;
        }
        int rgb = Color.HSBtoRGB(this.wheelHue, this.wheelSaturation, this.wheelValue) & 0x00FFFFFF;
        applyColorToTarget(this.activeColorTarget, rgb, true, false);
    }

    private void updateValueBarFromMouse(double my) {
        int valueBarH = this.wheelRadius * 2;
        float norm = (float) ((my - this.valueBarY) / (double) valueBarH);
        this.wheelValue = Math.clamp(1.0f - norm, 0.0f, 1.0f);
        int rgb = Color.HSBtoRGB(this.wheelHue, this.wheelSaturation, this.wheelValue) & 0x00FFFFFF;
        applyColorToTarget(this.activeColorTarget, rgb, true, false);
    }

    private static boolean isInsideRect(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx <= x + w && my >= y && my <= y + h;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (!isAudioOnly() && activeTab == SettingsTab.CALL) {
            if (scrollY != 0.0) {
                int delta = scrollY > 0 ? -1 : 1;
                var entries = getFilteredCallEntries();
                boolean featureOn = SpatialCallManager.isFeatureEnabled();
                var selfEntry = SpatialCallManager.getEntry(this.targetScreen.getId());
                boolean inCall = featureOn && selfEntry != null && selfEntry.activeCallId() != null;
                int card1H = getCallCard1Height(featureOn, inCall);
                int card2H = (this.panelY + this.panelH - 12) - (this.bodyY + card1H + 6);
                int maxRows = Math.max(2, (card2H - 26) / 26);
                int maxScroll = Math.max(0, entries.size() - maxRows);
                int next = Math.clamp(this.callListScroll + delta, 0, maxScroll);
                if (next != this.callListScroll) {
                    this.callListScroll = next;
                    this.clearWidgets();
                    this.init();
                }
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if ((this.resWidthBox != null && this.resWidthBox.isFocused())
            || (this.resHeightBox != null && this.resHeightBox.isFocused())) {
            if (event.key() == InputConstants.KEY_RETURN || event.key() == InputConstants.KEY_NUMPADENTER) {
                applyCustomResolution();
                Minecraft mc = Minecraft.getInstance();
                if (mc != null && mc.player != null) {
                    mc.player.playSound(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 1.0f, 1.15f);
                }
                return true;
            }
        }
        if (this.urlBox != null && this.urlBox.isFocused()) {
            if (event.key() == InputConstants.KEY_RETURN || event.key() == InputConstants.KEY_NUMPADENTER) {
                applyUrlAndClose();
                return true;
            }
        }
        return super.keyPressed(event);
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics) {
        graphics.fillGradient(0, 0, this.width, this.height, 0x56050912, 0x8003060C);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        int mouseX = graphics.mouseX();
        int mouseY = graphics.mouseY();
        if (isAudioOnly()) {
            renderAudioOnly(graphics, mouseX, mouseY);
            super.extractRenderState(graphics);
            return;
        }
        renderFullSettings(graphics, mouseX, mouseY);
        super.extractRenderState(graphics);
    }

    private void renderAudioOnly(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        drawModalShell(graphics, this.panelX, this.panelY, this.panelW, this.panelH);

        // Header
        drawBrandMark(graphics, this.panelX + 12, this.panelY + 12);
        graphics.text(this.font, "Spatial Audio", this.panelX + 22, this.panelY + 11, COL_TEXT_PRIMARY, false);
        drawPillBadge(
            graphics,
            this.panelX + this.panelW - 12,
            this.panelY + 9,
            "LOCKED",
            COL_AMBER,
            0x28FBBF24,
            0x60FBBF24,
            0xFFFDE68A,
            true
        );
        graphics.fill(this.panelX + 10, this.panelY + 29, this.panelX + this.panelW - 10, this.panelY + 30, COL_DIVIDER);

        // Info card
        int cardX = this.panelX + 12;
        int cardY = this.panelY + 36;
        int cardW = this.panelW - 24;
        drawGlassCard(graphics, cardX, cardY, cardW, 31);
        String lockOwner = this.targetScreen.canLocalPlayerLock()
            ? "Screen controls are locked"
            : ("Locked by " + this.targetScreen.getOwnerName());
        graphics.text(this.font, lockOwner, cardX + 9, cardY + 6, COL_TEXT_PRIMARY, false);
        graphics.text(this.font, "Volume & fade distance are personal to you.", cardX + 9, cardY + 17, COL_TEXT_SECONDARY, false);
    }

    private void renderFullSettings(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        if (activeTab == SettingsTab.APPEARANCE) {
            if (this.draggingWheel) {
                updateWheelFromMouse(mouseX, mouseY);
            } else if (this.draggingValueBar) {
                updateValueBarFromMouse(mouseY);
            }
        }

        drawModalShell(graphics, this.panelX, this.panelY, this.panelW, this.panelH);

        // Left sidebar surface & divider
        fillRoundedLeftRect(graphics, this.panelX + 1, this.panelY + 2, SIDEBAR_WIDTH - 1, this.panelH - 3, COL_SIDEBAR_TOP, COL_SIDEBAR_BOT);
        graphics.fill(this.panelX + SIDEBAR_WIDTH, this.panelY + 3, this.panelX + SIDEBAR_WIDTH + 1, this.panelY + this.panelH - 2, COL_DIVIDER);

        // Sidebar brand + status dot
        drawBrandMark(graphics, this.panelX + 10, this.panelY + 12);
        graphics.text(this.font, "SpatialWeb", this.panelX + 20, this.panelY + 11, COL_TEXT_PRIMARY, false);

        int statusDotCol;
        String statusText;
        if (this.targetScreen.isStreamBroadcasting) {
            statusDotCol = COL_EMERALD;
            statusText = "Broadcasting";
        } else if (this.targetScreen.isStreamViewer) {
            statusDotCol = COL_AMBER;
            statusText = "Stream Viewer";
        } else if (this.targetScreen.isLocked) {
            statusDotCol = COL_AMBER;
            statusText = "Locked";
        } else {
            statusDotCol = COL_ACCENT_CYAN;
            statusText = this.targetScreen.getOwnerName();
        }
        String clippedStatus = this.font.plainSubstrByWidth(statusText, SIDEBAR_WIDTH - 24);
        graphics.fill(this.panelX + 11, this.panelY + 25, this.panelX + 15, this.panelY + 29, statusDotCol);
        graphics.text(this.font, clippedStatus, this.panelX + 18, this.panelY + 23, COL_TEXT_SECONDARY, false);

        // Sidebar dividers (header & footer)
        graphics.fill(this.panelX + 8, this.panelY + 36, this.panelX + SIDEBAR_WIDTH - 8, this.panelY + 37, COL_DIVIDER);
        int footerDivY = this.targetScreen.canLocalPlayerLock() ? (this.panelY + this.panelH - 57) : (this.panelY + this.panelH - 34);
        graphics.fill(this.panelX + 8, footerDivY, this.panelX + SIDEBAR_WIDTH - 8, footerDivY + 1, COL_DIVIDER);

        // Right header
        String headerTitle = switch (activeTab) {
            case WEB -> "Web & Stream";
            case APPEARANCE -> "Appearance";
            case CONTROLS -> "Controls & Audio";
            case MEET -> "Meet & Devices";
            case CALL -> "Screen Calling";
        };
        String headerSubtitle = switch (activeTab) {
            case WEB -> "Navigate, adjust resolution & share live view";
            case APPEARANCE -> "Customize frame glow, width & palette";
            case CONTROLS -> "Spatial audio attenuation & snap grid";
            case MEET -> "Virtual microphone & screen camera feed";
            case CALL -> "Call other screens or join active calls";
        };
        graphics.text(this.font, headerTitle, this.mainX, this.panelY + 11, COL_TEXT_PRIMARY, false);
        graphics.text(this.font, headerSubtitle, this.mainX, this.panelY + 22, COL_TEXT_MUTED, false);
        graphics.fill(this.mainX, this.panelY + 36, this.panelX + this.panelW - 10, this.panelY + 37, COL_DIVIDER);

        // Tab-specific cards & text
        switch (activeTab) {
            case WEB -> renderWebTab(graphics);
            case APPEARANCE -> renderAppearanceTab(graphics, mouseX, mouseY);
            case CONTROLS -> renderControlsTab(graphics);
            case MEET -> renderMeetTab(graphics);
            case CALL -> renderCallTab(graphics);
        }

        // Draw recessed glass wells beneath EditBoxes before widget text renders
        for (InputWell well : this.inputWells) {
            boolean hovered = isInsideRect(mouseX, mouseY, well.x(), well.y(), well.w(), well.h());
            drawInputWell(graphics, well.x(), well.y(), well.w(), well.h(), well.box().isFocused(), hovered, well.editable());
        }
    }

    private void renderWebTab(GuiGraphicsExtractor graphics) {
        // Card 1: Address & Navigation
        int card1Y = this.bodyY;
        drawGlassCard(graphics, this.mainX, card1Y, this.mainW, this.webCard1H);
        graphics.text(this.font, "ADDRESS & NAVIGATION", this.mainX + 9, card1Y + 6, COL_TEXT_KICKER, false);

        // Card 2: Screen Resolution
        drawGlassCard(graphics, this.mainX, this.webCard2Y, this.mainW, this.webCard2H);
        graphics.text(this.font, "SCREEN RESOLUTION", this.mainX + 9, this.webCard2Y + 6, COL_TEXT_KICKER, false);

        boolean isViewer = this.targetScreen.isStreamViewer;
        if (isViewer) {
            drawPillBadge(
                graphics,
                this.mainX + this.mainW - 9,
                this.webCard2Y + 5,
                "STREAM",
                COL_AMBER,
                0x24FBBF24,
                0x60FBBF24,
                0xFFFDE68A,
                true
            );
        } else {
            SpatialScreen.BrowserResolutionMode resMode = this.targetScreen.browserResMode != null
                ? this.targetScreen.browserResMode
                : SpatialScreen.BrowserResolutionMode.MEDIUM;
            boolean isAuto = this.targetScreen.autoResolutionEnabled && resMode != SpatialScreen.BrowserResolutionMode.CUSTOM;
            boolean isCustom = resMode == SpatialScreen.BrowserResolutionMode.CUSTOM;
            String modeSuffix = isAuto
                ? ("AUTO " + resMode.label.toUpperCase(Locale.ROOT))
                : resMode.tag;
            String resBadge = this.targetScreen.getBrowserWidth() + "x" + this.targetScreen.getBrowserHeight()
                + (this.mainW >= 285 ? (" " + modeSuffix) : "");
            drawPillBadge(
                graphics,
                this.mainX + this.mainW - 9,
                this.webCard2Y + 5,
                resBadge,
                isAuto ? COL_EMERALD : (isCustom ? COL_ACCENT_VIOLET : COL_ACCENT_CYAN),
                isAuto ? 0x2434D399 : (isCustom ? 0x24818CF8 : 0x2438BDF8),
                isAuto ? 0x6034D399 : (isCustom ? 0x60818CF8 : 0x6038BDF8),
                isAuto ? 0xFFA7F3D0 : (isCustom ? 0xFFC7D2FE : 0xFFBAE6FD),
                true
            );
        }

        graphics.text(this.font, "Custom", this.mainX + 9, this.webResCustomRowY + 5, COL_TEXT_SECONDARY, false);
        graphics.centeredText(this.font, Component.literal("x"), this.webResSepX + 6, this.webResCustomRowY + 5, COL_TEXT_MUTED);
        graphics.text(this.font, "px", this.webResPxX, this.webResCustomRowY + 5, COL_TEXT_MUTED, false);

        // Card 3: Live Tab Broadcast
        drawGlassCard(graphics, this.mainX, this.webCard3Y, this.mainW, this.webCard3H);
        graphics.text(this.font, "LIVE TAB BROADCAST", this.mainX + 9, this.webCard3Y + 6, COL_TEXT_KICKER, false);

        String pillLabel;
        int dotCol, bgCol, borderCol, txtCol;
        String headline;
        String subline;

        if (this.targetScreen.isStreamBroadcasting) {
            pillLabel = "LIVE";
            dotCol = COL_EMERALD;
            bgCol = 0x2434D399;
            borderCol = 0x6034D399;
            txtCol = 0xFFA7F3D0;
            headline = "Broadcasting live view nearby";
            subline = "Synchronized video & 3D audio.";
        } else if (isViewer) {
            pillLabel = "VIEWING";
            dotCol = COL_AMBER;
            bgCol = 0x24FBBF24;
            borderCol = 0x60FBBF24;
            txtCol = 0xFFFDE68A;
            headline = "Watching stream from " + this.targetScreen.getOwnerName();
            subline = "Audio stays adjustable in Controls.";
        } else {
            pillLabel = "STANDBY";
            dotCol = COL_TEXT_MUTED;
            bgCol = 0x28475569;
            borderCol = 0x4564748B;
            txtCol = COL_TEXT_SECONDARY;
            headline = "Standalone browser tab";
            subline = "Share synchronized video & 3D audio.";
        }

        drawPillBadge(graphics, this.mainX + this.mainW - 9, this.webCard3Y + 5, pillLabel, dotCol, bgCol, borderCol, txtCol, true);
        int innerW = this.mainW - 18;
        int textMaxW = isViewer ? innerW : (innerW - Math.min(116, innerW / 2) - 8);
        graphics.text(this.font, this.font.plainSubstrByWidth(headline, textMaxW), this.mainX + 9, this.webCard3Y + 20, COL_TEXT_BODY, false);
        if (this.webCard3H >= 48) {
            graphics.text(this.font, this.font.plainSubstrByWidth(subline, textMaxW), this.mainX + 9, this.webCard3Y + 32, COL_TEXT_MUTED, false);
        }
    }

    private void renderAppearanceTab(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        int bottomEdge = this.panelY + this.panelH - 12;

        // Left Card A: Frame Border
        drawGlassCard(graphics, this.mainX, this.appearCardAY, this.appearLeftW, 74);
        graphics.text(this.font, "FRAME BORDER", this.mainX + 8, this.appearCardAY + 8, COL_TEXT_KICKER, false);

        // Left Card B: Screen Colors
        int cardBH = bottomEdge - this.appearCardBY;
        drawGlassCard(graphics, this.mainX, this.appearCardBY, this.appearLeftW, cardBH);
        graphics.text(this.font, "SCREEN COLORS", this.mainX + 8, this.appearCardBY + 8, COL_TEXT_KICKER, false);

        drawColorTargetRow(graphics, this.borderRowY, this.borderSwatchX, "Border", this.targetScreen.borderColor, ColorTarget.BORDER, mouseX, mouseY);
        drawColorTargetRow(graphics, this.highlightRowY, this.highlightSwatchX, "Glow", this.targetScreen.highlightColor, ColorTarget.HIGHLIGHT, mouseX, mouseY);
        drawColorTargetRow(graphics, this.chromeRowY, this.chromeSwatchX, "Bar", this.targetScreen.chromeColor, ColorTarget.CHROME, mouseX, mouseY);

        // Right Card: Color Picker Studio
        int pickerH = bottomEdge - this.bodyY;
        drawGlassCard(graphics, this.appearPickerX, this.bodyY, this.appearPickerW, pickerH);
        graphics.text(this.font, "COLOR PICKER", this.appearPickerX + 8, this.bodyY + 8, COL_TEXT_KICKER, false);

        drawColorWheel(graphics, this.wheelCenterX, this.wheelCenterY, this.wheelRadius, this.wheelValue);
        drawValueSliderBar(graphics, this.valueBarX, this.valueBarY, VALUE_BAR_W, this.wheelRadius * 2);

        // Live color preview pill
        int previewY = this.wheelCenterY + this.wheelRadius + 9;
        int previewW = this.appearPickerW - 16;
        int previewX = this.appearPickerX + 8;
        int activeRgb = getColorForTarget(this.activeColorTarget) & 0x00FFFFFF;
        drawRoundedOutline(graphics, previewX - 1, previewY - 1, previewW + 2, 17, 0x55FFFFFF);
        fillRoundedRect(graphics, previewX, previewY, previewW, 15, 0xFF000000 | activeRgb);
        int textLum = (((activeRgb >>> 16) & 0xFF) * 299 + ((activeRgb >>> 8) & 0xFF) * 587 + (activeRgb & 0xFF) * 114) / 1000;
        int previewTextCol = textLum > 140 ? 0xFF0B1018 : 0xFFF8FAFC;
        graphics.centeredText(this.font, Component.literal("#" + formatHex(activeRgb)), previewX + previewW / 2, previewY + 4, previewTextCol);

        String targetCap = this.font.plainSubstrByWidth(this.activeColorTarget.displayName, previewW);
        graphics.centeredText(this.font, Component.literal(targetCap), previewX + previewW / 2, previewY + 19, COL_TEXT_MUTED);
    }

    private void drawColorTargetRow(GuiGraphicsExtractor graphics, int rowY, int swatchX, String label, int rgb, ColorTarget target, int mouseX, int mouseY) {
        boolean selected = this.activeColorTarget == target;
        boolean rowHovered = isInsideRect(mouseX, mouseY, this.colorRowX, rowY, this.colorRowW, 22);
        if (selected) {
            fillRoundedRect(graphics, this.colorRowX, rowY, this.colorRowW, 22, 0x2638BDF8);
            drawRoundedOutline(graphics, this.colorRowX, rowY, this.colorRowW, 22, 0x5538BDF8);
        } else if (rowHovered) {
            fillRoundedRect(graphics, this.colorRowX, rowY, this.colorRowW, 22, 0x16FFFFFF);
        }

        // Swatch (14x14 rounded)
        int swY = rowY + 4;
        int argb = 0xFF000000 | (rgb & 0x00FFFFFF);
        if (selected) {
            drawRoundedOutline(graphics, swatchX - 1, swY - 1, 16, 16, COL_ACCENT_CYAN);
        } else {
            drawRoundedOutline(graphics, swatchX - 1, swY - 1, 16, 16, 0x44FFFFFF);
        }
        fillRoundedRect(graphics, swatchX, swY, 14, 14, argb);

        graphics.text(
            this.font,
            label,
            swatchX + 18,
            rowY + 7,
            selected ? COL_TEXT_PRIMARY : COL_TEXT_BODY,
            false
        );
    }

    private void renderControlsTab(GuiGraphicsExtractor graphics) {
        // Card 1: Spatial 3D Audio
        int card1Y = this.bodyY;
        drawGlassCard(graphics, this.mainX, card1Y, this.mainW, 68);
        graphics.text(this.font, "SPATIAL 3D AUDIO", this.mainX + 9, card1Y + 8, COL_TEXT_KICKER, false);
        graphics.text(this.font, "Personal", this.mainX + this.mainW - 9 - this.font.width("Personal"), card1Y + 8, COL_TEXT_MUTED, false);
        graphics.text(this.font, "Volume & distance attenuation only affect your client.", this.mainX + 9, card1Y + 50, COL_TEXT_MUTED, false);

        // Card 2: Rotation & Grid Alignment
        int card2Y = this.bodyY + 76;
        int card2H = (this.panelY + this.panelH - 12) - card2Y;
        drawGlassCard(graphics, this.mainX, card2Y, this.mainW, card2H);
        graphics.text(this.font, "ROTATION & GRID ALIGNMENT", this.mainX + 9, card2Y + 8, COL_TEXT_KICKER, false);

        graphics.text(this.font, "Rot Step", this.mainX + 9, card2Y + 28, COL_TEXT_BODY, false);
        graphics.text(this.font, "Step increment when right-dragging the top handle.", this.mainX + 9, card2Y + 46, COL_TEXT_MUTED, false);
        graphics.fill(this.mainX + 9, card2Y + 58, this.mainX + this.mainW - 9, card2Y + 59, COL_DIVIDER);
        graphics.text(this.font, "Snaps screen placement cleanly to block grid subdivisions.", this.mainX + 9, card2Y + 89, COL_TEXT_MUTED, false);
    }

    private void renderMeetTab(GuiGraphicsExtractor graphics) {
        // Card 1: Virtual Call Devices
        int card1Y = this.bodyY;
        drawGlassCard(graphics, this.mainX, card1Y, this.mainW, 82);
        graphics.text(this.font, "VIRTUAL CALL DEVICES", this.mainX + 9, card1Y + 8, COL_TEXT_KICKER, false);

        // Live animated mic level meter at top-right of Card 1
        int meterW = 54;
        int meterH = 6;
        int meterX = this.mainX + this.mainW - 9 - meterW;
        int meterY = card1Y + 9;
        fillRoundedRect(graphics, meterX, meterY, meterW, meterH, 0xE6070B13);
        drawRoundedOutline(graphics, meterX, meterY, meterW, meterH, 0x3864748B);
        if (this.targetScreen.voiceMicMode != SpatialScreen.VoiceMicMode.OFF) {
            float lvl = Math.clamp(SpatialVoiceMicBridge.getLiveMicLevel(), 0.0f, 1.0f);
            int fillW = Math.round((meterW - 2) * lvl);
            if (fillW > 0) {
                int meterCol = lvl > 0.80f ? COL_AMBER : (lvl > 0.45f ? COL_EMERALD : COL_ACCENT_CYAN);
                graphics.fill(meterX + 1, meterY + 1, meterX + 1 + fillW, meterY + meterH - 1, meterCol);
            }
        }
        graphics.text(this.font, "Pick 'Simple Voice Chat' & 'SpatialWeb Screen Cam' in calls.", this.mainX + 9, card1Y + 67, COL_TEXT_MUTED, false);

        // Card 2: Screen Cam Quality & Range
        int card2Y = this.bodyY + 88;
        int card2H = (this.panelY + this.panelH - 12) - card2Y;
        drawGlassCard(graphics, this.mainX, card2Y, this.mainW, card2H);
        graphics.text(this.font, "SCREEN CAM QUALITY & RANGE", this.mainX + 9, card2Y + 8, COL_TEXT_KICKER, false);
        String camHint = this.targetScreen.camAlwaysOn
            ? "Always capturing world view in front of screen."
            : "Auto pauses capture when no players are in front.";
        graphics.text(this.font, camHint, this.mainX + 9, card2Y + 69, COL_TEXT_MUTED, false);
    }

    private void renderCallTab(GuiGraphicsExtractor graphics) {
        boolean featureOn = SpatialCallManager.isFeatureEnabled();
        UUID selfId = this.targetScreen.getId();
        var selfEntry = SpatialCallManager.getEntry(selfId);
        boolean sourceOwnerCallsOn = selfEntry == null || selfEntry.ownerCallsEnabled();
        boolean inCall = selfEntry != null && selfEntry.activeCallId() != null;
        var incomingReq = SpatialCallManager.getIncomingRequest(selfId);
        var outgoingReq = (incomingReq == null) ? SpatialCallManager.getOutgoingRequest(selfId) : null;
        boolean hasReq = incomingReq != null || outgoingReq != null;

        int card1Y = this.bodyY;
        int card1H = getCallCard1Height(hasReq, inCall);
        drawGlassCard(graphics, this.mainX, card1Y, this.mainW, card1H);
        graphics.text(this.font, "SCREEN CALLING", this.mainX + 9, card1Y + 8, COL_TEXT_KICKER, false);

        if (inCall && selfEntry.callMicEnabled() && SpatialVoiceMicBridge.isVoicechatAvailable()) {
            int meterW = 46;
            int meterH = 5;
            int meterX = this.mainX + this.mainW - 88 - meterW;
            int meterY = card1Y + 9;
            fillRoundedRect(graphics, meterX, meterY, meterW, meterH, 0xE6070B13);
            drawRoundedOutline(graphics, meterX, meterY, meterW, meterH, 0x3864748B);
            float lvl = Math.clamp(SpatialVoiceMicBridge.getLiveMicLevel(), 0.0f, 1.0f);
            int fillW = Math.round((meterW - 2) * lvl);
            if (fillW > 0) {
                int meterCol = lvl > 0.80f ? COL_AMBER : (lvl > 0.45f ? COL_EMERALD : COL_ACCENT_CYAN);
                graphics.fill(meterX + 1, meterY + 1, meterX + 1 + fillW, meterY + meterH - 1, meterCol);
            }
        }

        if (incomingReq != null) {
            String caller = incomingReq.callerOwnerName() != null ? incomingReq.callerOwnerName() : "Player";
            String msg = "Incoming call from " + caller + "'s Screen";
            graphics.text(this.font, this.font.plainSubstrByWidth(msg, this.mainW - 96), this.mainX + 9, card1Y + 17, 0xFF7DD3FC, false);
        } else if (outgoingReq != null && !inCall) {
            String target = outgoingReq.targetOwnerName() != null ? outgoingReq.targetOwnerName() : "Player";
            String msg = "Ringing " + target + "'s Screen...";
            graphics.text(this.font, this.font.plainSubstrByWidth(msg, this.mainW - 96), this.mainX + 9, card1Y + 32, 0xFFA7F3D0, false);
        } else if (!inCall) {
            String hint;
            if (!featureOn) {
                hint = "Calls OFF — your screens are locked from calls. Turn ON to call.";
            } else if (!sourceOwnerCallsOn) {
                hint = this.targetScreen.getOwnerName() + " has Screen Calling turned OFF.";
            } else {
                hint = "Calls ON — your screens can receive calls. Call any enabled screen.";
            }
            graphics.text(this.font, this.font.plainSubstrByWidth(hint, this.mainW - 18), this.mainX + 9, card1Y + 20, COL_TEXT_MUTED, false);
        }

        int card2Y = this.bodyY + card1H + 6;
        int bottomEdge = this.panelY + this.panelH - 12;
        int card2H = bottomEdge - card2Y;
        drawGlassCard(graphics, this.mainX, card2Y, this.mainW, card2H);

        var entries = getFilteredCallEntries();
        graphics.text(this.font, "WORLD / SERVER SCREENS", this.mainX + 9, card2Y + 8, COL_TEXT_KICKER, false);
        String countText = entries.size() + (entries.size() == 1 ? " screen" : " screens");
        int countRightPad = (entries.size() > Math.max(2, (card2H - 26) / 26)) ? 44 : 10;
        graphics.text(this.font, countText, this.mainX + this.mainW - countRightPad - this.font.width(countText), card2Y + 8, COL_TEXT_MUTED, false);

        if (entries.isEmpty()) {
            graphics.centeredText(
                this.font,
                Component.literal("No other screens found on this world or server."),
                this.mainX + this.mainW / 2,
                card2Y + Math.max(30, card2H / 2 - 4),
                COL_TEXT_MUTED
            );
            return;
        }

        int innerX = this.mainX + 9;
        int innerW = this.mainW - 18;
        int listStartY = card2Y + 22;
        int maxRows = Math.max(2, (card2H - 26) / 26);
        int end = Math.min(entries.size(), this.callListScroll + maxRows);

        Minecraft mc = Minecraft.getInstance();
        String playerDim = (mc != null && mc.level != null) ? mc.level.dimension().identifier().toString() : "";
        double px = (mc != null && mc.player != null) ? mc.player.getX() : this.targetScreen.position.x;
        double py = (mc != null && mc.player != null) ? mc.player.getY() : this.targetScreen.position.y;
        double pz = (mc != null && mc.player != null) ? mc.player.getZ() : this.targetScreen.position.z;

        for (int i = this.callListScroll; i < end; i++) {
            var e = entries.get(i);
            int rowY = listStartY + (i - this.callListScroll) * 26;
            boolean sameCall = selfEntry != null && selfEntry.activeCallId() != null && selfEntry.activeCallId().equals(e.activeCallId());
            boolean targetInCall = e.activeCallId() != null;
            boolean targetCallsOn = e.ownerCallsEnabled();

            fillRoundedRect(graphics, innerX, rowY, innerW, 22, sameCall ? 0x2434D399 : 0x80070B13);
            drawRoundedOutline(graphics, innerX, rowY, innerW, 22, sameCall ? 0x6034D399 : (targetInCall ? 0x4538BDF8 : 0x26475569));

            int dotCol = targetInCall
                ? COL_EMERALD
                : (!targetCallsOn ? COL_TEXT_MUTED : (playerDim.equals(e.dimension()) ? COL_ACCENT_CYAN : COL_AMBER));
            graphics.fill(innerX + 6, rowY + 6, innerX + 9, rowY + 9, dotCol);

            String owner = e.ownerName() != null ? e.ownerName() : "Player";
            String nameLabel = owner + "'s Screen";
            int maxNameW = Math.max(40, innerW - 72);
            graphics.text(this.font, this.font.plainSubstrByWidth(nameLabel, maxNameW), innerX + 13, rowY + 3, COL_TEXT_PRIMARY, false);

            String shortDim = formatShortDim(e.dimension());
            String subInfo;
            if (targetInCall) {
                int count = SpatialCallManager.getCallParticipantCount(e.activeCallId());
                subInfo = (sameCall ? "In your call (" : "Ongoing call (") + count + ") • " + shortDim;
            } else if (!targetCallsOn) {
                subInfo = "Calls off • " + shortDim;
            } else if (playerDim.equals(e.dimension())) {
                double dist = Math.sqrt((e.x() - px) * (e.x() - px) + (e.y() - py) * (e.y() - py) + (e.z() - pz) * (e.z() - pz));
                subInfo = shortDim + " • " + Math.round(dist) + "m (" + Math.round(e.x()) + ", " + Math.round(e.z()) + ")";
            } else {
                subInfo = shortDim + " (" + Math.round(e.x()) + ", " + Math.round(e.z()) + ")";
            }
            graphics.text(this.font, this.font.plainSubstrByWidth(subInfo, maxNameW), innerX + 13, rowY + 12, targetInCall ? 0xFFA7F3D0 : COL_TEXT_MUTED, false);
        }
    }

    private static String formatShortDim(String dim) {
        if (dim == null || dim.isBlank()) return "World";
        if (dim.endsWith("overworld")) return "Overworld";
        if (dim.endsWith("the_nether")) return "Nether";
        if (dim.endsWith("the_end")) return "End";
        int colon = dim.indexOf(':');
        return colon >= 0 && colon + 1 < dim.length() ? dim.substring(colon + 1) : dim;
    }

    private void drawColorWheel(GuiGraphicsExtractor graphics, int cx, int cy, int radius, float value) {
        int rSq = radius * radius;
        int outerSq = (radius + 1) * (radius + 1);
        int step = 2;

        for (int dy = -radius - 1; dy <= radius + 1; dy += step) {
            for (int dx = -radius - 1; dx <= radius + 1; dx += step) {
                int d2 = dx * dx + dy * dy;
                if (d2 > rSq && d2 <= outerSq) {
                    graphics.fill(cx + dx, cy + dy, cx + dx + step, cy + dy + step, 0x5594A3B8);
                } else if (d2 <= rSq) {
                    float sat = Math.min(1.0f, (float) Math.sqrt(d2) / (float) radius);
                    float hue = (float) ((Math.atan2(dy, dx) / (Math.PI * 2.0)) + 1.0) % 1.0f;
                    int rgb = Color.HSBtoRGB(hue, sat, value);
                    graphics.fill(cx + dx, cy + dy, cx + dx + step, cy + dy + step, 0xFF000000 | (rgb & 0x00FFFFFF));
                }
            }
        }

        double angle = this.wheelHue * Math.PI * 2.0;
        double dist = this.wheelSaturation * radius;
        int selX = (int) Math.round(cx + Math.cos(angle) * dist);
        int selY = (int) Math.round(cy + Math.sin(angle) * dist);
        int curRgb = Color.HSBtoRGB(this.wheelHue, this.wheelSaturation, value) & 0x00FFFFFF;
        graphics.fill(selX - 4, selY - 4, selX + 5, selY + 5, 0xFF070B12);
        graphics.fill(selX - 3, selY - 3, selX + 4, selY + 4, 0xFFF8FAFC);
        graphics.fill(selX - 2, selY - 2, selX + 3, selY + 3, 0xFF000000 | curRgb);
    }

    private void drawValueSliderBar(GuiGraphicsExtractor graphics, int x, int y, int w, int h) {
        int fullBrightRgb = Color.HSBtoRGB(this.wheelHue, this.wheelSaturation, 1.0f) & 0x00FFFFFF;
        drawRoundedOutline(graphics, x - 1, y - 1, w + 2, h + 2, 0x5594A3B8);
        graphics.fillGradient(x, y, x + w, y + h, 0xFF000000 | fullBrightRgb, 0xFF000000);

        int knobY = Math.clamp(y + Math.round((1.0f - this.wheelValue) * h), y, y + h);
        graphics.fill(x - 2, knobY - 2, x + w + 2, knobY + 2, 0xFF070B12);
        graphics.fill(x - 1, knobY - 1, x + w + 1, knobY + 1, 0xFFF8FAFC);
    }

    // --- Drawing primitives ---

    private static void drawModalShell(GuiGraphicsExtractor graphics, int x, int y, int w, int h) {
        // Multi-layer soft drop shadow
        graphics.fill(x - 5, y - 4, x + w + 5, y + h + 6, 0x16000000);
        graphics.fill(x - 3, y - 2, x + w + 3, y + h + 4, 0x26000000);
        graphics.fill(x - 1, y - 1, x + w + 1, y + h + 2, 0x40000000);

        // Frosted dark gradient body
        fillRoundedGradient(graphics, x, y, w, h, COL_SHELL_TOP, COL_SHELL_BOT);

        // Top 2px cyan -> violet accent bar
        int segments = 16;
        int segStartX = x + 2;
        int segTotalW = Math.max(1, w - 4);
        for (int i = 0; i < segments; i++) {
            int sx1 = segStartX + (segTotalW * i) / segments;
            int sx2 = segStartX + (segTotalW * (i + 1)) / segments;
            float t = (i + 0.5f) / segments;
            int barCol = lerpColor(COL_ACCENT_CYAN, COL_ACCENT_VIOLET, t);
            graphics.fill(sx1, y + 1, sx2, y + 3, barCol);
        }

        // Subtle glass rim
        drawRoundedOutline(graphics, x, y, w, h, COL_SHELL_BORDER);
    }

    private static void drawGlassCard(GuiGraphicsExtractor graphics, int x, int y, int w, int h) {
        fillRoundedGradient(graphics, x, y, w, h, COL_CARD_TOP, COL_CARD_BOT);
        graphics.fill(x + 2, y + 1, x + w - 2, y + 2, 0x12FFFFFF);
        drawRoundedOutline(graphics, x, y, w, h, COL_CARD_BORDER);
    }

    private static void drawInputWell(GuiGraphicsExtractor graphics, int x, int y, int w, int h, boolean focused, boolean hovered, boolean editable) {
        if (focused && editable) {
            drawRoundedOutline(graphics, x - 1, y - 1, w + 2, h + 2, 0x3038BDF8);
        }
        fillRoundedRect(graphics, x, y, w, h, editable ? 0xE6070B13 : 0xAA090E17);
        int border = !editable ? 0x26475569 : (focused ? 0xE038BDF8 : (hovered ? 0x7064748B : 0x42475569));
        drawRoundedOutline(graphics, x, y, w, h, border);
    }

    private void drawPillBadge(GuiGraphicsExtractor graphics, int anchorX, int y, String text, int dotCol, int bgCol, int borderCol, int textCol, boolean rightAligned) {
        int textW = this.font.width(text);
        int pillW = textW + 17;
        int pillH = 12;
        int px = rightAligned ? (anchorX - pillW) : anchorX;

        fillRoundedRect(graphics, px, y, pillW, pillH, bgCol);
        drawRoundedOutline(graphics, px, y, pillW, pillH, borderCol);
        graphics.fill(px + 5, y + 4, px + 8, y + 7, dotCol);
        graphics.text(this.font, text, px + 11, y + 2, textCol, false);
    }

    private static void drawBrandMark(GuiGraphicsExtractor graphics, int x, int y) {
        graphics.fill(x + 3, y, x + 4, y + 7, COL_ACCENT_CYAN);
        graphics.fill(x + 2, y + 1, x + 5, y + 6, COL_ACCENT_CYAN);
        graphics.fill(x + 1, y + 2, x + 6, y + 5, COL_ACCENT_VIOLET);
        graphics.fill(x, y + 3, x + 7, y + 4, 0xFF7DD3FC);
        graphics.fill(x + 3, y + 3, x + 4, y + 4, 0xFFFFFFFF);
    }

    private static void fillRoundedRect(GuiGraphicsExtractor graphics, int x, int y, int w, int h, int color) {
        if (w <= 2 || h <= 2) {
            graphics.fill(x, y, x + w, y + h, color);
            return;
        }
        graphics.fill(x + 1, y, x + w - 1, y + h, color);
        graphics.fill(x, y + 1, x + 1, y + h - 1, color);
        graphics.fill(x + w - 1, y + 1, x + w, y + h - 1, color);
    }

    private static void fillRoundedGradient(GuiGraphicsExtractor graphics, int x, int y, int w, int h, int topColor, int botColor) {
        if (w <= 2 || h <= 2) {
            graphics.fillGradient(x, y, x + w, y + h, topColor, botColor);
            return;
        }
        graphics.fillGradient(x + 1, y, x + w - 1, y + h, topColor, botColor);
        graphics.fillGradient(x, y + 1, x + 1, y + h - 1, topColor, botColor);
        graphics.fillGradient(x + w - 1, y + 1, x + w, y + h - 1, topColor, botColor);
    }

    private static void fillRoundedLeftRect(GuiGraphicsExtractor graphics, int x, int y, int w, int h, int topColor, int botColor) {
        if (w <= 2 || h <= 2) {
            graphics.fillGradient(x, y, x + w, y + h, topColor, botColor);
            return;
        }
        graphics.fillGradient(x + 1, y, x + w, y + h, topColor, botColor);
        graphics.fillGradient(x, y + 1, x + 1, y + h - 1, topColor, botColor);
    }

    private static void drawRoundedOutline(GuiGraphicsExtractor graphics, int x, int y, int w, int h, int color) {
        if (w < 4 || h < 4) {
            graphics.outline(x, y, w, h, color);
            return;
        }
        graphics.fill(x + 1, y, x + w - 1, y + 1, color);
        graphics.fill(x + 1, y + h - 1, x + w - 1, y + h, color);
        graphics.fill(x, y + 1, x + 1, y + h - 1, color);
        graphics.fill(x + w - 1, y + 1, x + w, y + h - 1, color);
    }

    private static void drawVectorIcon(GuiGraphicsExtractor graphics, IconType icon, int ix, int iy, int col) {
        switch (icon) {
            case NONE -> {}
            case WEB -> {
                graphics.outline(ix, iy, 7, 7, col);
                graphics.fill(ix + 1, iy + 2, ix + 6, iy + 3, col);
                graphics.fill(ix + 1, iy + 1, ix + 2, iy + 2, COL_ACCENT_CYAN);
            }
            case STYLE -> {
                graphics.fill(ix + 3, iy, ix + 4, iy + 7, col);
                graphics.fill(ix + 2, iy + 1, ix + 5, iy + 6, col);
                graphics.fill(ix + 1, iy + 2, ix + 6, iy + 5, col);
                graphics.fill(ix, iy + 3, ix + 7, iy + 4, col);
            }
            case CONTROLS -> {
                graphics.fill(ix, iy + 1, ix + 7, iy + 2, col);
                graphics.fill(ix + 2, iy, ix + 4, iy + 3, col);
                graphics.fill(ix, iy + 5, ix + 7, iy + 6, col);
                graphics.fill(ix + 4, iy + 4, ix + 6, iy + 7, col);
            }
            case MEET -> {
                graphics.fill(ix, iy + 1, ix + 5, iy + 6, col);
                graphics.fill(ix + 5, iy + 2, ix + 7, iy + 5, col);
            }
            case CALL -> {
                graphics.fill(ix + 1, iy + 4, ix + 2, iy + 6, col);
                graphics.fill(ix + 3, iy + 2, ix + 4, iy + 6, col);
                graphics.fill(ix + 5, iy + 1, ix + 6, iy + 6, COL_EMERALD);
            }
            case LOCK -> {
                graphics.fill(ix + 2, iy, ix + 5, iy + 1, col);
                graphics.fill(ix + 1, iy + 1, ix + 2, iy + 3, col);
                graphics.fill(ix + 5, iy + 1, ix + 6, iy + 3, col);
                graphics.fill(ix + 1, iy + 3, ix + 6, iy + 7, col);
            }
            case UNLOCK -> {
                graphics.fill(ix + 2, iy, ix + 5, iy + 1, col);
                graphics.fill(ix + 1, iy + 1, ix + 2, iy + 3, col);
                graphics.fill(ix + 1, iy + 3, ix + 6, iy + 7, col);
            }
            case LIVE -> {
                graphics.fill(ix + 2, iy + 1, ix + 5, iy + 6, col);
                graphics.fill(ix + 1, iy + 2, ix + 6, iy + 5, col);
            }
            case STOP -> graphics.fill(ix + 1, iy + 1, ix + 6, iy + 6, col);
            case BACK -> {
                graphics.fill(ix + 4, iy + 1, ix + 5, iy + 6, col);
                graphics.fill(ix + 3, iy + 2, ix + 4, iy + 5, col);
                graphics.fill(ix + 2, iy + 3, ix + 3, iy + 4, col);
            }
            case FORWARD -> {
                graphics.fill(ix + 2, iy + 1, ix + 3, iy + 6, col);
                graphics.fill(ix + 3, iy + 2, ix + 4, iy + 5, col);
                graphics.fill(ix + 4, iy + 3, ix + 5, iy + 4, col);
            }
            case RELOAD -> {
                graphics.fill(ix + 2, iy + 1, ix + 5, iy + 2, col);
                graphics.fill(ix + 1, iy + 2, ix + 2, iy + 5, col);
                graphics.fill(ix + 2, iy + 5, ix + 5, iy + 6, col);
                graphics.fill(ix + 5, iy + 1, ix + 6, iy + 3, col);
            }
            case RESET -> {
                graphics.fill(ix + 2, iy + 1, ix + 6, iy + 2, col);
                graphics.fill(ix + 1, iy + 2, ix + 3, iy + 4, col);
                graphics.fill(ix + 5, iy + 2, ix + 6, iy + 5, col);
                graphics.fill(ix + 2, iy + 5, ix + 5, iy + 6, col);
            }
        }
    }

    private static int lerpColor(int c1, int c2, float t) {
        t = Math.clamp(t, 0.0f, 1.0f);
        int a1 = (c1 >>> 24) & 0xFF, r1 = (c1 >>> 16) & 0xFF, g1 = (c1 >>> 8) & 0xFF, b1 = c1 & 0xFF;
        int a2 = (c2 >>> 24) & 0xFF, r2 = (c2 >>> 16) & 0xFF, g2 = (c2 >>> 8) & 0xFF, b2 = c2 & 0xFF;
        int a = Math.round(a1 + (a2 - a1) * t);
        int r = Math.round(r1 + (r2 - r1) * t);
        int g = Math.round(g1 + (g2 - g1) * t);
        int b = Math.round(b1 + (b2 - b1) * t);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    // --- Custom Glass Widgets ---

    private class GlassButton extends AbstractButton {
        private ButtonStyle style;
        private IconType icon;
        private final boolean leftAligned;
        private final Runnable onPressAction;
        private float hoverAnim = 0.0f;

        GlassButton(int x, int y, int width, int height, Component message, ButtonStyle style, IconType icon, boolean leftAligned, Runnable onPressAction) {
            super(x, y, width, height, message);
            this.style = style;
            this.icon = icon;
            this.leftAligned = leftAligned;
            this.onPressAction = onPressAction;
        }

        void setStyle(ButtonStyle style) {
            this.style = style;
        }

        @SuppressWarnings("unused")
        void setIcon(IconType icon) {
            this.icon = icon;
        }

        @Override
        public void onPress(InputWithModifiers input) {
            if (this.onPressAction != null) {
                this.onPressAction.run();
            }
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            this.defaultButtonNarrationText(output);
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor graphics) {
            int x = this.getX();
            int y = this.getY();
            int w = this.getWidth();
            int h = this.getHeight();
            boolean hovered = this.isHovered() && this.isActive();
            this.hoverAnim += ((hovered ? 1.0f : 0.0f) - this.hoverAnim) * 0.28f;

            int idleTop, idleBot, hovTop, hovBot, borderIdle, borderHov, textCol, iconCol;

            switch (this.style) {
                case PRIMARY -> {
                    idleTop = 0xD80EA5E9; idleBot = 0xD80284C7;
                    hovTop = 0xEE38BDF8; hovBot = 0xEE0EA5E9;
                    borderIdle = 0x707DD3FC; borderHov = 0xCCBAE6FD;
                    textCol = 0xFFF8FAFC; iconCol = 0xFFF8FAFC;
                }
                case SUCCESS -> {
                    idleTop = 0x6010B981; idleBot = 0x60059669;
                    hovTop = 0x8510B981; hovBot = 0x85047857;
                    borderIdle = 0x6534D399; borderHov = 0xBB6EE7B7;
                    textCol = 0xFFD1FAE5; iconCol = 0xFF34D399;
                }
                case DANGER -> {
                    idleTop = 0x60EF4444; idleBot = 0x60DC2626;
                    hovTop = 0x85EF4444; hovBot = 0x85B91C1C;
                    borderIdle = 0x65F87171; borderHov = 0xBBFCA5A5;
                    textCol = 0xFFFEE2E2; iconCol = 0xFFF87171;
                }
                case AMBER -> {
                    idleTop = 0x55F59E0B; idleBot = 0x55D97706;
                    hovTop = 0x7CF59E0B; hovBot = 0x7CB45309;
                    borderIdle = 0x65FBBF24; borderHov = 0xBBFDE68A;
                    textCol = 0xFFFEF3C7; iconCol = 0xFFFBBF24;
                }
                case SUBTLE -> {
                    idleTop = 0xAA162032; idleBot = 0xAA111827;
                    hovTop = 0xCC1E293B; hovBot = 0xCC162032;
                    borderIdle = 0x3564748B; borderHov = 0x7094A3B8;
                    textCol = 0xFFCBD5E1; iconCol = 0xFF94A3B8;
                }
                case SIDEBAR_ACTIVE -> {
                    idleTop = 0x3438BDF8; idleBot = 0x260EA5E9;
                    hovTop = 0x4238BDF8; hovBot = 0x300EA5E9;
                    borderIdle = 0x6538BDF8; borderHov = 0x957DD3FC;
                    textCol = 0xFFF8FAFC; iconCol = COL_ACCENT_CYAN;
                }
                case SIDEBAR_IDLE -> {
                    idleTop = 0x00000000; idleBot = 0x00000000;
                    hovTop = 0x20FFFFFF; hovBot = 0x16FFFFFF;
                    borderIdle = 0x00000000; borderHov = 0x2894A3B8;
                    textCol = 0xFF94A3B8; iconCol = 0xFF64748B;
                }
                case SEGMENT_ACTIVE -> {
                    idleTop = 0x4838BDF8; idleBot = 0x3C0EA5E9;
                    hovTop = 0x5838BDF8; hovBot = 0x480EA5E9;
                    borderIdle = 0x8038BDF8; borderHov = 0xBB7DD3FC;
                    textCol = 0xFFF8FAFC; iconCol = 0xFFF8FAFC;
                }
                case SEGMENT_IDLE -> {
                    idleTop = 0x800B111C; idleBot = 0x80080D16;
                    hovTop = 0xAA162032; hovBot = 0xAA111827;
                    borderIdle = 0x28475569; borderHov = 0x6064748B;
                    textCol = 0xFF94A3B8; iconCol = 0xFF94A3B8;
                }
                default -> {
                    idleTop = 0xCC1B2538; idleBot = 0xCC141C2B;
                    hovTop = 0xE224324B; hovBot = 0xE21B2538;
                    borderIdle = 0x4864748B; borderHov = 0x9038BDF8;
                    textCol = 0xFFE2E8F0; iconCol = 0xFFCBD5E1;
                }
            }

            if (!this.isActive()) {
                fillRoundedRect(graphics, x, y, w, h, 0x600B111C);
                drawRoundedOutline(graphics, x, y, w, h, 0x22475569);
                textCol = COL_TEXT_MUTED;
                iconCol = COL_TEXT_MUTED;
            } else {
                int topCol = lerpColor(idleTop, hovTop, this.hoverAnim);
                int botCol = lerpColor(idleBot, hovBot, this.hoverAnim);
                int borderCol = lerpColor(borderIdle, borderHov, this.hoverAnim);
                if ((topCol >>> 24) > 0 || (botCol >>> 24) > 0) {
                    fillRoundedGradient(graphics, x, y, w, h, topCol, botCol);
                }
                if (this.style != ButtonStyle.SIDEBAR_IDLE && this.style != ButtonStyle.SEGMENT_IDLE) {
                    graphics.fill(x + 2, y + 1, x + w - 2, y + 2, 0x16FFFFFF);
                }
                if ((borderCol >>> 24) > 0) {
                    drawRoundedOutline(graphics, x, y, w, h, borderCol);
                }
                if (this.style == ButtonStyle.SIDEBAR_ACTIVE) {
                    graphics.fill(x, y + 4, x + 2, y + h - 4, COL_ACCENT_CYAN);
                }
            }

            String labelStr = this.getMessage().getString();
            boolean hasIcon = this.icon != IconType.NONE;
            boolean hasText = labelStr != null && !labelStr.isEmpty();
            int textY = y + (h - 8) / 2;

            if (this.leftAligned) {
                int cursorX = x + 8;
                if (hasIcon) {
                    drawVectorIcon(graphics, this.icon, cursorX, y + (h - 7) / 2, iconCol);
                    cursorX += 11;
                }
                if (hasText) {
                    int maxTextW = Math.max(8, x + w - 6 - cursorX);
                    String drawStr = font.plainSubstrByWidth(labelStr, maxTextW);
                    graphics.text(font, drawStr, cursorX, textY, textCol, false);
                }
            } else {
                int availW = Math.max(8, w - 8);
                if (hasIcon && hasText) {
                    int maxTextW = Math.max(8, availW - 11);
                    String drawStr = font.plainSubstrByWidth(labelStr, maxTextW);
                    int totalW = 11 + font.width(drawStr);
                    int startX = x + (w - totalW) / 2;
                    drawVectorIcon(graphics, this.icon, startX, y + (h - 7) / 2, iconCol);
                    graphics.text(font, drawStr, startX + 11, textY, textCol, false);
                } else if (hasIcon) {
                    drawVectorIcon(graphics, this.icon, x + (w - 7) / 2, y + (h - 7) / 2, iconCol);
                } else if (hasText) {
                    String drawStr = font.plainSubstrByWidth(labelStr, availW);
                    int tw = font.width(drawStr);
                    graphics.text(font, drawStr, x + (w - tw) / 2, textY, textCol, false);
                }
            }
        }
    }

    private class GlassSlider extends AbstractSliderButton {
        private final String label;
        private final DoubleFunction<String> valueFormatter;
        private final DoubleConsumer onApply;
        private float hoverAnim = 0.0f;

        GlassSlider(int x, int y, int width, int height, String label, double initialValue, DoubleFunction<String> valueFormatter, DoubleConsumer onApply) {
            super(x, y, width, height, Component.empty(), Math.clamp(initialValue, 0.0, 1.0));
            this.label = label;
            this.valueFormatter = valueFormatter;
            this.onApply = onApply;
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            String formatted = (this.valueFormatter != null) ? this.valueFormatter.apply(this.value) : "";
            setMessage(Component.literal(this.label + ": " + formatted));
        }

        @Override
        protected void applyValue() {
            if (this.onApply != null) {
                this.onApply.accept(this.value);
            }
        }

        @Override
        public void extractWidgetRenderState(GuiGraphicsExtractor graphics) {
            int x = this.getX();
            int y = this.getY();
            int w = this.getWidth();
            int h = this.getHeight();
            boolean hovered = (this.isHovered() || this.isFocused()) && this.isActive();
            this.hoverAnim += ((hovered ? 1.0f : 0.0f) - this.hoverAnim) * 0.28f;

            int bgCol = lerpColor(0xC80C1420, 0xDC111C2D, this.hoverAnim);
            int borderCol = this.isActive()
                ? lerpColor(0x3864748B, 0x9038BDF8, this.hoverAnim)
                : 0x24475569;

            fillRoundedRect(graphics, x, y, w, h, bgCol);
            drawRoundedOutline(graphics, x, y, w, h, borderCol);

            String valStr = (this.valueFormatter != null) ? this.valueFormatter.apply(this.value) : "";
            int labelCol = this.isActive() ? COL_TEXT_BODY : COL_TEXT_MUTED;
            int valCol = this.isActive() ? COL_TEXT_KICKER : COL_TEXT_MUTED;

            int labelY = y + 3;
            int valW = font.width(valStr);
            int maxLabelW = Math.max(12, w - 16 - valW);
            String clippedLabel = font.plainSubstrByWidth(this.label, maxLabelW);
            graphics.text(font, clippedLabel, x + 6, labelY, labelCol, false);
            graphics.text(font, valStr, x + w - 6 - valW, labelY, valCol, false);

            // Track & progress bar
            int trackX = x + 6;
            int trackW = Math.max(8, w - 12);
            int trackY = y + h - 5;
            int trackH = 3;
            graphics.fill(trackX, trackY, trackX + trackW, trackY + trackH, 0xFF1E293B);

            double clamped = Math.clamp(this.value, 0.0, 1.0);
            int fillW = (int) Math.round(trackW * clamped);
            if (fillW > 0) {
                int fillLeft = this.isActive() ? COL_ACCENT_CYAN : 0xFF475569;
                int fillRight = this.isActive() ? 0xFF0EA5E9 : 0xFF475569;
                graphics.fillGradient(trackX, trackY, trackX + fillW, trackY + trackH, fillLeft, fillRight);
            }

            // Pill thumb
            int thumbX = trackX + Math.clamp(fillW, 2, Math.max(2, trackW - 2));
            if (hovered && this.isActive()) {
                graphics.fill(thumbX - 3, trackY - 3, thumbX + 3, trackY + trackH + 3, 0x3538BDF8);
            }
            graphics.fill(thumbX - 2, trackY - 2, thumbX + 2, trackY + trackH + 2, this.isActive() ? 0xFFF8FAFC : 0xFF64748B);

            this.handleCursor(graphics);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        Minecraft.getInstance().gui.setScreen(null);
        SpatialSessionManager.markDirty();
        if (this.targetScreen != null && !isAudioOnly() && this.targetScreen.canLocalPlayerModify()) {
            com.example.spatialweb.network.SpatialClientNetworking.sendUpdateTransform(this.targetScreen);
            com.example.spatialweb.network.SpatialClientNetworking.sendUpdateCustomization(this.targetScreen);
        }
    }
}
