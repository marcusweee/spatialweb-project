package com.example.spatialweb;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;

public final class SpatialWorldRenderer {
    private static final RenderPipeline TEXTURED_TESTED = RenderPipeline.builder(
            RenderPipelines.GUI_TEXTURED_SNIPPET
        )
        .withLocation(Identifier.fromNamespaceAndPath("spatialweb", "world_screen"))
        .withColorTargetState(new com.mojang.renderpearl.api.pipeline.ColorTargetState(
            BlendFunction.TRANSLUCENT
        ))
        .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, true))
        .withCull(false)
        .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
        .build();

    private static final RenderPipeline BACKING_TESTED = RenderPipeline.builder(
            RenderPipelines.GUI_SNIPPET
        )
        .withLocation(Identifier.fromNamespaceAndPath("spatialweb", "world_screen_backing"))
        .withColorTargetState(new com.mojang.renderpearl.api.pipeline.ColorTargetState(
            BlendFunction.TRANSLUCENT
        ))
        .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, true))
        .withCull(false)
        .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
        .build();

    private static final RenderPipeline COLOR_TESTED = RenderPipeline.builder(
            RenderPipelines.GUI_SNIPPET
        )
        .withLocation(Identifier.fromNamespaceAndPath("spatialweb", "world_screen_chrome"))
        .withColorTargetState(new com.mojang.renderpearl.api.pipeline.ColorTargetState(
            BlendFunction.TRANSLUCENT
        ))
        .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false))
        .withCull(false)
        .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
        .build();

    private static final ByteBufferBuilder VERTEX_BYTES = new ByteBufferBuilder(65536);
    private static final ArrayDeque<List<GpuBuffer>> IN_FLIGHT = new ArrayDeque<>();

    private SpatialWorldRenderer() {}

    public static void register() {
        LevelRenderEvents.END_MAIN.register(SpatialWorldRenderer::render);
    }

    private static void render(LevelRenderContext context) {
        Minecraft client = Minecraft.getInstance();
        if (client.level == null || client.player == null || SpatialManager.SCREENS.isEmpty()) return;

        var camera = context.levelState().cameraRenderState;
        Vec3 cameraPosition = camera.pos;
        SpatialManager.updateFrame(client, cameraPosition, client.player.getViewVector(1.0f));

        Matrix4f view = new Matrix4f(camera.viewRotationMatrix);
        var dynamicTransform = RenderSystem.getDynamicUniforms().writeTransform(view);
        var sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        List<GpuBuffer> frameBuffers = new ArrayList<>();

        double maxRenderDist = getMaxRenderDistance(client);
        String currentDim = (client.level != null) ? client.level.dimension().identifier().toString() : null;

        // 1. Solid monitor backing quads: batched across all screens into a single buffer and single draw call
        BufferBuilder backingVertices = new BufferBuilder(
            VERTEX_BYTES,
            PrimitiveTopology.QUADS,
            DefaultVertexFormat.POSITION_COLOR
        );
        boolean hasBacking = false;

        for (SpatialScreen screen : SpatialManager.SCREENS) {
            if (currentDim != null && screen.dimension != null && !currentDim.equals(screen.dimension)) continue;
            if (screen.browser == null || screen.browser.getTextureView() == null) continue;
            if (screen.screenLifeProgress <= 0.002f) continue;
            if (screen.minimizeProgress >= 0.999f) continue;

            float renderDistAlpha = computeRenderDistanceAlpha(screen, cameraPosition, maxRenderDist);
            if (renderDistAlpha <= 0.002f) continue;

            float lifeScale = computeScreenScale(screen);
            float lifeAlpha = smoothstep(0.0f, 0.65f, screen.screenLifeProgress) * renderDistAlpha;
            float liftY = (1.0f - smoothstep(0.0f, 1.0f, screen.screenLifeProgress)) * -0.10f;

            Vector3f right = screen.getRight();
            Vector3f up = screen.getUp();
            float halfWidth = (screen.width / 2.0f) * lifeScale;
            float halfHeight = (screen.height / 2.0f) * lifeScale;

            float minP = screen.minimizeProgress;
            float easeMin = minP * minP * (3.0f - 2.0f * minP);
            float borderOff = (screen.borderEnabled && screen.borderOpacity > 0.002f) ? screen.borderThickness : 0.0f;
            float glowStartH = halfHeight + borderOff;
            float barCenterY = -glowStartH - screen.getHandleGap() - screen.getHandleThickness() * 0.5f;

            float curHalfW = lerp(halfWidth, screen.getBottomBarHalfWidth() * 0.70f, easeMin);
            float curTopY = lerp(halfHeight, barCenterY, easeMin);
            float curBottomY = lerp(-halfHeight, barCenterY, easeMin);
            float minAlphaScale = 1.0f - smoothstep(0.70f, 1.0f, minP);

            Vec3 center = localPoint(screen.position.subtract(cameraPosition), right, up, 0.0f, liftY);
            Vec3 topLeft = localPoint(center, right, up, -curHalfW, curTopY);
            Vec3 topRight = localPoint(center, right, up, curHalfW, curTopY);
            Vec3 bottomRight = localPoint(center, right, up, curHalfW, curBottomY);
            Vec3 bottomLeft = localPoint(center, right, up, -curHalfW, curBottomY);

            int backingColor = scaleAlpha(0xFF141416, lifeAlpha * minAlphaScale);
            addColorVertex(backingVertices, topLeft, backingColor);
            addColorVertex(backingVertices, bottomLeft, backingColor);
            addColorVertex(backingVertices, bottomRight, backingColor);
            addColorVertex(backingVertices, topRight, backingColor);
            hasBacking = true;
        }

        if (hasBacking) {
            try (MeshData backingMesh = backingVertices.build()) {
                if (backingMesh != null) {
                    GpuBuffer backingBuffer = RenderSystem.getDevice().createBuffer(
                        () -> "spatialweb screen backing vertices",
                        32,
                        backingMesh.vertexBuffer()
                    );
                    frameBuffers.add(backingBuffer);
                    drawBacking(
                        dynamicTransform,
                        backingBuffer,
                        backingMesh.drawState().indexCount()
                    );
                }
            }
        }

        // 2. Main textured browser quads (individual per-screen textures)
        for (SpatialScreen screen : SpatialManager.SCREENS) {
            if (currentDim != null && screen.dimension != null && !currentDim.equals(screen.dimension)) continue;
            if (screen.browser == null || screen.browser.getTextureView() == null) continue;
            if (screen.screenLifeProgress <= 0.002f) continue;
            if (screen.minimizeProgress >= 0.999f) continue;

            float renderDistAlpha = computeRenderDistanceAlpha(screen, cameraPosition, maxRenderDist);
            if (renderDistAlpha <= 0.002f) continue;

            float lifeScale = computeScreenScale(screen);
            float lifeAlpha = smoothstep(0.0f, 0.65f, screen.screenLifeProgress) * renderDistAlpha;
            float liftY = (1.0f - smoothstep(0.0f, 1.0f, screen.screenLifeProgress)) * -0.10f;

            Vector3f right = screen.getRight();
            Vector3f up = screen.getUp();
            float halfWidth = (screen.width / 2.0f) * lifeScale;
            float halfHeight = (screen.height / 2.0f) * lifeScale;

            float minP = screen.minimizeProgress;
            float easeMin = minP * minP * (3.0f - 2.0f * minP);
            float borderOff = (screen.borderEnabled && screen.borderOpacity > 0.002f) ? screen.borderThickness : 0.0f;
            float glowStartH = halfHeight + borderOff;
            float barCenterY = -glowStartH - screen.getHandleGap() - screen.getHandleThickness() * 0.5f;

            float curHalfW = lerp(halfWidth, screen.getBottomBarHalfWidth() * 0.70f, easeMin);
            float curTopY = lerp(halfHeight, barCenterY, easeMin);
            float curBottomY = lerp(-halfHeight, barCenterY, easeMin);
            float minAlphaScale = 1.0f - smoothstep(0.70f, 1.0f, minP);
            int screenQuadColor = scaleAlpha(0xFFFFFFFF, lifeAlpha * minAlphaScale);

            Vec3 center = localPoint(screen.position.subtract(cameraPosition), right, up, 0.0f, liftY);
            Vec3 topLeft = localPoint(center, right, up, -curHalfW, curTopY);
            Vec3 topRight = localPoint(center, right, up, curHalfW, curTopY);
            Vec3 bottomRight = localPoint(center, right, up, curHalfW, curBottomY);
            Vec3 bottomLeft = localPoint(center, right, up, -curHalfW, curBottomY);

            BufferBuilder vertices = new BufferBuilder(
                VERTEX_BYTES,
                PrimitiveTopology.QUADS,
                DefaultVertexFormat.POSITION_TEX_COLOR
            );
            addVertex(vertices, topLeft, 0.0f, 0.0f, screenQuadColor);
            addVertex(vertices, bottomLeft, 0.0f, 1.0f, screenQuadColor);
            addVertex(vertices, bottomRight, 1.0f, 1.0f, screenQuadColor);
            addVertex(vertices, topRight, 1.0f, 0.0f, screenQuadColor);

            try (MeshData mesh = vertices.buildOrThrow()) {
                GpuBuffer vertexBuffer = RenderSystem.getDevice().createBuffer(
                    () -> "spatialweb screen vertices",
                    32,
                    mesh.vertexBuffer()
                );
                frameBuffers.add(vertexBuffer);
                drawTextured(
                    dynamicTransform,
                    screen.browser.getTextureView(),
                    sampler,
                    vertexBuffer,
                    mesh.drawState().indexCount()
                );
            }
        }

        BufferBuilder chromeVertices = new BufferBuilder(
            VERTEX_BYTES,
            PrimitiveTopology.QUADS,
            DefaultVertexFormat.POSITION_COLOR
        );
        for (SpatialScreen screen : SpatialManager.SCREENS) {
            if (currentDim != null && screen.dimension != null && !currentDim.equals(screen.dimension)) continue;
            if (screen.browser == null || screen.browser.getTextureView() == null) continue;
            if (screen.screenLifeProgress <= 0.002f) continue;

            float renderDistAlpha = computeRenderDistanceAlpha(screen, cameraPosition, maxRenderDist);
            if (renderDistAlpha <= 0.002f) continue;

            float lifeScale = computeScreenScale(screen);
            float lifeAlpha = smoothstep(0.0f, 0.65f, screen.screenLifeProgress) * renderDistAlpha;
            float liftY = (1.0f - smoothstep(0.0f, 1.0f, screen.screenLifeProgress)) * -0.10f;

            Vector3f right = screen.getRight();
            Vector3f up = screen.getUp();
            float halfWidth = (screen.width / 2.0f) * lifeScale;
            float halfHeight = (screen.height / 2.0f) * lifeScale;
            Vec3 center = localPoint(screen.position.subtract(cameraPosition), right, up, 0.0f, liftY);
            buildScreenChrome(chromeVertices, screen, center, right, up, halfWidth, halfHeight, lifeAlpha);
        }
        try (MeshData chromeMesh = chromeVertices.build()) {
            if (chromeMesh != null) {
                GpuBuffer chromeBuffer = RenderSystem.getDevice().createBuffer(
                    () -> "spatialweb chrome vertices",
                    32,
                    chromeMesh.vertexBuffer()
                );
                frameBuffers.add(chromeBuffer);
                drawColored(dynamicTransform, chromeBuffer, chromeMesh.drawState().indexCount());
            }
        }

        IN_FLIGHT.addLast(frameBuffers);
        while (IN_FLIGHT.size() > 4) {
            IN_FLIGHT.removeFirst().forEach(GpuBuffer::close);
        }
    }

    public static double getMaxRenderDistance(Minecraft client) {
        if (client == null || client.options == null) return 192.0;
        int chunks = client.options.getEffectiveRenderDistance();
        return Math.max(2, chunks) * 16.0;
    }

    public static float computeRenderDistanceAlpha(SpatialScreen screen, Vec3 cameraPosition, double maxDist) {
        double dist = screen.position.distanceTo(cameraPosition);
        if (dist >= maxDist) return 0.0f;
        double fadeStart = Math.max(maxDist * 0.5, maxDist - 16.0);
        if (dist <= fadeStart) return 1.0f;
        return (float) Math.clamp((maxDist - dist) / (maxDist - fadeStart), 0.0, 1.0);
    }

    private static float computeScreenScale(SpatialScreen screen) {
        if (screen.isClosing) {
            return Math.max(0.02f, easeInBack(screen.screenLifeProgress));
        }
        return Math.max(0.02f, easeOutBack(screen.screenLifeProgress));
    }

    private static void buildScreenChrome(
        BufferBuilder vertices,
        SpatialScreen screen,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        float halfW,
        float halfH,
        float lifeAlpha
    ) {
        Vector3f normal = screen.getNormal();
        float glowStartW = halfW;
        float glowStartH = halfH;

        float openAlpha = lifeAlpha * (1.0f - smoothstep(0.0f, 0.35f, screen.minimizeProgress));

        // Optional customizable screen border
        if (openAlpha > 0.002f && screen.borderEnabled && screen.borderOpacity > 0.002f && screen.borderThickness > 0.0005f) {
            float borderThick = screen.borderThickness;
            drawScreenBorder(
                vertices, center, right, up,
                halfW, halfH, borderThick,
                screen.borderColor,
                Math.clamp(screen.borderOpacity, 0.0f, 1.0f) * openAlpha
            );
            glowStartW += borderThick;
            glowStartH += borderThick;
        } else if (screen.borderEnabled && screen.borderOpacity > 0.002f && screen.borderThickness > 0.0005f) {
            glowStartW += screen.borderThickness;
            glowStartH += screen.borderThickness;
        }

        // Small outer glow that rapidly fades outward from the screen edge when interacting
        if (openAlpha > 0.002f && screen.focusGlowProgress > 0.002f) {
            drawOuterEdgeGlow(
                vertices, center, right, up,
                glowStartW, glowStartH,
                screen.highlightColor,
                screen.focusGlowProgress * openAlpha
            );
        }

        // Offset handles slightly behind the screen plane relative to the camera so the screen's
        // depth buffer masks them while they slide out from behind the screen edges
        double camDot = center.x * normal.x + center.y * normal.y + center.z * normal.z;
        float backSign = camDot >= 0.0 ? 1.0f : -1.0f;
        Vec3 handleCenter = offset3D(center, normal, backSign * 0.004f, normal, 0.0f);

        // Top move / rotation bar handle: only pops out when looking near the top bar
        float barPopup = screen.topBarPopupProgress;
        if (openAlpha > 0.002f && barPopup > 0.002f) {
            float sf = screen.getScaleFactor();
            float barPopupAlpha = smoothstep(0.0f, 0.45f, barPopup) * openAlpha;
            float barSpring = easeOutBack(barPopup);

            float holdProgress = SpatialManager.getRotationHoldProgress(screen);
            float barHover = Math.max(screen.topBarHoverProgress, holdProgress > 0.0f ? 1.0f : 0.0f);
            int topBarMainColor = scaleAlpha(getTopBarColor(screen, barHover), barPopupAlpha);
            int topBarGlowColor = getTopBarGlowColor(screen);

            float hiddenBarGap = -screen.getHandleThickness() - 0.045f * sf;
            float barGap = lerp(hiddenBarGap, screen.getHandleGap(), barSpring) + 0.006f * barHover * sf;
            float barThick = screen.getHandleThickness() * Math.clamp(0.75f + 0.25f * barSpring, 0.65f, 1.10f);
            float topY0 = glowStartH + barGap;
            float topY1 = topY0 + barThick;
            float topHalfW = screen.getTopBarHalfWidth() * Math.max(0.70f, 0.70f + 0.30f * barSpring);
            drawHandleBar(
                vertices, handleCenter, right, up,
                -topHalfW, topY0, topHalfW, topY1,
                barHover, barPopupAlpha, topBarMainColor, topBarGlowColor,
                holdProgress
            );

            // Lock Mode Button (placed symmetrically on the left side of the top move bar)
            float btnGap = screen.getFollowButtonGap();
            float btnSize = barThick * 1.15f;
            float btnHalfW = btnSize * 0.5f;
            float followBtnCenterX = topHalfW + btnGap + btnHalfW;
            float lockBtnCenterX = -followBtnCenterX;
            float btnCenterY = (topY0 + topY1) * 0.5f;

            drawLockButton(
                vertices, handleCenter, right, up,
                lockBtnCenterX, btnCenterY, btnSize,
                screen.lockButtonHoverProgress, barPopupAlpha,
                screen.isLocked, screen
            );

            // Follow Mode Button (placed just on the right side of the top move bar)
            drawFollowButton(
                vertices, handleCenter, right, up,
                followBtnCenterX, btnCenterY, btnSize,
                screen.followButtonHoverProgress, barPopupAlpha,
                screen.isFollowingPlayer, screen
            );
        }

        // Four rounded L-shaped corner handles: each corner only pops out when looking near that corner
        if (openAlpha > 0.002f) {
            int[] signsX = { -1, 1, -1, 1 };
            int[] signsY = { 1, 1, -1, -1 };
            for (int i = 0; i < 4; i++) {
                float cPopup = screen.cornerPopupProgress[i];
                if (cPopup > 0.002f) {
                    float cPopupAlpha = smoothstep(0.0f, 0.45f, cPopup) * openAlpha;
                    float cSpring = easeOutBack(cPopup);
                    drawCornerBracket(
                        vertices, handleCenter, right, up, glowStartW, glowStartH,
                        signsX[i], signsY[i],
                        screen.cornerHoverProgress[i], cPopupAlpha, cSpring, screen.chromeColor,
                        screen
                    );
                }
            }
        }

        // 3D rotation axis & plane-of-rotation arrow gizmo when rotation scroll mode is active
        if (openAlpha > 0.002f && screen.currentRotAxis != SpatialScreen.RotAxis.NONE) {
            drawRotationPlaneGizmo(vertices, screen, center, right, up, normal, halfW, halfH);
        }

        // Bottom minimize bar with 3 dots: pops out when looking near bottom, or permanently while minimized
        float minBarPopup = screen.minimizeBarPopupProgress;
        if (minBarPopup > 0.002f) {
            float sf = screen.getScaleFactor();
            float minBarPopupAlpha = smoothstep(0.0f, 0.45f, minBarPopup) * lifeAlpha;
            float minBarSpring = easeOutBack(minBarPopup);
            float minBarHover = screen.minimizeBarHoverProgress;

            float hiddenGap = -screen.getHandleThickness() - 0.045f * sf;
            float barSpring = screen.isMinimized ? 1.0f : minBarSpring;
            float barGap = lerp(hiddenGap, screen.getHandleGap(), barSpring) + 0.006f * minBarHover * sf;
            float barThick = screen.getHandleThickness() * Math.clamp(0.75f + 0.25f * barSpring, 0.65f, 1.10f);
            float bottomY1 = -glowStartH - barGap;
            float bottomY0 = bottomY1 - barThick;
            float bottomHalfW = screen.getBottomBarHalfWidth() * Math.max(0.70f, 0.70f + 0.30f * barSpring);

            drawMinimizeBar(
                vertices, handleCenter, right, up,
                -bottomHalfW, bottomY0, bottomHalfW, bottomY1,
                minBarHover, minBarPopupAlpha, screen
            );
        }
    }

    private static void drawScreenBorder(
        BufferBuilder vertices,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        float halfW,
        float halfH,
        float borderThick,
        int borderRgb,
        float alphaMult
    ) {
        if (alphaMult <= 0.002f || borderThick <= 0.0005f) return;
        int rgb = borderRgb & 0x00FFFFFF;
        int solidColor = scaleAlpha((0xFF << 24) | rgb, alphaMult);
        int softFeather = scaleAlpha((0x3C << 24) | rgb, alphaMult);
        int zeroColor = rgb;

        // Main crisp border band from 0 to borderThick
        drawPerimeterBand(vertices, center, right, up, halfW, halfH, 0.0f, borderThick, solidColor, solidColor);
        // Subtle 6mm anti-aliased outer feather
        drawPerimeterBand(vertices, center, right, up, halfW, halfH, borderThick, borderThick + 0.006f, softFeather, zeroColor);
    }

    private static void drawOuterEdgeGlow(
        BufferBuilder vertices,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        float halfW,
        float halfH,
        int glowRgb,
        float glowStrength
    ) {
        if (glowStrength <= 0.002f) return;
        int rgb = glowRgb & 0x00FFFFFF;
        float[] dists = { 0.0f, 0.009f, 0.024f, 0.052f };
        int[] colors = {
            scaleAlpha((0xD8 << 24) | rgb, glowStrength),
            scaleAlpha((0x58 << 24) | rgb, glowStrength),
            scaleAlpha((0x16 << 24) | rgb, glowStrength),
            rgb
        };

        for (int band = 0; band < 3; band++) {
            drawPerimeterBand(
                vertices, center, right, up,
                halfW, halfH,
                dists[band], dists[band + 1],
                colors[band], colors[band + 1]
            );
        }
    }

    private static void drawPerimeterBand(
        BufferBuilder vertices,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        float halfW,
        float halfH,
        float d0,
        float d1,
        int c0,
        int c1
    ) {
        int cornerSegments = 6;
        // Top edge
        addGradientQuadLocal(
            vertices, center, right, up,
            -halfW, halfH + d0, c0,
            halfW, halfH + d0, c0,
            halfW, halfH + d1, c1,
            -halfW, halfH + d1, c1
        );
        // Bottom edge
        addGradientQuadLocal(
            vertices, center, right, up,
            -halfW, -halfH - d0, c0,
            halfW, -halfH - d0, c0,
            halfW, -halfH - d1, c1,
            -halfW, -halfH - d1, c1
        );
        // Left edge
        addGradientQuadLocal(
            vertices, center, right, up,
            -halfW - d0, -halfH, c0,
            -halfW - d0, halfH, c0,
            -halfW - d1, halfH, c1,
            -halfW - d1, -halfH, c1
        );
        // Right edge
        addGradientQuadLocal(
            vertices, center, right, up,
            halfW + d0, -halfH, c0,
            halfW + d0, halfH, c0,
            halfW + d1, halfH, c1,
            halfW + d1, -halfH, c1
        );

        // Four rounded corner gradient fans
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sy = -1; sy <= 1; sy += 2) {
                float cx = sx * halfW;
                float cy = sy * halfH;
                for (int i = 0; i < cornerSegments; i++) {
                    float a0 = (float) (i * (Math.PI * 0.5) / cornerSegments);
                    float a1 = (float) ((i + 1) * (Math.PI * 0.5) / cornerSegments);
                    float cos0 = (float) Math.cos(a0) * sx;
                    float sin0 = (float) Math.sin(a0) * sy;
                    float cos1 = (float) Math.cos(a1) * sx;
                    float sin1 = (float) Math.sin(a1) * sy;

                    addGradientQuadLocal(
                        vertices, center, right, up,
                        cx + cos0 * d0, cy + sin0 * d0, c0,
                        cx + cos1 * d0, cy + sin1 * d0, c0,
                        cx + cos1 * d1, cy + sin1 * d1, c1,
                        cx + cos0 * d1, cy + sin0 * d1, c1
                    );
                }
            }
        }
    }

    private static float easeInBack(float t) {
        float clamped = Math.clamp(t, 0.0f, 1.0f);
        float c1 = 1.70158f;
        float c3 = c1 + 1.0f;
        return c3 * clamped * clamped * clamped - c1 * clamped * clamped;
    }

    private static float easeOutBack(float t) {
        float clamped = Math.clamp(t, 0.0f, 1.0f);
        float c1 = 2.15f;
        float c3 = c1 + 1.0f;
        float tm1 = clamped - 1.0f;
        return 1.0f + c3 * tm1 * tm1 * tm1 + c1 * tm1 * tm1;
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        float t = Math.clamp((x - edge0) / (edge1 - edge0), 0.0f, 1.0f);
        return t * t * (3.0f - 2.0f * t);
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static int scaleAlpha(int argb, float alphaMultiplier) {
        int a = Math.clamp(Math.round(((argb >>> 24) & 0xFF) * alphaMultiplier), 0, 255);
        return (a << 24) | (argb & 0x00FFFFFF);
    }

    private static int getTopBarColor(SpatialScreen screen, float hoverProgress) {
        int baseRgb = screen.chromeColor & 0x00FFFFFF;
        int restArgb = (0x78 << 24) | baseRgb;
        int hoverArgb = (0xF8 << 24) | (lerpColor(baseRgb, 0xFFFFFF, 0.25f) & 0x00FFFFFF);
        return switch (screen.currentRotAxis) {
            case X -> lerpColor(0xB8FF6B6B, 0xFFFF8585, hoverProgress);
            case Y -> lerpColor(0xB85CFF95, 0xFF80FFAC, hoverProgress);
            case Z -> lerpColor(0xB868B5FF, 0xFF8CC8FF, hoverProgress);
            case NONE -> lerpColor(restArgb, hoverArgb, hoverProgress);
        };
    }

    private static int getTopBarGlowColor(SpatialScreen screen) {
        return switch (screen.currentRotAxis) {
            case X -> 0xFFFF6B6B;
            case Y -> 0xFF5CFF95;
            case Z -> 0xFF68B5FF;
            case NONE -> (0xFF << 24) | (screen.chromeColor & 0x00FFFFFF);
        };
    }

    private static void drawHandleBar(
        BufferBuilder vertices,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        float x0,
        float y0,
        float x1,
        float y1,
        float hoverProgress,
        float popupAlpha,
        int mainColor,
        int glowColor,
        float holdProgress
    ) {
        float expand = 0.004f * hoverProgress;
        float bx0 = x0 - expand;
        float by0 = y0 - expand;
        float bx1 = x1 + expand;
        float by1 = y1 + expand;

        if (holdProgress > 0.0f) {
            // Smooth outward-fading glow while holding right-click
            addPillOuterGlow(vertices, center, right, up, bx0, by0, bx1, by1, 0xFFFF6B6B, popupAlpha * 0.95f);
            // Dark recessed loading bar track
            addPillH(vertices, center, right, up, bx0, by0, bx1, by1, scaleAlpha(0xE0141C28, popupAlpha));

            // Smoothly filling pill progress bar inside the top handle
            float pad = 0.003f;
            float fillMinX = bx0 + pad;
            float fillMaxX = bx1 - pad;
            float fillY0 = by0 + pad;
            float fillY1 = by1 - pad;
            float fillHeight = fillY1 - fillY0;
            float currentMaxX = Math.max(fillMinX + fillHeight, fillMinX + (fillMaxX - fillMinX) * holdProgress);
            int progressColor = scaleAlpha(lerpColor(0xFFFFFFFF, 0xFFFF6B6B, holdProgress), popupAlpha);
            addPillH(vertices, center, right, up, fillMinX, fillY0, currentMaxX, fillY1, progressColor);
            return;
        }

        // Rapidly fading outer glow starting right at the pill edge
        float glowStrength = (0.18f + 0.82f * hoverProgress) * popupAlpha;
        addPillOuterGlow(vertices, center, right, up, bx0, by0, bx1, by1, glowColor, glowStrength);

        // Clean single-layer pill body
        addPillH(vertices, center, right, up, bx0, by0, bx1, by1, mainColor);
    }

    private static void drawLockButton(
        BufferBuilder vertices,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        float cx,
        float cy,
        float size,
        float hoverProgress,
        float popupAlpha,
        boolean isLocked,
        SpatialScreen screen
    ) {
        float half = size * 0.5f;
        float expand = 0.003f * hoverProgress;
        float bx0 = cx - half - expand;
        float by0 = cy - half - expand;
        float bx1 = cx + half + expand;
        float by1 = cy + half + expand;

        int chromeRgb = screen.chromeColor & 0x00FFFFFF;
        int activeAccentRgb = 0xF59E0B; // Vibrant amber / gold for lock

        // Glow
        int glowRgb = isLocked ? activeAccentRgb : chromeRgb;
        float glowStrength = (isLocked ? (0.45f + 0.55f * hoverProgress) : (0.16f + 0.65f * hoverProgress)) * popupAlpha;
        addPillOuterGlow(vertices, center, right, up, bx0, by0, bx1, by1, (0xCC << 24) | glowRgb, glowStrength);

        // Body background
        int restBgArgb = isLocked ? (0xEE << 24) | 0x451A03 : (0xDD << 24) | lerpColor(0x181F2A, chromeRgb, 0.15f);
        int hoverBgArgb = isLocked ? (0xFF << 24) | 0x78350F : (0xF5 << 24) | lerpColor(0x283244, chromeRgb, 0.30f);
        int bgColor = scaleAlpha(lerpColor(restBgArgb, hoverBgArgb, hoverProgress), popupAlpha);
        addPillH(vertices, center, right, up, bx0, by0, bx1, by1, bgColor);

        if (isLocked) {
            float pulse = 0.5f + 0.5f * (float) Math.sin(System.currentTimeMillis() * 0.007);
            int activeRing = scaleAlpha(lerpColor(0xD97706, 0xFBBF24, pulse), popupAlpha * 0.85f);
            addPillOuterGlow(vertices, center, right, up, bx0, by0, bx1, by1, activeRing, 0.35f * popupAlpha);
        }

        // Icon inside button: Padlock
        int iconRestColor = isLocked ? 0xFEF3C7 : 0xD0EEEEEE;
        int iconHoverColor = 0xFFFFFFFF;
        int iconColor = scaleAlpha(lerpColor(iconRestColor, iconHoverColor, hoverProgress), popupAlpha);

        // Padlock body (rounded pill)
        float bodyHalfW = size * 0.26f;
        float bodyY0 = cy - size * 0.28f;
        float bodyY1 = cy + size * 0.05f;
        addPillH(vertices, center, right, up, cx - bodyHalfW, bodyY0, cx + bodyHalfW, bodyY1, iconColor);

        // Keyhole dot inside padlock body
        int keyholeColor = scaleAlpha(isLocked ? 0x451A03 : 0x181F2A, popupAlpha);
        addCircle(vertices, center, right, up, cx, (bodyY0 + bodyY1) * 0.5f, size * 0.055f, keyholeColor);

        // Padlock shackle (arch on top of body)
        float shackleR = size * 0.15f;
        float shackleThick = size * 0.065f;
        float shackleBaseY = bodyY1 - 0.002f;
        float shackleTopY = cy + size * 0.27f;

        if (isLocked) {
            // Closed shackle
            addPillH(vertices, center, right, up, cx - shackleR, shackleBaseY, cx - shackleR + shackleThick, shackleTopY, iconColor);
            addPillH(vertices, center, right, up, cx + shackleR - shackleThick, shackleBaseY, cx + shackleR, shackleTopY, iconColor);
            addPillH(vertices, center, right, up, cx - shackleR, shackleTopY - shackleThick, cx + shackleR, shackleTopY, iconColor);
        } else {
            // Open shackle (raised and swung open to the right)
            addPillH(vertices, center, right, up, cx - shackleR, shackleBaseY, cx - shackleR + shackleThick, shackleTopY + size * 0.06f, iconColor);
            addPillH(vertices, center, right, up, cx - shackleR, shackleTopY + size * 0.06f - shackleThick, cx + shackleR * 0.4f, shackleTopY + size * 0.06f, iconColor);
        }
    }

    private static void drawFollowButton(
        BufferBuilder vertices,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        float cx,
        float cy,
        float size,
        float hoverProgress,
        float popupAlpha,
        boolean isFollowing,
        SpatialScreen screen
    ) {
        float half = size * 0.5f;
        float expand = 0.003f * hoverProgress;
        float bx0 = cx - half - expand;
        float by0 = cy - half - expand;
        float bx1 = cx + half + expand;
        float by1 = cy + half + expand;

        int chromeRgb = screen.chromeColor & 0x00FFFFFF;
        int activeAccentRgb = 0x22D3EE; // Vibrant cyan

        // Glow
        int glowRgb = isFollowing ? activeAccentRgb : chromeRgb;
        float glowStrength = (isFollowing ? (0.45f + 0.55f * hoverProgress) : (0.16f + 0.65f * hoverProgress)) * popupAlpha;
        addPillOuterGlow(vertices, center, right, up, bx0, by0, bx1, by1, (0xCC << 24) | glowRgb, glowStrength);

        // Body background
        int restBgArgb = isFollowing ? (0xEE << 24) | 0x0E3A4B : (0xDD << 24) | lerpColor(0x181F2A, chromeRgb, 0.15f);
        int hoverBgArgb = isFollowing ? (0xFF << 24) | 0x155E75 : (0xF5 << 24) | lerpColor(0x283244, chromeRgb, 0.30f);
        int bgColor = scaleAlpha(lerpColor(restBgArgb, hoverBgArgb, hoverProgress), popupAlpha);
        addPillH(vertices, center, right, up, bx0, by0, bx1, by1, bgColor);

        if (isFollowing) {
            float pulse = 0.5f + 0.5f * (float) Math.sin(System.currentTimeMillis() * 0.007);
            int activeRing = scaleAlpha(lerpColor(0xFF06B6D4, 0xFF38BDF8, pulse), popupAlpha * 0.85f);
            addPillOuterGlow(vertices, center, right, up, bx0, by0, bx1, by1, activeRing, 0.35f * popupAlpha);
        }

        // Icon inside button: A stylish person/player follow icon
        int iconRestColor = isFollowing ? 0xFFE0F7FA : 0xD0EEEEEE;
        int iconHoverColor = 0xFFFFFFFF;
        int iconColor = scaleAlpha(lerpColor(iconRestColor, iconHoverColor, hoverProgress), popupAlpha);

        // Head circle
        float headY = cy + size * 0.17f;
        float headRadius = size * 0.17f * (1.0f + 0.12f * hoverProgress);
        addCircle(vertices, center, right, up, cx, headY, headRadius, iconColor);

        // Torso / shoulders pill
        float torsoY0 = cy - size * 0.32f;
        float torsoY1 = cy - size * 0.05f;
        float torsoHalfW = size * 0.33f;
        addPillH(vertices, center, right, up, cx - torsoHalfW, torsoY0, cx + torsoHalfW, torsoY1, iconColor);

        // Active indicator dots beside the person
        if (isFollowing) {
            float waveAlpha = popupAlpha * (0.6f + 0.4f * (float) Math.sin(System.currentTimeMillis() * 0.008));
            int waveColor = scaleAlpha(0xFF67E8F9, waveAlpha);
            float dotR = size * 0.075f;
            addCircle(vertices, center, right, up, cx - size * 0.38f, cy + size * 0.05f, dotR, waveColor);
            addCircle(vertices, center, right, up, cx + size * 0.38f, cy + size * 0.05f, dotR, waveColor);
        }
    }

    private static void drawMinimizeBar(
        BufferBuilder vertices,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        float x0,
        float y0,
        float x1,
        float y1,
        float hoverProgress,
        float popupAlpha,
        SpatialScreen screen
    ) {
        float expand = 0.004f * hoverProgress;
        float bx0 = x0 - expand;
        float by0 = y0 - expand;
        float bx1 = x1 + expand;
        float by1 = y1 + expand;

        int chromeRgb = screen.chromeColor & 0x00FFFFFF;
        int glowColor = (0xCC << 24) | chromeRgb;
        float glowStrength = (0.20f + 0.80f * hoverProgress) * popupAlpha;

        if (screen.isMinimized) {
            glowStrength = Math.max(glowStrength, 0.45f * popupAlpha);
        }
        addPillOuterGlow(vertices, center, right, up, bx0, by0, bx1, by1, glowColor, glowStrength);

        int baseArgb = (0xDD << 24) | lerpColor(0x181F2A, chromeRgb, 0.15f);
        int hoverArgb = (0xF5 << 24) | lerpColor(0x283244, chromeRgb, 0.30f);
        int mainColor = scaleAlpha(lerpColor(baseArgb, hoverArgb, hoverProgress), popupAlpha);
        addPillH(vertices, center, right, up, bx0, by0, bx1, by1, mainColor);

        // 3 Dots centered in the bar
        float sf = screen.getScaleFactor();
        float midY = (by0 + by1) * 0.5f;
        float dotSpacing = 0.046f * sf;
        float dotRadius = 0.0055f * sf * (1.0f + 0.25f * hoverProgress);

        int dotRestColor = scaleAlpha(0xD0EEEEEE, popupAlpha);
        int dotHoverColor = scaleAlpha(0xFFFFFFFF, popupAlpha);
        int dotColor = lerpColor(dotRestColor, dotHoverColor, hoverProgress);

        if (screen.isMinimized) {
            float pulse = 0.5f + 0.5f * (float) Math.sin(System.currentTimeMillis() * 0.005);
            dotColor = lerpColor(dotColor, scaleAlpha(0xFFFFFFFF, popupAlpha), pulse * 0.5f);
        }

        addCircle(vertices, center, right, up, -dotSpacing, midY, dotRadius, dotColor);
        addCircle(vertices, center, right, up, 0.0f, midY, dotRadius, dotColor);
        addCircle(vertices, center, right, up, dotSpacing, midY, dotRadius, dotColor);
    }

    private static void addCircle(
        BufferBuilder vertices,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        float cx,
        float cy,
        float radius,
        int color
    ) {
        addSemicircleCap(vertices, center, right, up, cx, cy, radius, -1.0f, 0.0f, color);
        addSemicircleCap(vertices, center, right, up, cx, cy, radius, 1.0f, 0.0f, color);
    }

    private static void drawCornerBracket(
        BufferBuilder vertices,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        float halfW,
        float halfH,
        int signX,
        int signY,
        float hoverProgress,
        float popupAlpha,
        float spring,
        int chromeRgb,
        SpatialScreen screen
    ) {
        int baseRgb = chromeRgb & 0x00FFFFFF;
        int restArgb = (0x78 << 24) | baseRgb;
        int hoverArgb = (0xF8 << 24) | (lerpColor(baseRgb, 0xFFFFFF, 0.25f) & 0x00FFFFFF);
        int mainColor = scaleAlpha(lerpColor(restArgb, hoverArgb, hoverProgress), popupAlpha);
        float sf = screen.getScaleFactor();
        float expand = 0.004f * hoverProgress * sf;
        float thickScale = Math.clamp(0.75f + 0.25f * spring, 0.65f, 1.10f);
        float baseHalfThick = screen.getHandleThickness() * 0.5f * thickScale + expand;
        float hiddenCornerGap = -screen.getHandleThickness() - 0.055f * sf;
        float animatedGap = lerp(hiddenCornerGap, screen.getHandleGap(), spring)
            + 0.008f * hoverProgress * sf;
        float armScale = Math.max(0.70f, 0.70f + 0.30f * spring);

        // Rapidly fading outer glow starting right at the L-bracket edge
        float glowStrength = (0.18f + 0.82f * hoverProgress) * popupAlpha;
        addRoundedCornerLOuterGlow(
            vertices, center, right, up,
            halfW, halfH, signX, signY,
            animatedGap, armScale, baseHalfThick,
            baseRgb, glowStrength,
            screen
        );

        // Clean single-layer rounded L-bracket body
        addRoundedCornerL(
            vertices, center, right, up,
            halfW, halfH, signX, signY,
            animatedGap, armScale, baseHalfThick,
            mainColor,
            screen
        );
    }

    private static void addPillOuterGlow(
        BufferBuilder vertices,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        float x0,
        float y0,
        float x1,
        float y1,
        int glowRgb,
        float glowStrength
    ) {
        if (glowStrength <= 0.002f) return;
        float minX = Math.min(x0, x1);
        float maxX = Math.max(x0, x1);
        float minY = Math.min(y0, y1);
        float maxY = Math.max(y0, y1);

        float r = Math.min((maxY - minY) * 0.5f, (maxX - minX) * 0.5f);
        float midY = (minY + maxY) * 0.5f;
        float leftCx = minX + r;
        float rightCx = maxX - r;

        float[] dists = { 0.0f, 0.007f, 0.018f, 0.038f };
        int baseRgb = glowRgb & 0x00FFFFFF;
        int[] colors = {
            scaleAlpha((0xC8 << 24) | baseRgb, glowStrength),
            scaleAlpha((0x50 << 24) | baseRgb, glowStrength),
            scaleAlpha((0x14 << 24) | baseRgb, glowStrength),
            baseRgb
        };

        for (int band = 0; band < 3; band++) {
            float d0 = dists[band];
            float d1 = dists[band + 1];
            int c0 = colors[band];
            int c1 = colors[band + 1];

            if (rightCx > leftCx) {
                // Top straight glow strip
                addGradientQuadLocal(
                    vertices, center, right, up,
                    leftCx, midY + r + d0, c0,
                    rightCx, midY + r + d0, c0,
                    rightCx, midY + r + d1, c1,
                    leftCx, midY + r + d1, c1
                );
                // Bottom straight glow strip
                addGradientQuadLocal(
                    vertices, center, right, up,
                    leftCx, midY - r - d0, c0,
                    rightCx, midY - r - d0, c0,
                    rightCx, midY - r - d1, c1,
                    leftCx, midY - r - d1, c1
                );
            }
            addSemicircleGlowRing(vertices, center, right, up, leftCx, midY, r + d0, r + d1, -1, 0, c0, c1);
            addSemicircleGlowRing(vertices, center, right, up, rightCx, midY, r + d0, r + d1, 1, 0, c0, c1);
        }
    }

    private static void addRoundedCornerLOuterGlow(
        BufferBuilder vertices,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        float halfW,
        float halfH,
        int signX,
        int signY,
        float gap,
        float armScale,
        float halfThick,
        int glowRgb,
        float glowStrength,
        SpatialScreen screen
    ) {
        if (glowStrength <= 0.002f) return;
        float sf = screen.getScaleFactor();
        float thick = screen.getHandleThickness();
        float centerOffset = gap + thick * 0.5f;
        float outerCornerX = halfW + centerOffset;
        float outerCornerY = halfH + centerOffset;
        float armLength = screen.getCornerArmLength();
        float bendRadius = Math.min(0.052f * sf * Math.min(1.0f, armScale + 0.15f), armLength * 0.35f);

        float bendCx = outerCornerX - bendRadius;
        float bendCy = outerCornerY - bendRadius;

        float baseHalfThick = thick * 0.5f;
        float armSpan = (armLength - baseHalfThick * 2.0f) * armScale;
        float horizTipX = outerCornerX - armSpan;
        float vertTipY = outerCornerY - armSpan;

        float rInnerBase = Math.max(0.002f, bendRadius - halfThick);
        float rOuterBase = bendRadius + halfThick;

        float[] dists = { 0.0f, 0.007f, 0.018f, 0.038f };
        int baseRgb = glowRgb & 0x00FFFFFF;
        int[] colors = {
            scaleAlpha((0xC8 << 24) | baseRgb, glowStrength),
            scaleAlpha((0x50 << 24) | baseRgb, glowStrength),
            scaleAlpha((0x14 << 24) | baseRgb, glowStrength),
            baseRgb
        };

        int arcSegments = 10;
        for (int band = 0; band < 3; band++) {
            float d0 = dists[band];
            float d1 = dists[band + 1];
            int c0 = colors[band];
            int c1 = colors[band + 1];

            // 1. Horizontal straight leg outer & inner glow strips
            if (bendCx > horizTipX) {
                addGradientQuadLocal(
                    vertices, center, right, up,
                    signX * horizTipX, signY * (outerCornerY + halfThick + d0), c0,
                    signX * bendCx, signY * (outerCornerY + halfThick + d0), c0,
                    signX * bendCx, signY * (outerCornerY + halfThick + d1), c1,
                    signX * horizTipX, signY * (outerCornerY + halfThick + d1), c1
                );
                addGradientQuadLocal(
                    vertices, center, right, up,
                    signX * horizTipX, signY * (outerCornerY - halfThick - d0), c0,
                    signX * bendCx, signY * (outerCornerY - halfThick - d0), c0,
                    signX * bendCx, signY * (outerCornerY - halfThick - d1), c1,
                    signX * horizTipX, signY * (outerCornerY - halfThick - d1), c1
                );
            }

            // 2. Rounded 90-degree elbow outer & inner glow arcs
            float rOut0 = rOuterBase + d0;
            float rOut1 = rOuterBase + d1;
            float rIn0 = Math.max(0.0f, rInnerBase - d0);
            float rIn1 = Math.max(0.0f, rInnerBase - d1);
            for (int i = 0; i < arcSegments; i++) {
                float a0 = (float) (i * (Math.PI * 0.5) / arcSegments);
                float a1 = (float) ((i + 1) * (Math.PI * 0.5) / arcSegments);
                float sin0 = (float) Math.sin(a0);
                float cos0 = (float) Math.cos(a0);
                float sin1 = (float) Math.sin(a1);
                float cos1 = (float) Math.cos(a1);

                addGradientQuadLocal(
                    vertices, center, right, up,
                    signX * (bendCx + rOut0 * sin0), signY * (bendCy + rOut0 * cos0), c0,
                    signX * (bendCx + rOut1 * sin0), signY * (bendCy + rOut1 * cos0), c1,
                    signX * (bendCx + rOut1 * sin1), signY * (bendCy + rOut1 * cos1), c1,
                    signX * (bendCx + rOut0 * sin1), signY * (bendCy + rOut0 * cos1), c0
                );
                if (rIn0 > 0.0005f) {
                    addGradientQuadLocal(
                        vertices, center, right, up,
                        signX * (bendCx + rIn0 * sin0), signY * (bendCy + rIn0 * cos0), c0,
                        signX * (bendCx + rIn1 * sin0), signY * (bendCy + rIn1 * cos0), c1,
                        signX * (bendCx + rIn1 * sin1), signY * (bendCy + rIn1 * cos1), c1,
                        signX * (bendCx + rIn0 * sin1), signY * (bendCy + rIn0 * cos1), c0
                    );
                }
            }

            // 3. Vertical straight leg outer & inner glow strips
            if (bendCy > vertTipY) {
                addGradientQuadLocal(
                    vertices, center, right, up,
                    signX * (outerCornerX + halfThick + d0), signY * vertTipY, c0,
                    signX * (outerCornerX + halfThick + d1), signY * vertTipY, c1,
                    signX * (outerCornerX + halfThick + d1), signY * bendCy, c1,
                    signX * (outerCornerX + halfThick + d0), signY * bendCy, c0
                );
                addGradientQuadLocal(
                    vertices, center, right, up,
                    signX * (outerCornerX - halfThick - d0), signY * vertTipY, c0,
                    signX * (outerCornerX - halfThick - d1), signY * vertTipY, c1,
                    signX * (outerCornerX - halfThick - d1), signY * bendCy, c1,
                    signX * (outerCornerX - halfThick - d0), signY * bendCy, c0
                );
            }

            // 4. Semicircular end cap glow rings at both tips
            addSemicircleGlowRing(
                vertices, center, right, up,
                signX * horizTipX, signY * outerCornerY,
                halfThick + d0, halfThick + d1,
                -signX, 0, c0, c1
            );
            addSemicircleGlowRing(
                vertices, center, right, up,
                signX * outerCornerX, signY * vertTipY,
                halfThick + d0, halfThick + d1,
                0, -signY, c0, c1
            );
        }
    }

    private static void addSemicircleGlowRing(
        BufferBuilder vertices,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        float cx,
        float cy,
        float r0,
        float r1,
        float dirX,
        float dirY,
        int c0,
        int c1
    ) {
        float perpX = -dirY;
        float perpY = dirX;
        int segments = 8;
        for (int i = 0; i < segments; i++) {
            float a0 = (float) (-Math.PI * 0.5 + i * Math.PI / segments);
            float a1 = (float) (-Math.PI * 0.5 + (i + 1) * Math.PI / segments);

            float dx0 = (float) Math.cos(a0) * dirX + (float) Math.sin(a0) * perpX;
            float dy0 = (float) Math.cos(a0) * dirY + (float) Math.sin(a0) * perpY;
            float dx1 = (float) Math.cos(a1) * dirX + (float) Math.sin(a1) * perpX;
            float dy1 = (float) Math.cos(a1) * dirY + (float) Math.sin(a1) * perpY;

            addGradientQuadLocal(
                vertices, center, right, up,
                cx + r0 * dx0, cy + r0 * dy0, c0,
                cx + r1 * dx0, cy + r1 * dy0, c1,
                cx + r1 * dx1, cy + r1 * dy1, c1,
                cx + r0 * dx1, cy + r0 * dy1, c0
            );
        }
    }

    private static void addRoundedCornerL(
        BufferBuilder vertices,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        float halfW,
        float halfH,
        int signX,
        int signY,
        float gap,
        float armScale,
        float halfThick,
        int color,
        SpatialScreen screen
    ) {
        float sf = screen.getScaleFactor();
        float thick = screen.getHandleThickness();
        float centerOffset = gap + thick * 0.5f;
        float outerCornerX = halfW + centerOffset;
        float outerCornerY = halfH + centerOffset;
        float armLength = screen.getCornerArmLength();
        float bendRadius = Math.min(0.052f * sf * Math.min(1.0f, armScale + 0.15f), armLength * 0.35f);

        // Bend center in quadrant (+1, +1) coordinates
        float bendCx = outerCornerX - bendRadius;
        float bendCy = outerCornerY - bendRadius;

        // Tip centers (inset by base half-thickness so total arm length matches dynamic corner arm length)
        float baseHalfThick = thick * 0.5f;
        float armSpan = (armLength - baseHalfThick * 2.0f) * armScale;
        float horizTipX = outerCornerX - armSpan;
        float vertTipY = outerCornerY - armSpan;

        float rInner = Math.max(0.002f, bendRadius - halfThick);
        float rOuter = bendRadius + halfThick;

        // 1. Horizontal straight leg from horizTipX to bendCx at y = outerCornerY +- halfThick
        if (bendCx > horizTipX) {
            addQuadLocal(
                vertices, center, right, up,
                signX * horizTipX, signY * (outerCornerY - halfThick),
                signX * bendCx, signY * (outerCornerY - halfThick),
                signX * bendCx, signY * (outerCornerY + halfThick),
                signX * horizTipX, signY * (outerCornerY + halfThick),
                color
            );
        }

        // 2. Smooth 90-degree rounded elbow around (bendCx, bendCy)
        int arcSegments = 10;
        for (int i = 0; i < arcSegments; i++) {
            float a0 = (float) (i * (Math.PI * 0.5) / arcSegments);
            float a1 = (float) ((i + 1) * (Math.PI * 0.5) / arcSegments);
            float sin0 = (float) Math.sin(a0);
            float cos0 = (float) Math.cos(a0);
            float sin1 = (float) Math.sin(a1);
            float cos1 = (float) Math.cos(a1);

            addQuadLocal(
                vertices, center, right, up,
                signX * (bendCx + rInner * sin0), signY * (bendCy + rInner * cos0),
                signX * (bendCx + rOuter * sin0), signY * (bendCy + rOuter * cos0),
                signX * (bendCx + rOuter * sin1), signY * (bendCy + rOuter * cos1),
                signX * (bendCx + rInner * sin1), signY * (bendCy + rInner * cos1),
                color
            );
        }

        // 3. Vertical straight leg from vertTipY to bendCy at x = outerCornerX +- halfThick
        if (bendCy > vertTipY) {
            addQuadLocal(
                vertices, center, right, up,
                signX * (outerCornerX - halfThick), signY * vertTipY,
                signX * (outerCornerX + halfThick), signY * vertTipY,
                signX * (outerCornerX + halfThick), signY * bendCy,
                signX * (outerCornerX - halfThick), signY * bendCy,
                color
            );
        }

        // 4. Semicircular end cap at horizontal tip (pointing in -signX direction)
        addSemicircleCap(
            vertices, center, right, up,
            signX * horizTipX, signY * outerCornerY,
            halfThick, -signX, 0, color
        );

        // 5. Semicircular end cap at vertical tip (pointing in -signY direction)
        addSemicircleCap(
            vertices, center, right, up,
            signX * outerCornerX, signY * vertTipY,
            halfThick, 0, -signY, color
        );
    }

    private static void addPillH(
        BufferBuilder vertices,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        float x0,
        float y0,
        float x1,
        float y1,
        int color
    ) {
        float minX = Math.min(x0, x1);
        float maxX = Math.max(x0, x1);
        float minY = Math.min(y0, y1);
        float maxY = Math.max(y0, y1);

        float r = Math.min((maxY - minY) * 0.5f, (maxX - minX) * 0.5f);
        float midY = (minY + maxY) * 0.5f;
        float leftCx = minX + r;
        float rightCx = maxX - r;

        if (rightCx > leftCx) {
            addRect(vertices, center, right, up, leftCx, minY, rightCx, maxY, color);
        }
        addSemicircleCap(vertices, center, right, up, leftCx, midY, r, -1, 0, color);
        addSemicircleCap(vertices, center, right, up, rightCx, midY, r, 1, 0, color);
    }

    private static void addSemicircleCap(
        BufferBuilder vertices,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        float cx,
        float cy,
        float radius,
        float dirX,
        float dirY,
        int color
    ) {
        if (radius <= 0.0f) return;
        float perpX = -dirY;
        float perpY = dirX;
        int pairs = 5;
        for (int i = 0; i < pairs; i++) {
            float a0 = (float) (-Math.PI * 0.5 + (i * 2) * Math.PI / (pairs * 2));
            float a1 = (float) (-Math.PI * 0.5 + (i * 2 + 1) * Math.PI / (pairs * 2));
            float a2 = (float) (-Math.PI * 0.5 + (i * 2 + 2) * Math.PI / (pairs * 2));

            float x0 = cx + radius * ((float) Math.cos(a0) * dirX + (float) Math.sin(a0) * perpX);
            float y0 = cy + radius * ((float) Math.cos(a0) * dirY + (float) Math.sin(a0) * perpY);
            float x1 = cx + radius * ((float) Math.cos(a1) * dirX + (float) Math.sin(a1) * perpX);
            float y1 = cy + radius * ((float) Math.cos(a1) * dirY + (float) Math.sin(a1) * perpY);
            float x2 = cx + radius * ((float) Math.cos(a2) * dirX + (float) Math.sin(a2) * perpX);
            float y2 = cy + radius * ((float) Math.cos(a2) * dirY + (float) Math.sin(a2) * perpY);

            addQuadLocal(vertices, center, right, up, cx, cy, x0, y0, x1, y1, x2, y2, color);
        }
    }

    private static void drawRotationPlaneGizmo(
        BufferBuilder vertices,
        SpatialScreen screen,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        Vector3f normal,
        float halfW,
        float halfH
    ) {
        Vector3f axis;
        Vector3f planeU;
        Vector3f planeV;
        int baseRgb;
        float startDeg;
        float endDeg;

        switch (screen.currentRotAxis) {
            case X -> {
                // Pitch around local X (right): plane of rotation is (normal, up)
                axis = right;
                planeU = normal;
                planeV = up;
                baseRgb = 0xFF6B6B;
                startDeg = -60.0f;
                endDeg = 60.0f;
            }
            case Y -> {
                // Yaw around local Y (up): plane of rotation is (normal, right)
                axis = up;
                planeU = normal;
                planeV = right;
                baseRgb = 0x5CFF95;
                startDeg = -60.0f;
                endDeg = 60.0f;
            }
            case Z -> {
                // Roll around local Z (normal): plane of rotation is (right, up)
                axis = normal;
                planeU = up;
                planeV = right;
                baseRgb = 0x68B5FF;
                startDeg = -56.0f;
                endDeg = 56.0f;
            }
            default -> {
                return;
            }
        }

        int bodyColor = (0xF2 << 24) | (lerpColor(baseRgb, 0xFFFFFF, 0.32f) & 0x00FFFFFF);

        // 1. Subtle dashed pivot axis line with soft outward-fading gradient glow
        float axisHalfLen = (screen.currentRotAxis == SpatialScreen.RotAxis.X ? halfW : halfH) + 0.16f;
        Vector3f axisPerp = screen.currentRotAxis == SpatialScreen.RotAxis.Z ? right : normal;
        int dashes = 9;
        int dashCoreCol = (0xB0 << 24) | (lerpColor(baseRgb, 0xFFFFFF, 0.25f) & 0x00FFFFFF);
        int dashEdgeCol = (0x68 << 24) | baseRgb;
        int dashZeroCol = baseRgb;
        for (int i = 0; i < dashes; i++) {
            if (i % 2 == 1) continue;
            float t0 = -axisHalfLen + (2.0f * axisHalfLen * i) / dashes;
            float t1 = -axisHalfLen + (2.0f * axisHalfLen * (i + 1)) / dashes;
            Vec3 p0 = offset3D(center, axis, t0, normal, 0.012f);
            Vec3 p1 = offset3D(center, axis, t1, normal, 0.012f);
            addRibbonGlowSegment3D(vertices, p0, p1, axisPerp, 0.0045f, 0.016f, dashCoreCol, dashEdgeCol, dashZeroCol);
        }

        // 2. Curved rotation-plane arc with arrowheads at both ends using smooth fading outer glow
        Vec3 arcOrigin = screen.currentRotAxis == SpatialScreen.RotAxis.Z
            ? offset3D(center, normal, 0.025f, up, 0.0f)
            : center;
        float radius = Math.min(halfW, halfH) * 0.62f;
        drawPlaneOfRotationArc(
            vertices, arcOrigin, planeU, planeV, axis,
            radius, startDeg, endDeg, 0.013f, 0.056f,
            bodyColor, baseRgb
        );

        // 3. Compact companion rotation-plane arrow right above the TOP_BAR handle
        float borderOff = (screen.borderEnabled && screen.borderOpacity > 0.002f) ? screen.borderThickness : 0.0f;
        float topBarY = halfH + borderOff + SpatialScreen.HANDLE_GAP + SpatialScreen.HANDLE_THICKNESS + 0.085f;
        Vec3 badgeOrigin = offset3D(localPoint(center, right, up, 0.0f, topBarY), normal, 0.02f, up, 0.0f);
        drawPlaneOfRotationArc(
            vertices, badgeOrigin, planeU, planeV, axis,
            0.092f, -66.0f, 66.0f, 0.0085f, 0.032f,
            bodyColor, baseRgb
        );

        // 4. Degree Change Counter pill right next to the top-bar rotation arrow (+15°, -15°, +0°, etc.)
        drawRotationDeltaCounter3D(
            vertices, screen, center, right, up, normal,
            0.22f, topBarY, baseRgb, bodyColor
        );
    }

    private static void drawPlaneOfRotationArc(
        BufferBuilder vertices,
        Vec3 origin,
        Vector3f planeU,
        Vector3f planeV,
        Vector3f axis,
        float radius,
        float startDeg,
        float endDeg,
        float halfThickness,
        float arrowSize,
        int bodyColor,
        int glowRgb
    ) {
        int segments = 24;
        float startRad = (float) Math.toRadians(startDeg);
        float endRad = (float) Math.toRadians(endDeg);

        float[] glowDists = { 0.0f, halfThickness * 0.65f, halfThickness * 1.55f, halfThickness * 2.95f };
        int rgb = glowRgb & 0x00FFFFFF;
        int[] glowCols = {
            (0xC0 << 24) | rgb,
            (0x4E << 24) | rgb,
            (0x14 << 24) | rgb,
            rgb
        };

        for (int i = 0; i < segments; i++) {
            float a0 = startRad + (endRad - startRad) * i / segments;
            float a1 = startRad + (endRad - startRad) * (i + 1) / segments;

            Vector3f radial0 = combine(planeU, (float) Math.cos(a0), planeV, (float) Math.sin(a0));
            Vector3f radial1 = combine(planeU, (float) Math.cos(a1), planeV, (float) Math.sin(a1));

            // Rapidly fading outward & inward gradient glow bands starting right from the arc edge
            for (int b = 0; b < 3; b++) {
                float rOut0 = radius + halfThickness + glowDists[b];
                float rOut1 = radius + halfThickness + glowDists[b + 1];
                addArcGradientBand(vertices, origin, radial0, radial1, rOut0, rOut1, glowCols[b], glowCols[b + 1]);

                float rIn0 = Math.max(0.002f, radius - halfThickness - glowDists[b]);
                float rIn1 = Math.max(0.002f, radius - halfThickness - glowDists[b + 1]);
                addArcGradientBand(vertices, origin, radial0, radial1, rIn0, rIn1, glowCols[b], glowCols[b + 1]);
            }

            // Clean single-layer arc body (just like the screen and corner handles)
            addArcStripSegment(vertices, origin, radial0, radial1, radius, halfThickness, bodyColor);
        }

        // Bidirectional arrowheads at both ends of the arc with matching rapidly fading outer glow
        drawPlaneArrowHead(vertices, origin, planeU, planeV, axis, radius, endRad, 1.0f, arrowSize, bodyColor, rgb);
        drawPlaneArrowHead(vertices, origin, planeU, planeV, axis, radius, startRad, -1.0f, arrowSize, bodyColor, rgb);
    }

    private static void drawPlaneArrowHead(
        BufferBuilder vertices,
        Vec3 origin,
        Vector3f planeU,
        Vector3f planeV,
        Vector3f axis,
        float radius,
        float angleRad,
        float tangentSign,
        float size,
        int bodyColor,
        int glowRgb
    ) {
        float cos = (float) Math.cos(angleRad);
        float sin = (float) Math.sin(angleRad);
        Vector3f radial = combine(planeU, cos, planeV, sin);
        Vector3f tangent = combine(planeU, -sin * tangentSign, planeV, cos * tangentSign);

        Vec3 base = offset3D(origin, radial, radius, axis, 0.0f);
        float tipLen = size * 1.22f;
        float wing = size * 0.58f;
        Vec3 tip = offset3D(base, tangent, tipLen, axis, 0.0f);
        Vec3 backCenter = offset3D(base, tangent, -size * 0.12f, axis, 0.0f);
        Vec3 wingPos = offset3D(backCenter, radial, wing, axis, 0.0f);
        Vec3 wingNeg = offset3D(backCenter, radial, -wing, axis, 0.0f);

        int rgb = glowRgb & 0x00FFFFFF;
        float[] gScale = { 0.0f, 0.18f, 0.42f, 0.80f };
        int[] gCols = {
            (0xC0 << 24) | rgb,
            (0x4E << 24) | rgb,
            (0x14 << 24) | rgb,
            rgb
        };

        for (int b = 0; b < 3; b++) {
            float s0 = gScale[b];
            float s1 = gScale[b + 1];
            int c0 = gCols[b];
            int c1 = gCols[b + 1];

            Vec3 t0 = offset3D(tip, tangent, size * s0, axis, 0.0f);
            Vec3 t1 = offset3D(tip, tangent, size * s1, axis, 0.0f);
            Vec3 wp0 = offset3D(wingPos, radial, size * s0, tangent, -size * s0 * 0.4f);
            Vec3 wp1 = offset3D(wingPos, radial, size * s1, tangent, -size * s1 * 0.4f);
            Vec3 wn0 = offset3D(wingNeg, radial, -size * s0, tangent, -size * s0 * 0.4f);
            Vec3 wn1 = offset3D(wingNeg, radial, -size * s1, tangent, -size * s1 * 0.4f);

            addGradientQuad3D(vertices, t0, wp0, wp1, t1, c0, c0, c1, c1);
            addGradientQuad3D(vertices, t0, t1, wn1, wn0, c0, c1, c1, c0);
            addGradientQuad3D(vertices, wp0, wn0, wn1, wp1, c0, c0, c1, c1);
        }

        // Clean single-layer arrowhead body
        addQuad3D(vertices, tip, wingPos, backCenter, wingNeg, bodyColor);
    }

    private static void addArcGradientBand(
        BufferBuilder vertices,
        Vec3 origin,
        Vector3f radial0,
        Vector3f radial1,
        float r0,
        float r1,
        int c0,
        int c1
    ) {
        addGradientQuad3D(
            vertices,
            offset3D(origin, radial0, r0, radial0, 0.0f),
            offset3D(origin, radial0, r1, radial0, 0.0f),
            offset3D(origin, radial1, r1, radial1, 0.0f),
            offset3D(origin, radial1, r0, radial1, 0.0f),
            c0, c1, c1, c0
        );
    }

    private static void addRibbonGlowSegment3D(
        BufferBuilder vertices,
        Vec3 p0,
        Vec3 p1,
        Vector3f widthDir,
        float coreHalfW,
        float glowHalfW,
        int coreColor,
        int edgeColor,
        int zeroColor
    ) {
        Vec3 p0InL = offset3D(p0, widthDir, -coreHalfW, widthDir, 0.0f);
        Vec3 p0InR = offset3D(p0, widthDir, coreHalfW, widthDir, 0.0f);
        Vec3 p1InL = offset3D(p1, widthDir, -coreHalfW, widthDir, 0.0f);
        Vec3 p1InR = offset3D(p1, widthDir, coreHalfW, widthDir, 0.0f);
        Vec3 p0OutL = offset3D(p0, widthDir, -glowHalfW, widthDir, 0.0f);
        Vec3 p0OutR = offset3D(p0, widthDir, glowHalfW, widthDir, 0.0f);
        Vec3 p1OutL = offset3D(p1, widthDir, -glowHalfW, widthDir, 0.0f);
        Vec3 p1OutR = offset3D(p1, widthDir, glowHalfW, widthDir, 0.0f);

        addGradientQuad3D(vertices, p0InL, p0OutL, p1OutL, p1InL, edgeColor, zeroColor, zeroColor, edgeColor);
        addGradientQuad3D(vertices, p0InR, p1InR, p1OutR, p0OutR, edgeColor, edgeColor, zeroColor, zeroColor);
        addQuad3D(vertices, p0InL, p0InR, p1InR, p1InL, coreColor);
    }

    private static void addGradientQuad3D(
        BufferBuilder vertices,
        Vec3 p0,
        Vec3 p1,
        Vec3 p2,
        Vec3 p3,
        int c0,
        int c1,
        int c2,
        int c3
    ) {
        addColorVertex(vertices, p0, c0);
        addColorVertex(vertices, p1, c1);
        addColorVertex(vertices, p2, c2);
        addColorVertex(vertices, p3, c3);
    }

    private static void drawRotationDeltaCounter3D(
        BufferBuilder vertices,
        SpatialScreen screen,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        Vector3f normal,
        float localCenterX,
        float localCenterY,
        int glowRgb,
        int textColor
    ) {
        float delta = screen.axisDeltaDeg;
        String sign = delta >= -0.04f ? "+" : "-";
        float absDelta = Math.abs(delta);
        String numberStr;
        if (Math.abs(absDelta - Math.round(absDelta)) < 0.08f) {
            numberStr = Integer.toString(Math.round(absDelta));
        } else {
            numberStr = String.format(java.util.Locale.ROOT, "%.1f", absDelta);
        }
        String label = sign + numberStr + "o";

        float charW = 0.024f;
        float charH = 0.040f;
        float charGap = 0.008f;
        float stroke = 0.0046f;
        float totalTextW = label.length() * charW + (label.length() - 1) * charGap;

        float pillHalfW = totalTextW * 0.5f + 0.026f;
        float pillHalfH = charH * 0.5f + 0.018f;
        Vec3 badgePlaneCenter = offset3D(center, normal, 0.018f, normal, 0.0f);

        // Soft outward-fading glow + dark glass pill background
        addPillOuterGlow(
            vertices, badgePlaneCenter, right, up,
            localCenterX - pillHalfW, localCenterY - pillHalfH,
            localCenterX + pillHalfW, localCenterY + pillHalfH,
            glowRgb, 0.85f
        );
        addPillH(
            vertices, badgePlaneCenter, right, up,
            localCenterX - pillHalfW, localCenterY - pillHalfH,
            localCenterX + pillHalfW, localCenterY + pillHalfH,
            0xE0101622
        );

        Vec3 textPlaneCenter = offset3D(center, normal, 0.021f, normal, 0.0f);
        float startX = localCenterX - totalTextW * 0.5f;
        float bottomY = localCenterY - charH * 0.5f;
        for (int i = 0; i < label.length(); i++) {
            float cx = startX + i * (charW + charGap);
            drawVectorChar(
                vertices, textPlaneCenter, right, up,
                label.charAt(i), cx, bottomY, charW, charH, stroke, textColor
            );
        }
    }

    private static void drawVectorChar(
        BufferBuilder vertices,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        char ch,
        float x,
        float y,
        float w,
        float h,
        float t,
        int col
    ) {
        float midY = y + (h - t) * 0.5f;
        float topY = y + h - t;
        float rightX = x + w - t;

        if (ch == '+') {
            float midX = x + (w - t) * 0.5f;
            addRect(vertices, center, right, up, x + t * 0.3f, midY, x + w - t * 0.3f, midY + t, col);
            addRect(vertices, center, right, up, midX, y + h * 0.18f, midX + t, y + h * 0.82f, col);
            return;
        }
        if (ch == '-') {
            addRect(vertices, center, right, up, x + t * 0.3f, midY, x + w - t * 0.3f, midY + t, col);
            return;
        }
        if (ch == '.') {
            float midX = x + (w - t) * 0.5f;
            addRect(vertices, center, right, up, midX, y, midX + t * 1.2f, y + t * 1.2f, col);
            return;
        }
        if (ch == 'o') {
            // Degree symbol ring in upper-left of cell
            float degSize = w * 0.62f;
            float dx = x;
            float dy = y + h - degSize;
            float dt = t * 0.85f;
            addRect(vertices, center, right, up, dx, dy + degSize - dt, dx + degSize, dy + degSize, col);
            addRect(vertices, center, right, up, dx, dy, dx + degSize, dy + dt, col);
            addRect(vertices, center, right, up, dx, dy, dx + dt, dy + degSize, col);
            addRect(vertices, center, right, up, dx + degSize - dt, dy, dx + degSize, dy + degSize, col);
            return;
        }

        // 7-segment digits 0..9: bitmask [top, topRight, bottomRight, bottom, bottomLeft, topLeft, middle]
        int mask = switch (ch) {
            case '0' -> 0b1111110;
            case '1' -> 0b0110000;
            case '2' -> 0b1101101;
            case '3' -> 0b1111001;
            case '4' -> 0b0110011;
            case '5' -> 0b1011011;
            case '6' -> 0b1011111;
            case '7' -> 0b1110000;
            case '8' -> 0b1111111;
            case '9' -> 0b1111011;
            default -> 0;
        };
        if ((mask & 0b1000000) != 0) addRect(vertices, center, right, up, x, topY, x + w, y + h, col);
        if ((mask & 0b0100000) != 0) addRect(vertices, center, right, up, rightX, midY, x + w, y + h, col);
        if ((mask & 0b0010000) != 0) addRect(vertices, center, right, up, rightX, y, x + w, midY + t, col);
        if ((mask & 0b0001000) != 0) addRect(vertices, center, right, up, x, y, x + w, y + t, col);
        if ((mask & 0b0000100) != 0) addRect(vertices, center, right, up, x, y, x + t, midY + t, col);
        if ((mask & 0b0000010) != 0) addRect(vertices, center, right, up, x, midY, x + t, y + h, col);
        if ((mask & 0b0000001) != 0) addRect(vertices, center, right, up, x, midY, x + w, midY + t, col);
    }

    private static void addArcStripSegment(
        BufferBuilder vertices,
        Vec3 origin,
        Vector3f radial0,
        Vector3f radial1,
        float radius,
        float halfThickness,
        int color
    ) {
        float rIn = radius - halfThickness;
        float rOut = radius + halfThickness;
        addQuad3D(
            vertices,
            offset3D(origin, radial0, rIn, radial0, 0.0f),
            offset3D(origin, radial0, rOut, radial0, 0.0f),
            offset3D(origin, radial1, rOut, radial1, 0.0f),
            offset3D(origin, radial1, rIn, radial1, 0.0f),
            color
        );
    }

    private static void addRibbonSegment3D(
        BufferBuilder vertices,
        Vec3 p0,
        Vec3 p1,
        Vector3f widthDir,
        float halfWidth,
        int color
    ) {
        addQuad3D(
            vertices,
            offset3D(p0, widthDir, -halfWidth, widthDir, 0.0f),
            offset3D(p0, widthDir, halfWidth, widthDir, 0.0f),
            offset3D(p1, widthDir, halfWidth, widthDir, 0.0f),
            offset3D(p1, widthDir, -halfWidth, widthDir, 0.0f),
            color
        );
    }

    private static Vector3f combine(Vector3f a, float scaleA, Vector3f b, float scaleB) {
        return new Vector3f(
            a.x * scaleA + b.x * scaleB,
            a.y * scaleA + b.y * scaleB,
            a.z * scaleA + b.z * scaleB
        );
    }

    private static Vec3 offset3D(Vec3 base, Vector3f dirA, float scaleA, Vector3f dirB, float scaleB) {
        return base.add(
            dirA.x * scaleA + dirB.x * scaleB,
            dirA.y * scaleA + dirB.y * scaleB,
            dirA.z * scaleA + dirB.z * scaleB
        );
    }

    private static void addGradientQuadLocal(
        BufferBuilder vertices,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        float x0,
        float y0,
        int c0,
        float x1,
        float y1,
        int c1,
        float x2,
        float y2,
        int c2,
        float x3,
        float y3,
        int c3
    ) {
        addLocalColorVertex(vertices, center, right, up, x0, y0, c0);
        addLocalColorVertex(vertices, center, right, up, x1, y1, c1);
        addLocalColorVertex(vertices, center, right, up, x2, y2, c2);
        addLocalColorVertex(vertices, center, right, up, x3, y3, c3);
    }

    private static void addQuadLocal(
        BufferBuilder vertices,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        float x0,
        float y0,
        float x1,
        float y1,
        float x2,
        float y2,
        float x3,
        float y3,
        int color
    ) {
        addLocalColorVertex(vertices, center, right, up, x0, y0, color);
        addLocalColorVertex(vertices, center, right, up, x1, y1, color);
        addLocalColorVertex(vertices, center, right, up, x2, y2, color);
        addLocalColorVertex(vertices, center, right, up, x3, y3, color);
    }

    private static void addQuad3D(
        BufferBuilder vertices,
        Vec3 p0,
        Vec3 p1,
        Vec3 p2,
        Vec3 p3,
        int color
    ) {
        addColorVertex(vertices, p0, color);
        addColorVertex(vertices, p1, color);
        addColorVertex(vertices, p2, color);
        addColorVertex(vertices, p3, color);
    }

    private static int lerpColor(int c0, int c1, float t) {
        float clamped = Math.clamp(t, 0.0f, 1.0f);
        int a = (int) (((c0 >>> 24) & 0xFF) + (((c1 >>> 24) & 0xFF) - ((c0 >>> 24) & 0xFF)) * clamped);
        int r = (int) (((c0 >>> 16) & 0xFF) + (((c1 >>> 16) & 0xFF) - ((c0 >>> 16) & 0xFF)) * clamped);
        int g = (int) (((c0 >>> 8) & 0xFF) + (((c1 >>> 8) & 0xFF) - ((c0 >>> 8) & 0xFF)) * clamped);
        int b = (int) ((c0 & 0xFF) + ((c1 & 0xFF) - (c0 & 0xFF)) * clamped);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static void addRect(
        BufferBuilder vertices,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        float x0,
        float y0,
        float x1,
        float y1,
        int argbColor
    ) {
        float minX = Math.min(x0, x1);
        float maxX = Math.max(x0, x1);
        float minY = Math.min(y0, y1);
        float maxY = Math.max(y0, y1);

        addLocalColorVertex(vertices, center, right, up, minX, maxY, argbColor);
        addLocalColorVertex(vertices, center, right, up, minX, minY, argbColor);
        addLocalColorVertex(vertices, center, right, up, maxX, minY, argbColor);
        addLocalColorVertex(vertices, center, right, up, maxX, maxY, argbColor);
    }

    private static void addLocalColorVertex(
        BufferBuilder vertices,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        float localX,
        float localY,
        int color
    ) {
        float wx = (float) center.x + right.x * localX + up.x * localY;
        float wy = (float) center.y + right.y * localX + up.y * localY;
        float wz = (float) center.z + right.z * localX + up.z * localY;
        vertices.addVertex(wx, wy, wz).setColor(color);
    }

    private static Vec3 localPoint(Vec3 center, Vector3f right, Vector3f up, float localX, float localY) {
        return center.add(
            right.x * localX + up.x * localY,
            right.y * localX + up.y * localY,
            right.z * localX + up.z * localY
        );
    }

    private static void addVertex(BufferBuilder vertices, Vec3 point, float u, float v, int color) {
        vertices.addVertex((float) point.x, (float) point.y, (float) point.z)
            .setUv(u, v)
            .setColor(color);
    }

    private static void addColorVertex(BufferBuilder vertices, Vec3 point, int color) {
        vertices.addVertex((float) point.x, (float) point.y, (float) point.z)
            .setColor(color);
    }

    private static void drawTextured(
        GpuBufferSlice dynamicTransform,
        com.mojang.renderpearl.api.textures.GpuTextureView texture,
        com.mojang.renderpearl.api.textures.GpuSampler sampler,
        GpuBuffer vertexBuffer,
        int indexCount
    ) {
        RenderTarget target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        try (RenderPass pass = encoder.createRenderPass(
            () -> "spatialweb world screen",
            target.getColorTextureView(),
            Optional.empty(),
            target.getDepthTextureView(),
            OptionalDouble.empty()
        )) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(TEXTURED_TESTED));
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("DynamicTransforms", dynamicTransform);
            pass.setUniform("Sampler0", texture, sampler);
            var sequentialBuffer = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
            pass.setIndexBuffer(sequentialBuffer.getBuffer(indexCount), sequentialBuffer.type());
            pass.setVertexBuffer(0, vertexBuffer.slice());
            pass.drawIndexed(indexCount, 1, 0, 0, 0);
        }
    }

    private static void drawBacking(
        GpuBufferSlice dynamicTransform,
        GpuBuffer vertexBuffer,
        int indexCount
    ) {
        RenderTarget target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        try (RenderPass pass = encoder.createRenderPass(
            () -> "spatialweb world screen backing",
            target.getColorTextureView(),
            Optional.empty(),
            target.getDepthTextureView(),
            OptionalDouble.empty()
        )) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(BACKING_TESTED));
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("DynamicTransforms", dynamicTransform);
            var sequentialBuffer = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
            pass.setIndexBuffer(sequentialBuffer.getBuffer(indexCount), sequentialBuffer.type());
            pass.setVertexBuffer(0, vertexBuffer.slice());
            pass.drawIndexed(indexCount, 1, 0, 0, 0);
        }
    }

    public static final boolean TRANSLUCENT_ENTITY_MOD_LOADED =
        net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("skinlayers3d")
        || net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("entity_model_features")
        || net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("entity_texture_features");

    public static boolean isTranslucentEntityModLoaded() {
        return TRANSLUCENT_ENTITY_MOD_LOADED;
    }

    private static void drawColored(
        GpuBufferSlice dynamicTransform,
        GpuBuffer vertexBuffer,
        int indexCount
    ) {
        RenderTarget target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        try (RenderPass pass = encoder.createRenderPass(
            () -> "spatialweb world screen chrome",
            target.getColorTextureView(),
            Optional.empty(),
            target.getDepthTextureView(),
            OptionalDouble.empty()
        )) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(COLOR_TESTED));
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("DynamicTransforms", dynamicTransform);
            var sequentialBuffer = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
            pass.setIndexBuffer(sequentialBuffer.getBuffer(indexCount), sequentialBuffer.type());
            pass.setVertexBuffer(0, vertexBuffer.slice());
            pass.drawIndexed(indexCount, 1, 0, 0, 0);
        }
    }

}
