package com.example.spatialweb;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import net.minecraft.network.chat.Component;
import org.joml.Matrix3x2f;

public class SpatialBrowserScreen extends Screen {
    private final SpatialScreen spatialScreen;

    public SpatialBrowserScreen(SpatialScreen spatialScreen) {
        super(Component.literal("Spatial Web"));
        this.spatialScreen = spatialScreen;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        super.extractRenderState(graphics, mouseX, mouseY, delta);

        if (spatialScreen.browser == null || spatialScreen.browser.getTextureView() == null) {
            extractMenuBackground(graphics);
            return;
        }

        int margin = 24;
        int left = margin;
        int top = margin;
        int right = width - margin;
        int bottom = height - margin;
        var sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        graphics.guiRenderState.addGuiElement(new BlitRenderState(
            RenderPipelines.GUI_TEXTURED,
            TextureSetup.singleTexture(spatialScreen.browser.getTextureView(), sampler),
            new Matrix3x2f(),
            left,
            top,
            right,
            bottom,
            0.0f,
            1.0f,
            0.0f,
            1.0f,
            0xFFFFFFFF,
            null
        ));
    }

    @Override
    public void onClose() {
        MinecraftAccess.closeBrowserScreen(spatialScreen);
        super.onClose();
    }

    private static final class MinecraftAccess {
        private static void closeBrowserScreen(SpatialScreen screen) {
            screen.close();
            SpatialManager.SCREENS.remove(screen);
            if (SpatialManager.keyboardFocusedScreen == screen) {
                SpatialManager.keyboardFocusedScreen = null;
            }
        }
    }
}
