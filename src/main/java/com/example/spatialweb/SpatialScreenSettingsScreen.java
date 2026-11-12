package com.example.spatialweb;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.awt.Color;
import java.util.Locale;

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

    private final SpatialScreen targetScreen;
    private EditBox urlBox;
    private EditBox rotStepBox;
    private EditBox gridSizeBox;
    private EditBox borderHexBox;
    private EditBox highlightHexBox;
    private EditBox chromeHexBox;
    private Button borderToggleBtn;
    private Button gridSnapToggleBtn;
    private Button rotStepPresetBtn;
    private Button gridSizePresetBtn;
    private Button borderPresetBtn;
    private Button highlightPresetBtn;
    private Button chromePresetBtn;
    private Button targetBorderTabBtn;
    private Button targetHighlightTabBtn;
    private Button targetChromeTabBtn;

    private static final int MAX_PANEL_WIDTH = 418;
    private static final int MAX_PANEL_HEIGHT = 232;
    private static final int LEFT_COL_WIDTH = 262;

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

    private int panelX, panelY, panelW, panelH;
    private int urlRowY, audioRowY, snapRowY, borderRowSettingsY, colorsStartY;
    private int borderSwatchX, borderSwatchY;
    private int highlightSwatchX, highlightSwatchY;
    private int chromeSwatchX, chromeSwatchY;

    // Interactive HSV Color Wheel state
    private ColorTarget activeColorTarget = ColorTarget.BORDER;
    private float wheelHue = 0.0f;        // [0, 1]
    private float wheelSaturation = 0.0f; // [0, 1]
    private float wheelValue = 1.0f;      // [0, 1]
    private boolean draggingWheel = false;
    private boolean draggingValueBar = false;
    private boolean suppressHexResponder = false;
    private boolean suppressStepResponder = false;

    private int wheelCenterX, wheelCenterY;
    private static final int WHEEL_RADIUS = 40;
    private int valueBarX, valueBarY;
    private static final int VALUE_BAR_W = 12;
    private static final int VALUE_BAR_H = WHEEL_RADIUS * 2;

    public SpatialScreenSettingsScreen(SpatialScreen targetScreen) {
        super(Component.literal("Spatial Screen Settings"));
        this.targetScreen = targetScreen;
        syncWheelFromTarget(this.activeColorTarget);
    }

    public boolean isAudioOnly() {
        return this.targetScreen != null && (this.targetScreen.isLocked || !this.targetScreen.canLocalPlayerModify());
    }

    @Override
    protected void init() {
        if (isAudioOnly()) {
            initAudioOnly();
        } else {
            initFullSettings();
        }
    }

    private void initAudioOnly() {
        this.panelW = 270;
        this.panelH = 142;
        this.panelX = Math.max(4, (this.width - this.panelW) / 2);
        this.panelY = Math.max(4, (this.height - this.panelH) / 2);

        int innerX = this.panelX + 8;
        int innerY = this.panelY + 20;
        int innerW = this.panelW - 16;
        int innerH = this.panelH - 28;

        int sliderX = innerX + 8;
        int sliderW = innerW - 16;
        int volY = innerY + 36;
        int distY = innerY + 58;

        // 1. Volume slider (0% to 100%)
        this.addRenderableWidget(new AbstractSliderButton(
            sliderX,
            volY,
            sliderW,
            16,
            Component.empty(),
            Math.clamp(this.targetScreen.screenVolume, 0.0f, 1.0f)
        ) {
            {
                updateMessage();
            }

            @Override
            protected void updateMessage() {
                int pct = (int) Math.round(this.value * 100.0);
                setMessage(Component.literal("Volume: " + pct + "%"));
            }

            @Override
            protected void applyValue() {
                targetScreen.screenVolume = (float) this.value;
                targetScreen.forceSpatialAudioSync();
            }
        });

        // 2. Fade Distance slider (4m to 48m)
        double initialDistNorm = Math.clamp((this.targetScreen.audioMaxDistance - 4.0f) / 44.0f, 0.0f, 1.0f);
        this.addRenderableWidget(new AbstractSliderButton(
            sliderX,
            distY,
            sliderW,
            16,
            Component.empty(),
            initialDistNorm
        ) {
            {
                updateMessage();
            }

            @Override
            protected void updateMessage() {
                int blocks = (int) Math.round(4.0 + this.value * 44.0);
                setMessage(Component.literal("Fade Dist: " + blocks + "m"));
            }

            @Override
            protected void applyValue() {
                targetScreen.audioMaxDistance = (float) (4.0 + this.value * 44.0);
                targetScreen.forceSpatialAudioSync();
            }
        });

        // 3. Action Buttons
        int btnY = innerY + 82;
        boolean canLock = this.targetScreen.canLocalPlayerLock();
        if (canLock) {
            int halfW = (sliderW - 4) / 2;
            this.addRenderableWidget(
                Button.builder(Component.literal("🔓 Unlock"), btn -> {
                    targetScreen.setLocked(false);
                    if (com.example.spatialweb.network.SpatialClientNetworking.isServerAvailable()) {
                        com.example.spatialweb.network.SpatialClientNetworking.sendToggleLock(targetScreen.getId(), false);
                    } else {
                        SpatialSessionManager.markDirty();
                    }
                    Minecraft mc = Minecraft.getInstance();
                    if (mc.player != null) {
                        mc.player.playSound(net.minecraft.sounds.SoundEvents.IRON_TRAPDOOR_OPEN, 1.0f, 1.5f);
                        mc.player.sendOverlayMessage(net.minecraft.network.chat.Component.literal("§a[SpatialWeb] §fScreen Unlocked"));
                    }
                    this.clearWidgets();
                    this.init();
                }).bounds(sliderX, btnY, halfW, 16).build()
            );

            this.addRenderableWidget(
                Button.builder(Component.literal("Done"), btn -> this.onClose())
                    .bounds(sliderX + halfW + 4, btnY, halfW, 16)
                    .build()
            );
        } else {
            int doneW = 100;
            this.addRenderableWidget(
                Button.builder(Component.literal("Done"), btn -> this.onClose())
                    .bounds(sliderX + (sliderW - doneW) / 2, btnY, doneW, 16)
                    .build()
            );
        }
    }

    private void initFullSettings() {
        this.panelW = Math.min(MAX_PANEL_WIDTH, Math.max(320, this.width - 8));
        this.panelH = Math.min(MAX_PANEL_HEIGHT, Math.max(200, this.height - 6));
        this.panelX = Math.max(4, (this.width - this.panelW) / 2);
        this.panelY = Math.max(3, (this.height - this.panelH) / 2);

        int contentX = this.panelX + 10;
        int contentW = Math.min(LEFT_COL_WIDTH, this.panelW - 150);

        // 1. Website Link / Address input box + "Go" button
        this.urlRowY = this.panelY + 22;
        int goBtnW = 34;
        this.urlBox = new EditBox(
            this.font,
            contentX,
            this.urlRowY,
            contentW - goBtnW - 4,
            16,
            Component.literal("Website URL")
        );
        this.urlBox.setMaxLength(2048);
        this.urlBox.setValue(this.targetScreen.getCurrentUrl());
        this.urlBox.moveCursorToEnd(false);
        this.urlBox.setHighlightPos(0);
        this.addRenderableWidget(this.urlBox);

        this.addRenderableWidget(
            Button.builder(Component.literal("Go"), btn -> applyUrlAndClose())
                .bounds(contentX + contentW - goBtnW, this.urlRowY, goBtnW, 16)
                .build()
        );

        // 2. Quick browser navigation bar (< Back, Forward >, Reload, Google)
        int navY = this.urlRowY + 18;
        int navGap = 3;
        int navBtnW = (contentW - navGap * 3) / 4;
        this.addRenderableWidget(
            Button.builder(Component.literal("< Back"), btn -> {
                SpatialBrowserKeyBridge.goBack(this.targetScreen.browser);
            }).bounds(contentX, navY, navBtnW, 15).build()
        );
        this.addRenderableWidget(
            Button.builder(Component.literal("Forward >"), btn -> {
                SpatialBrowserKeyBridge.goForward(this.targetScreen.browser);
            }).bounds(contentX + (navBtnW + navGap), navY, navBtnW, 15).build()
        );
        this.addRenderableWidget(
            Button.builder(Component.literal("Reload"), btn -> {
                SpatialBrowserKeyBridge.reload(this.targetScreen.browser);
            }).bounds(contentX + (navBtnW + navGap) * 2, navY, navBtnW, 15).build()
        );
        this.addRenderableWidget(
            Button.builder(Component.literal("Google"), btn -> {
                this.urlBox.setValue("https://www.google.com");
                this.targetScreen.loadUrl("https://www.google.com");
            }).bounds(contentX + (navBtnW + navGap) * 3, navY, navBtnW, 15).build()
        );

        // 3. Per-Screen Spatial Audio Controls (Volume + Fade Distance)
        this.audioRowY = navY + 25;
        int sliderW = (contentW - 4) / 2;

        this.addRenderableWidget(new AbstractSliderButton(
            contentX,
            this.audioRowY,
            sliderW,
            16,
            Component.empty(),
            Math.clamp(this.targetScreen.screenVolume, 0.0f, 1.0f)
        ) {
            {
                updateMessage();
            }

            @Override
            protected void updateMessage() {
                int pct = (int) Math.round(this.value * 100.0);
                setMessage(Component.literal("Volume: " + pct + "%"));
            }

            @Override
            protected void applyValue() {
                targetScreen.screenVolume = (float) this.value;
                targetScreen.forceSpatialAudioSync();
            }
        });

        double initialDistNorm = Math.clamp((this.targetScreen.audioMaxDistance - 4.0f) / 44.0f, 0.0f, 1.0f);
        this.addRenderableWidget(new AbstractSliderButton(
            contentX + sliderW + 4,
            this.audioRowY,
            sliderW,
            16,
            Component.empty(),
            initialDistNorm
        ) {
            {
                updateMessage();
            }

            @Override
            protected void updateMessage() {
                int blocks = (int) Math.round(4.0 + this.value * 44.0);
                setMessage(Component.literal("Fade Dist: " + blocks + "m"));
            }

            @Override
            protected void applyValue() {
                targetScreen.audioMaxDistance = (float) (4.0 + this.value * 44.0);
                targetScreen.forceSpatialAudioSync();
            }
        });

        // 4. Rotation Offset (Degrees) & Block Grid Snap Controls
        this.snapRowY = this.audioRowY + 26;
        int rotLabelOffset = 30;
        int rotBoxW = 32;
        int rotPresetW = 42;
        this.rotStepBox = new EditBox(
            this.font,
            contentX + rotLabelOffset,
            this.snapRowY,
            rotBoxW,
            16,
            Component.literal("Deg")
        );
        this.rotStepBox.setMaxLength(6);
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
        this.addRenderableWidget(this.rotStepBox);

        this.rotStepPresetBtn = Button.builder(
            Component.literal(formatNumber(this.targetScreen.rotationStepDegrees) + "°"),
            btn -> {
                float next = nextPresetFloat(this.targetScreen.rotationStepDegrees, ROT_STEP_PRESETS);
                this.targetScreen.rotationStepDegrees = next;
                this.suppressStepResponder = true;
                this.rotStepBox.setValue(formatNumber(next));
                this.suppressStepResponder = false;
                btn.setMessage(Component.literal(formatNumber(next) + "°"));
            }
        ).bounds(contentX + rotLabelOffset + rotBoxW + 2, this.snapRowY, rotPresetW, 16).build();
        this.addRenderableWidget(this.rotStepPresetBtn);

        int gridStartX = contentX + rotLabelOffset + rotBoxW + 2 + rotPresetW + 4;
        int gridToggleW = 58;
        int gridBoxW = 28;
        int gridPresetW = Math.max(36, contentW - (gridStartX - contentX) - gridToggleW - gridBoxW - 4);

        this.gridSnapToggleBtn = Button.builder(getGridSnapToggleLabel(), btn -> {
            this.targetScreen.gridSnapEnabled = !this.targetScreen.gridSnapEnabled;
            if (this.targetScreen.gridSnapEnabled) {
                this.targetScreen.snapPositionToGrid();
            }
            btn.setMessage(getGridSnapToggleLabel());
        }).bounds(gridStartX, this.snapRowY, gridToggleW, 16).build();
        this.addRenderableWidget(this.gridSnapToggleBtn);

        this.gridSizeBox = new EditBox(
            this.font,
            gridStartX + gridToggleW + 2,
            this.snapRowY,
            gridBoxW,
            16,
            Component.literal("Grid")
        );
        this.gridSizeBox.setMaxLength(5);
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
        this.addRenderableWidget(this.gridSizeBox);

        this.gridSizePresetBtn = Button.builder(
            Component.literal(formatGridLabel(this.targetScreen.gridSubdivisions)),
            btn -> {
                float next = nextPresetFloat(this.targetScreen.gridSubdivisions, GRID_SIZE_PRESETS);
                this.targetScreen.gridSubdivisions = next;
                if (this.targetScreen.gridSnapEnabled) {
                    this.targetScreen.snapPositionToGrid();
                }
                this.suppressStepResponder = true;
                this.gridSizeBox.setValue(formatNumber(next));
                this.suppressStepResponder = false;
                btn.setMessage(Component.literal(formatGridLabel(next)));
            }
        ).bounds(gridStartX + gridToggleW + 2 + gridBoxW + 2, this.snapRowY, gridPresetW, 16).build();
        this.addRenderableWidget(this.gridSizePresetBtn);

        // 5. Screen Border Settings: Toggle + Border Opacity Slider + Border Thickness Slider
        this.borderRowSettingsY = this.snapRowY + 26;
        int toggleW = 70;
        int borderSlidersW = (contentW - toggleW - 6) / 2;

        this.borderToggleBtn = Button.builder(getBorderToggleLabel(), btn -> {
            this.targetScreen.borderEnabled = !this.targetScreen.borderEnabled;
            btn.setMessage(getBorderToggleLabel());
        }).bounds(contentX, this.borderRowSettingsY, toggleW, 16).build();
        this.addRenderableWidget(this.borderToggleBtn);

        this.addRenderableWidget(new AbstractSliderButton(
            contentX + toggleW + 3,
            this.borderRowSettingsY,
            borderSlidersW,
            16,
            Component.empty(),
            Math.clamp(this.targetScreen.borderOpacity, 0.0f, 1.0f)
        ) {
            {
                updateMessage();
            }

            @Override
            protected void updateMessage() {
                int pct = (int) Math.round(this.value * 100.0);
                setMessage(Component.literal("Alpha: " + pct + "%"));
            }

            @Override
            protected void applyValue() {
                targetScreen.borderOpacity = (float) this.value;
            }
        });

        double initialThickNorm = Math.clamp(
            (this.targetScreen.borderThickness - MIN_BORDER_THICK) / (MAX_BORDER_THICK - MIN_BORDER_THICK),
            0.0f,
            1.0f
        );
        this.addRenderableWidget(new AbstractSliderButton(
            contentX + toggleW + 3 + borderSlidersW + 3,
            this.borderRowSettingsY,
            borderSlidersW,
            16,
            Component.empty(),
            initialThickNorm
        ) {
            {
                updateMessage();
            }

            @Override
            protected void updateMessage() {
                float thickVal = (float) (MIN_BORDER_THICK + this.value * (MAX_BORDER_THICK - MIN_BORDER_THICK));
                int mm = Math.max(2, Math.round(thickVal * 1000.0f));
                setMessage(Component.literal("Size: " + mm + "mm"));
            }

            @Override
            protected void applyValue() {
                targetScreen.borderThickness = (float) (MIN_BORDER_THICK + this.value * (MAX_BORDER_THICK - MIN_BORDER_THICK));
            }
        });

        // 6. Per-Screen Colors (Border Color, Highlight Glow Color, Corner & Bar Color)
        this.colorsStartY = this.borderRowSettingsY + 26;
        int hexW = 56;
        int presetBtnW = 74;
        int swatchW = 16;
        int rightControlsStart = contentX + contentW - (swatchW + 3 + hexW + 3 + presetBtnW);

        // Row A: Border Color
        int borderRowY = this.colorsStartY;
        this.borderSwatchX = rightControlsStart;
        this.borderSwatchY = borderRowY;
        this.borderHexBox = createHexBox(
            rightControlsStart + swatchW + 3,
            borderRowY,
            hexW,
            this.targetScreen.borderColor,
            ColorTarget.BORDER
        );
        this.addRenderableWidget(this.borderHexBox);
        this.borderPresetBtn = Button.builder(
            Component.literal("Preset: " + findPresetName(this.targetScreen.borderColor)),
            btn -> {
                selectColorTarget(ColorTarget.BORDER);
                int next = nextPresetColor(this.targetScreen.borderColor);
                applyColorToTarget(ColorTarget.BORDER, next, true, true);
            }
        ).bounds(rightControlsStart + swatchW + 3 + hexW + 3, borderRowY, presetBtnW, 16).build();
        this.addRenderableWidget(this.borderPresetBtn);

        // Row B: Highlight Glow Color
        int highlightRowY = borderRowY + 18;
        this.highlightSwatchX = rightControlsStart;
        this.highlightSwatchY = highlightRowY;
        this.highlightHexBox = createHexBox(
            rightControlsStart + swatchW + 3,
            highlightRowY,
            hexW,
            this.targetScreen.highlightColor,
            ColorTarget.HIGHLIGHT
        );
        this.addRenderableWidget(this.highlightHexBox);
        this.highlightPresetBtn = Button.builder(
            Component.literal("Preset: " + findPresetName(this.targetScreen.highlightColor)),
            btn -> {
                selectColorTarget(ColorTarget.HIGHLIGHT);
                int next = nextPresetColor(this.targetScreen.highlightColor);
                applyColorToTarget(ColorTarget.HIGHLIGHT, next, true, true);
            }
        ).bounds(rightControlsStart + swatchW + 3 + hexW + 3, highlightRowY, presetBtnW, 16).build();
        this.addRenderableWidget(this.highlightPresetBtn);

        // Row C: Corner & Move Bar Color
        int chromeRowY = highlightRowY + 18;
        this.chromeSwatchX = rightControlsStart;
        this.chromeSwatchY = chromeRowY;
        this.chromeHexBox = createHexBox(
            rightControlsStart + swatchW + 3,
            chromeRowY,
            hexW,
            this.targetScreen.chromeColor,
            ColorTarget.CHROME
        );
        this.addRenderableWidget(this.chromeHexBox);
        this.chromePresetBtn = Button.builder(
            Component.literal("Preset: " + findPresetName(this.targetScreen.chromeColor)),
            btn -> {
                selectColorTarget(ColorTarget.CHROME);
                int next = nextPresetColor(this.targetScreen.chromeColor);
                applyColorToTarget(ColorTarget.CHROME, next, true, true);
            }
        ).bounds(rightControlsStart + swatchW + 3 + hexW + 3, chromeRowY, presetBtnW, 16).build();
        this.addRenderableWidget(this.chromePresetBtn);

        // 7. Right-Column Interactive Color Wheel Panel
        int rightColX = contentX + contentW + 12;
        int rightColW = this.panelW - (rightColX - this.panelX) - 10;
        int tabY = this.panelY + 26;
        int tabGap = 2;
        int tabW = (rightColW - tabGap * 2) / 3;

        this.targetBorderTabBtn = Button.builder(Component.literal("Border"), btn -> selectColorTarget(ColorTarget.BORDER))
            .bounds(rightColX, tabY, tabW, 15)
            .build();
        this.targetHighlightTabBtn = Button.builder(Component.literal("Glow"), btn -> selectColorTarget(ColorTarget.HIGHLIGHT))
            .bounds(rightColX + tabW + tabGap, tabY, tabW, 15)
            .build();
        this.targetChromeTabBtn = Button.builder(Component.literal("Handles"), btn -> selectColorTarget(ColorTarget.CHROME))
            .bounds(rightColX + (tabW + tabGap) * 2, tabY, tabW, 15)
            .build();
        this.addRenderableWidget(this.targetBorderTabBtn);
        this.addRenderableWidget(this.targetHighlightTabBtn);
        this.addRenderableWidget(this.targetChromeTabBtn);
        updateTargetTabLabels();

        this.wheelCenterX = rightColX + WHEEL_RADIUS + 4;
        this.wheelCenterY = tabY + 30 + WHEEL_RADIUS;
        this.valueBarX = this.wheelCenterX + WHEEL_RADIUS + 10;
        this.valueBarY = this.wheelCenterY - WHEEL_RADIUS;

        // 8. Bottom Done & Lock buttons (aligned cleanly at bottom right or center)
        int bottomY = this.panelY + this.panelH - 20;

        if (!this.targetScreen.isStreamViewer) {
            int streamBtnW = 126;
            Component streamLabel = Component.literal(
                this.targetScreen.isStreamBroadcasting
                    ? "§c📡 Stop Broadcast"
                    : "§b📡 Broadcast Tab"
            );
            this.addRenderableWidget(
                Button.builder(streamLabel, btn -> {
                    if (this.targetScreen.isStreamBroadcasting) {
                        SpatialStreamManager.stopBroadcasting(this.targetScreen);
                    } else {
                        SpatialStreamManager.startBroadcasting(this.targetScreen);
                    }
                    this.clearWidgets();
                    this.init();
                }).bounds(contentX, bottomY, streamBtnW, 16).build()
            );
        }
        int bottomBtnW = 96;
        if (this.targetScreen.canLocalPlayerLock()) {
            int lockBtnW = 54;
            int rightActionW = bottomBtnW + lockBtnW + 4;
            int startX = rightColX + (rightColW - rightActionW) / 2;
            this.addRenderableWidget(
                Button.builder(Component.literal("🔒 Lock"), btn -> {
                    targetScreen.setLocked(true);
                    if (com.example.spatialweb.network.SpatialClientNetworking.isServerAvailable()) {
                        com.example.spatialweb.network.SpatialClientNetworking.sendToggleLock(targetScreen.getId(), true);
                    } else {
                        SpatialSessionManager.markDirty();
                    }
                    Minecraft mc = Minecraft.getInstance();
                    if (mc.player != null) {
                        mc.player.playSound(net.minecraft.sounds.SoundEvents.CHEST_LOCKED, 1.0f, 1.2f);
                        mc.player.sendOverlayMessage(net.minecraft.network.chat.Component.literal("§6[SpatialWeb] §fScreen Locked by " + targetScreen.getOwnerName()));
                    }
                    this.clearWidgets();
                    this.init();
                }).bounds(startX, bottomY, lockBtnW, 16).build()
            );
            this.addRenderableWidget(
                Button.builder(Component.literal("Done"), btn -> applyUrlAndClose())
                    .bounds(startX + lockBtnW + 4, bottomY, bottomBtnW, 16)
                    .build()
            );
        } else {
            this.addRenderableWidget(
                Button.builder(Component.literal("Done"), btn -> applyUrlAndClose())
                    .bounds(rightColX + (rightColW - bottomBtnW) / 2, bottomY, bottomBtnW, 16)
                    .build()
            );
        }

        if (this.urlBox != null) {
            this.setInitialFocus(this.urlBox);
        }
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
            this.targetBorderTabBtn.setMessage(Component.literal(
                this.activeColorTarget == ColorTarget.BORDER ? "[Border]" : "Border"
            ));
        }
        if (this.targetHighlightTabBtn != null) {
            this.targetHighlightTabBtn.setMessage(Component.literal(
                this.activeColorTarget == ColorTarget.HIGHLIGHT ? "[Glow]" : "Glow"
            ));
        }
        if (this.targetChromeTabBtn != null) {
            this.targetChromeTabBtn.setMessage(Component.literal(
                this.activeColorTarget == ColorTarget.CHROME ? "[Handles]" : "Handles"
            ));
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
        int masked = rgb & 0x00FFFFFF;
        switch (target) {
            case BORDER -> {
                this.targetScreen.borderColor = masked;
                if (this.borderPresetBtn != null) {
                    this.borderPresetBtn.setMessage(Component.literal("Preset: " + findPresetName(masked)));
                }
                if (updateHexBox && this.borderHexBox != null) {
                    this.suppressHexResponder = true;
                    this.borderHexBox.setValue(formatHex(masked));
                    this.suppressHexResponder = false;
                }
            }
            case HIGHLIGHT -> {
                this.targetScreen.highlightColor = masked;
                if (this.highlightPresetBtn != null) {
                    this.highlightPresetBtn.setMessage(Component.literal("Preset: " + findPresetName(masked)));
                }
                if (updateHexBox && this.highlightHexBox != null) {
                    this.suppressHexResponder = true;
                    this.highlightHexBox.setValue(formatHex(masked));
                    this.suppressHexResponder = false;
                }
            }
            case CHROME -> {
                this.targetScreen.chromeColor = masked;
                if (this.chromePresetBtn != null) {
                    this.chromePresetBtn.setMessage(Component.literal("Preset: " + findPresetName(masked)));
                }
                if (updateHexBox && this.chromeHexBox != null) {
                    this.suppressHexResponder = true;
                    this.chromeHexBox.setValue(formatHex(masked));
                    this.suppressHexResponder = false;
                }
            }
        }
        if (syncWheel && this.activeColorTarget == target) {
            syncWheelFromTarget(target);
        }
    }

    private Component getBorderToggleLabel() {
        return Component.literal("Border: " + (this.targetScreen.borderEnabled ? "ON" : "OFF"));
    }

    private EditBox createHexBox(int x, int y, int width, int initialRgb, ColorTarget target) {
        EditBox box = new EditBox(this.font, x, y, width, 16, Component.literal("#RRGGBB"));
        box.setMaxLength(7);
        box.setValue(formatHex(initialRgb));
        box.setResponder(text -> {
            if (this.suppressHexResponder) return;
            int parsed = parseHexColor(text);
            if (parsed >= 0) {
                this.activeColorTarget = target;
                updateTargetTabLabels();
                applyColorToTarget(target, parsed, false, true);
            }
        });
        return box;
    }

    private static String formatHex(int rgb) {
        return String.format(Locale.ROOT, "#%06X", rgb & 0x00FFFFFF);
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

    private void applyUrlAndClose() {
        if (this.urlBox != null) {
            String entered = this.urlBox.getValue().trim();
            if (!entered.isEmpty() && !entered.equals(this.targetScreen.currentUrl)) {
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

            // Clicking a color swatch on the left selects that target for the color wheel
            if (isInsideRect(mx, my, this.borderSwatchX, this.borderSwatchY, 16, 16)) {
                selectColorTarget(ColorTarget.BORDER);
                return true;
            }
            if (isInsideRect(mx, my, this.highlightSwatchX, this.highlightSwatchY, 16, 16)) {
                selectColorTarget(ColorTarget.HIGHLIGHT);
                return true;
            }
            if (isInsideRect(mx, my, this.chromeSwatchX, this.chromeSwatchY, 16, 16)) {
                selectColorTarget(ColorTarget.CHROME);
                return true;
            }

            // Clicking inside the 2D HSV Color Wheel
            double dx = mx - this.wheelCenterX;
            double dy = my - this.wheelCenterY;
            if (dx * dx + dy * dy <= (WHEEL_RADIUS + 4) * (WHEEL_RADIUS + 4)) {
                this.draggingWheel = true;
                this.draggingValueBar = false;
                this.setDragging(true);
                this.setFocused(null);
                updateWheelFromMouse(mx, my);
                return true;
            }

            // Clicking inside the Brightness (Value) Bar
            if (isInsideRect(mx, my, this.valueBarX - 4, this.valueBarY - 4, VALUE_BAR_W + 8, VALUE_BAR_H + 8)) {
                this.draggingValueBar = true;
                this.draggingWheel = false;
                this.setDragging(true);
                this.setFocused(null);
                updateValueBarFromMouse(my);
                return true;
            }
        }

        boolean handled = super.mouseClicked(event, doubleClick);
        if (this.borderHexBox != null && this.borderHexBox.isFocused()) {
            selectColorTarget(ColorTarget.BORDER);
        } else if (this.highlightHexBox != null && this.highlightHexBox.isFocused()) {
            selectColorTarget(ColorTarget.HIGHLIGHT);
        } else if (this.chromeHexBox != null && this.chromeHexBox.isFocused()) {
            selectColorTarget(ColorTarget.CHROME);
        }
        return handled;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (isAudioOnly()) {
            return super.mouseDragged(event, dragX, dragY);
        }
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
        this.wheelSaturation = Math.clamp((float) (dist / WHEEL_RADIUS), 0.0f, 1.0f);
        double angle = Math.atan2(dy, dx); // [-PI, PI]
        float hue = (float) ((angle / (Math.PI * 2.0)) + 1.0) % 1.0f;
        this.wheelHue = hue;
        if (this.wheelValue < 0.04f) {
            this.wheelValue = 1.0f;
        }
        int rgb = Color.HSBtoRGB(this.wheelHue, this.wheelSaturation, this.wheelValue) & 0x00FFFFFF;
        applyColorToTarget(this.activeColorTarget, rgb, true, false);
    }

    private void updateValueBarFromMouse(double my) {
        float norm = (float) ((my - this.valueBarY) / (double) VALUE_BAR_H);
        this.wheelValue = Math.clamp(1.0f - norm, 0.0f, 1.0f);
        int rgb = Color.HSBtoRGB(this.wheelHue, this.wheelSaturation, this.wheelValue) & 0x00FFFFFF;
        applyColorToTarget(this.activeColorTarget, rgb, true, false);
    }

    private static boolean isInsideRect(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx <= x + w && my >= y && my <= y + h;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (this.urlBox != null && this.urlBox.isFocused()) {
            if (event.key() == InputConstants.KEY_RETURN || event.key() == InputConstants.KEY_NUMPADENTER) {
                this.targetScreen.loadUrl(this.urlBox.getValue());
                this.onClose();
                return true;
            }
        }
        return super.keyPressed(event);
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, this.width, this.height, 0x72060A10);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        if (isAudioOnly()) {
            renderAudioOnly(graphics, mouseX, mouseY);
            super.extractRenderState(graphics, mouseX, mouseY, partialTick);
            return;
        }
        renderFullSettings(graphics, mouseX, mouseY, partialTick);
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
    }

    private void renderAudioOnly(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        int innerX = this.panelX + 8;
        int innerY = this.panelY + 20;
        int innerW = this.panelW - 16;
        int innerH = this.panelH - 28;

        // Soft outer white glow frame around the settings modal
        graphics.fill(this.panelX - 2, this.panelY - 2, this.panelX + this.panelW + 2, this.panelY + this.panelH + 2, 0x18FFFFFF);
        graphics.fill(this.panelX - 1, this.panelY - 1, this.panelX + this.panelW + 1, this.panelY + this.panelH + 1, 0x55FFFFFF);
        // Dark glass modal background
        graphics.fill(this.panelX, this.panelY, this.panelX + this.panelW, this.panelY + this.panelH, 0xEE10141C);
        graphics.outline(this.panelX, this.panelY, this.panelW, this.panelH, 0x99FFFFFF);

        // Inner container
        graphics.fill(innerX, innerY, innerX + innerW, innerY + innerH, 0x331A2638);
        graphics.outline(innerX, innerY, innerW, innerH, 0x446A88AA);

        // Header title
        graphics.centeredText(this.font, Component.literal("Spatial Audio Settings"), this.panelX + this.panelW / 2, this.panelY + 6, 0xFFFFFFFF);

        // Lock status label
        String lockMsg = this.targetScreen.canLocalPlayerLock()
            ? "§6🔒 Screen is Locked"
            : "§6🔒 Screen Locked by §e" + this.targetScreen.getOwnerName();
        graphics.centeredText(this.font, Component.literal(lockMsg), this.panelX + this.panelW / 2, innerY + 6, 0xFFE2E8F0);

        // Subtitle note
        graphics.centeredText(this.font, Component.literal("§7(Volume & distance are personal to you)"), this.panelX + this.panelW / 2, innerY + 20, 0xFF94A3B8);
    }

    private void renderFullSettings(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        if (this.minecraft != null && !this.minecraft.mouseHandler.isLeftPressed()) {
            this.draggingWheel = false;
            this.draggingValueBar = false;
        }
        if (this.draggingWheel) {
            updateWheelFromMouse(mouseX, mouseY);
        } else if (this.draggingValueBar) {
            updateValueBarFromMouse(mouseY);
        }
        int contentX = this.panelX + 10;
        int contentW = Math.min(LEFT_COL_WIDTH, this.panelW - 150);

        // Soft outer white glow frame around the settings modal
        graphics.fill(this.panelX - 2, this.panelY - 2, this.panelX + this.panelW + 2, this.panelY + this.panelH + 2, 0x18FFFFFF);
        graphics.fill(this.panelX - 1, this.panelY - 1, this.panelX + this.panelW + 1, this.panelY + this.panelH + 1, 0x55FFFFFF);
        // Dark glass modal background
        graphics.fill(this.panelX, this.panelY, this.panelX + this.panelW, this.panelY + this.panelH, 0xEE10141C);
        graphics.outline(this.panelX, this.panelY, this.panelW, this.panelH, 0x99FFFFFF);

        // Subtle vertical divider between Left Controls and Right Color Wheel panel
        int dividerX = contentX + contentW + 6;
        graphics.fill(this.panelX + 6, this.panelY + 19, dividerX - 3, this.panelY + this.panelH - 6, 0x331A2638);
        graphics.outline(this.panelX + 6, this.panelY + 19, dividerX - this.panelX - 9, this.panelH - 25, 0x446A88AA);
        graphics.fill(dividerX, this.panelY + 18, dividerX + 1, this.panelY + this.panelH - 8, 0x33FFFFFF);
        graphics.fill(dividerX + 6, this.panelY + 19, this.panelX + this.panelW - 7, this.panelY + this.panelH - 6, 0x331A2638);
        graphics.outline(dividerX + 6, this.panelY + 19, this.panelX + this.panelW - dividerX - 13, this.panelH - 25, 0x446A88AA);

        // Header title & section labels
        graphics.centeredText(this.font, this.title, this.panelX + this.panelW / 2, this.panelY + 5, 0xFFFFFFFF);
        graphics.text(this.font, "Website Link / Search:", contentX, this.urlRowY - 9, 0xFFD0D8E4, false);
        graphics.text(this.font, "Spatial Audio:", contentX, this.audioRowY - 9, 0xFFD0D8E4, false);
        graphics.text(this.font, "Rotation Step (Deg) & Block Grid Snap:", contentX, this.snapRowY - 9, 0xFFD0D8E4, false);
        graphics.text(this.font, "Rot°:", contentX + 1, this.snapRowY + 4, 0xFFE2E8F0, false);
        graphics.text(this.font, "Screen Border (Toggle, Opacity & Size):", contentX, this.borderRowSettingsY - 9, 0xFFD0D8E4, false);
        graphics.text(this.font, "Per-Screen Custom Colors:", contentX, this.colorsStartY - 9, 0xFFD0D8E4, false);

        // Row labels for Border, Highlight Glow, and Corner & Bar
        graphics.text(
            this.font,
            this.activeColorTarget == ColorTarget.BORDER ? "> Border:" : "  Border:",
            contentX + 2,
            this.borderSwatchY + 4,
            this.activeColorTarget == ColorTarget.BORDER ? 0xFFFFFFFF : 0xFFD8E0EC,
            false
        );
        graphics.text(
            this.font,
            this.activeColorTarget == ColorTarget.HIGHLIGHT ? "> Glow:" : "  Glow:",
            contentX + 2,
            this.highlightSwatchY + 4,
            this.activeColorTarget == ColorTarget.HIGHLIGHT ? 0xFFFFFFFF : 0xFFD8E0EC,
            false
        );
        graphics.text(
            this.font,
            this.activeColorTarget == ColorTarget.CHROME ? "> Handles:" : "  Handles:",
            contentX + 2,
            this.chromeSwatchY + 4,
            this.activeColorTarget == ColorTarget.CHROME ? 0xFFFFFFFF : 0xFFD8E0EC,
            false
        );

        // Live color swatches (highlighted when selected as active wheel target)
        drawColorSwatch(
            graphics, this.borderSwatchX, this.borderSwatchY, 16, 16,
            this.targetScreen.borderColor, this.activeColorTarget == ColorTarget.BORDER
        );
        drawColorSwatch(
            graphics, this.highlightSwatchX, this.highlightSwatchY, 16, 16,
            this.targetScreen.highlightColor, this.activeColorTarget == ColorTarget.HIGHLIGHT
        );
        drawColorSwatch(
            graphics, this.chromeSwatchX, this.chromeSwatchY, 16, 16,
            this.targetScreen.chromeColor, this.activeColorTarget == ColorTarget.CHROME
        );

        // Right Column: Color Wheel Title, 2D HSV Wheel, Brightness Slider, and Active Color Preview
        int rightColX = dividerX + 6;
        graphics.text(this.font, "Color Wheel:", rightColX, this.panelY + 16, 0xFFD0D8E4, false);
        graphics.text(
            this.font,
            this.activeColorTarget.displayName,
            rightColX,
            this.wheelCenterY - WHEEL_RADIUS - 11,
            0xFFA8C8FF,
            false
        );

        drawColorWheel(graphics, this.wheelCenterX, this.wheelCenterY, WHEEL_RADIUS, this.wheelValue);
        drawValueSliderBar(graphics, this.valueBarX, this.valueBarY, VALUE_BAR_W, VALUE_BAR_H);

        // Preview bar beneath the color wheel showing current RGB & Hex
        int previewY = this.wheelCenterY + WHEEL_RADIUS + 7;
        int previewW = (this.valueBarX + VALUE_BAR_W) - (this.wheelCenterX - WHEEL_RADIUS);
        int previewX = this.wheelCenterX - WHEEL_RADIUS;
        int activeRgb = getColorForTarget(this.activeColorTarget) & 0x00FFFFFF;
        graphics.fill(previewX - 1, previewY - 1, previewX + previewW + 1, previewY + 14, 0x55FFFFFF);
        graphics.fill(previewX, previewY, previewX + previewW, previewY + 13, 0xFF000000 | activeRgb);
        int textLum = (((activeRgb >>> 16) & 0xFF) * 299 + ((activeRgb >>> 8) & 0xFF) * 587 + (activeRgb & 0xFF) * 114) / 1000;
        int previewTextCol = textLum > 140 ? 0xFF10141C : 0xFFFFFFFF;
        graphics.centeredText(
            this.font,
            Component.literal(formatHex(activeRgb)),
            previewX + previewW / 2,
            previewY + 3,
            previewTextCol
        );
    }

    private void drawColorWheel(GuiGraphicsExtractor graphics, int cx, int cy, int radius, float value) {
        int rSq = radius * radius;
        int outerSq = (radius + 2) * (radius + 2);
        int step = 2;

        // Soft outer ring behind the wheel
        for (int dy = -radius - 2; dy <= radius + 2; dy += step) {
            for (int dx = -radius - 2; dx <= radius + 2; dx += step) {
                int d2 = dx * dx + dy * dy;
                if (d2 > rSq && d2 <= outerSq) {
                    graphics.fill(cx + dx, cy + dy, cx + dx + step, cy + dy + step, 0x88FFFFFF);
                } else if (d2 <= rSq) {
                    float sat = Math.min(1.0f, (float) Math.sqrt(d2) / (float) radius);
                    float hue = (float) ((Math.atan2(dy, dx) / (Math.PI * 2.0)) + 1.0) % 1.0f;
                    int rgb = Color.HSBtoRGB(hue, sat, value);
                    graphics.fill(cx + dx, cy + dy, cx + dx + step, cy + dy + step, 0xFF000000 | (rgb & 0x00FFFFFF));
                }
            }
        }

        // Crosshair / ring cursor at current (hue, saturation)
        double angle = this.wheelHue * Math.PI * 2.0;
        double dist = this.wheelSaturation * radius;
        int selX = (int) Math.round(cx + Math.cos(angle) * dist);
        int selY = (int) Math.round(cy + Math.sin(angle) * dist);
        int curRgb = Color.HSBtoRGB(this.wheelHue, this.wheelSaturation, value) & 0x00FFFFFF;
        graphics.fill(selX - 4, selY - 4, selX + 5, selY + 5, 0xFF000000);
        graphics.fill(selX - 3, selY - 3, selX + 4, selY + 4, 0xFFFFFFFF);
        graphics.fill(selX - 2, selY - 2, selX + 3, selY + 3, 0xFF000000 | curRgb);
    }

    private void drawValueSliderBar(GuiGraphicsExtractor graphics, int x, int y, int w, int h) {
        graphics.fill(x - 1, y - 1, x + w + 1, y + h + 1, 0x88FFFFFF);
        int step = 2;
        for (int py = 0; py < h; py += step) {
            float v = 1.0f - (py / (float) h);
            int rgb = Color.HSBtoRGB(this.wheelHue, this.wheelSaturation, v) & 0x00FFFFFF;
            graphics.fill(x, y + py, x + w, Math.min(y + h, y + py + step), 0xFF000000 | rgb);
        }
        graphics.outline(x, y, w, h, 0xCCFFFFFF);

        // Slider thumb indicator
        int knobY = y + Math.round((1.0f - this.wheelValue) * h);
        graphics.fill(x - 2, knobY - 2, x + w + 2, knobY + 2, 0xFF000000);
        graphics.fill(x - 1, knobY - 1, x + w + 1, knobY + 1, 0xFFFFFFFF);
    }

    private static void drawColorSwatch(
        GuiGraphicsExtractor graphics,
        int x,
        int y,
        int w,
        int h,
        int rgb,
        boolean selected
    ) {
        int argb = 0xFF000000 | (rgb & 0x00FFFFFF);
        if (selected) {
            graphics.fill(x - 2, y - 2, x + w + 2, y + h + 2, 0xAAFFFFFF);
        } else {
            graphics.fill(x - 1, y - 1, x + w + 1, y + h + 1, 0x44FFFFFF);
        }
        graphics.fill(x, y, x + w, y + h, argb);
        graphics.outline(x, y, w, h, selected ? 0xFFFFFFFF : 0xAAFFFFFF);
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
        }
    }
}
