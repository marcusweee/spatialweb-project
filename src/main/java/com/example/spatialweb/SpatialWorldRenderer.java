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
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderPassRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;

public final class SpatialWorldRenderer {
    private static final RenderPipeline.Snippet WORLD_TEXTURED_SNIPPET = RenderPipeline.builder()
        .withBindGroupLayout(net.minecraft.client.renderer.BindGroupLayouts.PROJECTION)
        .withBindGroupLayout(net.minecraft.client.renderer.BindGroupLayouts.DYNAMIC_TRANSFORMS)
        .withBindGroupLayout(net.minecraft.client.renderer.BindGroupLayouts.SAMPLER0)
        .withVertexShader("core/position_tex_color")
        .withFragmentShader("core/position_tex_color")
        .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
        .buildSnippet();

    private static final RenderPipeline.Snippet WORLD_COLOR_SNIPPET = RenderPipeline.builder()
        .withBindGroupLayout(net.minecraft.client.renderer.BindGroupLayouts.PROJECTION)
        .withBindGroupLayout(net.minecraft.client.renderer.BindGroupLayouts.DYNAMIC_TRANSFORMS)
        .withVertexShader("core/gui")
        .withFragmentShader("core/gui")
        .withVertexBinding(0, DefaultVertexFormat.POSITION_COLOR)
        .buildSnippet();

    private static final RenderPipeline TEXTURED_TESTED = RenderPipeline.builder(
            WORLD_TEXTURED_SNIPPET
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
            WORLD_COLOR_SNIPPET
        )
        .withLocation(Identifier.fromNamespaceAndPath("spatialweb", "world_screen_backing"))
        .withColorTargetState(new com.mojang.renderpearl.api.pipeline.ColorTargetState(
            BlendFunction.TRANSLUCENT
        ))
        .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false))
        .withCull(false)
        .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
        .build();

    private static final RenderPipeline COLOR_TESTED = RenderPipeline.builder(
            WORLD_COLOR_SNIPPET
        )
        .withLocation(Identifier.fromNamespaceAndPath("spatialweb", "world_screen_chrome"))
        .withColorTargetState(new com.mojang.renderpearl.api.pipeline.ColorTargetState(
            BlendFunction.TRANSLUCENT
        ))
        .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false))
        .withCull(false)
        .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
        .build();

    private static final RenderPipeline TEXTURED_SHADER = RenderPipeline.builder(
            WORLD_TEXTURED_SNIPPET
        )
        .withLocation(Identifier.fromNamespaceAndPath("spatialweb", "world_screen_shader"))
        .withColorTargetState(new com.mojang.renderpearl.api.pipeline.ColorTargetState(
            BlendFunction.TRANSLUCENT
        ))
        .withDepthStencilState(new DepthStencilState(CompareOp.ALWAYS_PASS, false))
        .withCull(false)
        .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
        .build();

    private static final RenderPipeline BACKING_SHADER = RenderPipeline.builder(
            WORLD_COLOR_SNIPPET
        )
        .withLocation(Identifier.fromNamespaceAndPath("spatialweb", "world_screen_backing_shader"))
        .withColorTargetState(new com.mojang.renderpearl.api.pipeline.ColorTargetState(
            BlendFunction.TRANSLUCENT
        ))
        .withDepthStencilState(new DepthStencilState(CompareOp.ALWAYS_PASS, false))
        .withCull(false)
        .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
        .build();

    private static final RenderPipeline COLOR_SHADER = RenderPipeline.builder(
            WORLD_COLOR_SNIPPET
        )
        .withLocation(Identifier.fromNamespaceAndPath("spatialweb", "world_screen_chrome_shader"))
        .withColorTargetState(new com.mojang.renderpearl.api.pipeline.ColorTargetState(
            BlendFunction.TRANSLUCENT
        ))
        .withDepthStencilState(new DepthStencilState(CompareOp.ALWAYS_PASS, false))
        .withCull(false)
        .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
        .build();

    private static final Object IRIS_API_INSTANCE;
    private static final Method IRIS_IS_SHADER_PACK_IN_USE;

    static {
        Object api = null;
        Method method = null;
        if (net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("iris")) {
            try {
                Class<?> irisApiClass = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
                Method getInstance = irisApiClass.getMethod("getInstance");
                api = getInstance.invoke(null);
                method = irisApiClass.getMethod("isShaderPackInUse");
                method.setAccessible(true);

                @SuppressWarnings({"unchecked", "rawtypes"})
                Class<? extends Enum> programEnum = (Class<? extends Enum>) Class.forName("net.irisshaders.iris.api.v0.IrisProgram");
                Method assignPipeline = irisApiClass.getMethod("assignPipeline", RenderPipeline.class, programEnum);
                Object texturedProgram = Enum.valueOf(programEnum, "TEXTURED");
                Object basicProgram = Enum.valueOf(programEnum, "BASIC");
                assignPipeline.invoke(api, TEXTURED_TESTED, texturedProgram);
                assignPipeline.invoke(api, BACKING_TESTED, basicProgram);
                assignPipeline.invoke(api, COLOR_TESTED, basicProgram);
            } catch (Throwable ignored) {
                api = null;
                method = null;
            }
        }
        IRIS_API_INSTANCE = api;
        IRIS_IS_SHADER_PACK_IN_USE = method;
    }

    private static final int VERTEX_RING_FRAMES = 4;
    private static final int VERTEX_RING_INITIAL_BYTES = 262144;

    private static final class VertexRingSlot {
        GpuBuffer buffer;
        int capacity;
        int pendingMinCapacity = VERTEX_RING_INITIAL_BYTES;
        int offset;

        void ensureReady() {
            int desired = Math.max(VERTEX_RING_INITIAL_BYTES, this.pendingMinCapacity);
            if (this.buffer == null || this.buffer.isClosed() || this.capacity < desired) {
                close();
                this.buffer = RenderSystem.getDevice().createBuffer(
                    () -> "spatialweb vertex ring",
                    GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_MAP_WRITE,
                    desired
                );
                this.capacity = desired;
            }
            this.offset = 0;
        }

        void close() {
            if (this.buffer != null) {
                try {
                    this.buffer.close();
                } catch (Throwable ignored) {}
                this.buffer = null;
            }
            this.capacity = 0;
            this.offset = 0;
        }
    }

    private static final ByteBufferBuilder VERTEX_BYTES = new ByteBufferBuilder(65536);
    private static final VertexRingSlot[] VERTEX_RING = {
        new VertexRingSlot(), new VertexRingSlot(), new VertexRingSlot(), new VertexRingSlot()
    };
    private static int vertexRingIndex = 0;
    private static boolean usePersistentVertexRing = true;
    private static final ArrayDeque<List<GpuBuffer>> IN_FLIGHT = new ArrayDeque<>();
    private static final List<SpatialScreen> VISIBLE_SCREENS = new ArrayList<>();
    private static final List<SpatialCallManager.RemoteTile> REMOTE_TILES_SCRATCH = new ArrayList<>();
    private static final Matrix4f VIEW_MATRIX = new Matrix4f();

    private static boolean cachedShaderInUse = false;
    private static long lastShaderCheckMs = 0L;
    private static Object cachedDimLevel = null;
    private static String cachedDimId = null;

    public static boolean isShaderPackInUse() {
        if (IRIS_API_INSTANCE == null || IRIS_IS_SHADER_PACK_IN_USE == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (now - lastShaderCheckMs >= 250L) {
            lastShaderCheckMs = now;
            try {
                cachedShaderInUse = Boolean.TRUE.equals(IRIS_IS_SHADER_PACK_IN_USE.invoke(IRIS_API_INSTANCE));
            } catch (Throwable ignored) {
                cachedShaderInUse = false;
            }
        }
        return cachedShaderInUse;
    }

    private SpatialWorldRenderer() {}

    public static void register() {
        LevelRenderEvents.AFTER_SOLID_FEATURES.register(SpatialWorldRenderer::renderAfterSolidFeatures);
        LevelRenderEvents.END_MAIN.register(SpatialWorldRenderer::render);
    }

    private static void renderAfterSolidFeatures(LevelRenderPassRenderContext context) {
        if (!isShaderPackInUse()) {
            return;
        }
        renderScreens(context.levelState().cameraRenderState, false, context.renderPass());
    }

    private static void render(LevelRenderPassRenderContext context) {
        if (isShaderPackInUse()) {
            return;
        }
        renderScreens(context.levelState().cameraRenderState, false, context.renderPass());
    }

    private static void renderScreens(
        net.minecraft.client.renderer.state.level.CameraRenderState camera,
        boolean shaderActive,
        RenderPass activePass
    ) {
        if (SpatialVoiceCamBridge.isCapturingCam) return;
        Minecraft client = Minecraft.getInstance();
        if (client.level == null || client.player == null || SpatialManager.SCREENS.isEmpty()) return;

        Vec3 cameraPosition = camera.pos;
        SpatialManager.updateFrame(client, camera);

        double maxRenderDist = getMaxRenderDistance(client);
        if (cachedDimLevel != client.level || cachedDimId == null) {
            cachedDimLevel = client.level;
            cachedDimId = client.level.dimension().identifier().toString();
        }
        String currentDim = cachedDimId;

        List<SpatialScreen> visibleScreens = VISIBLE_SCREENS;
        visibleScreens.clear();
        for (SpatialScreen screen : SpatialManager.SCREENS) {
            if (currentDim != null && screen.dimension != null && !currentDim.equals(screen.dimension)) continue;
            if (!screen.hasActiveTexture()
                && !SpatialCallManager.isScreenInCall(screen.id)
                && SpatialCallManager.getIncomingRequest(screen.id) == null
                && SpatialCallManager.getOutgoingRequest(screen.id) == null) continue;
            if (screen.screenLifeProgress <= 0.002f) continue;
            if (computeRenderDistanceAlpha(screen, cameraPosition, maxRenderDist) <= 0.002f) continue;
            if (shaderActive && isScreenOccludedByBlocks(client, cameraPosition, screen)) continue;
            visibleScreens.add(screen);
        }
        if (visibleScreens.isEmpty()) {
            while (!IN_FLIGHT.isEmpty()) {
                IN_FLIGHT.removeFirst().forEach(GpuBuffer::close);
            }
            return;
        }

        if (shaderActive && visibleScreens.size() > 1) {
            visibleScreens.sort((a, b) -> Double.compare(
                b.position.distanceToSqr(cameraPosition),
                a.position.distanceToSqr(cameraPosition)
            ));
        }

        VertexRingSlot activeRing = null;
        if (usePersistentVertexRing) {
            try {
                vertexRingIndex = (vertexRingIndex + 1) & (VERTEX_RING_FRAMES - 1);
                activeRing = VERTEX_RING[vertexRingIndex];
                activeRing.ensureReady();
            } catch (Throwable t) {
                usePersistentVertexRing = false;
                for (VertexRingSlot slot : VERTEX_RING) {
                    slot.close();
                }
                activeRing = null;
            }
        }

        Matrix4f view = VIEW_MATRIX.set(camera.viewRotationMatrix);
        var dynamicTransform = RenderSystem.getDynamicUniforms().writeTransform(view);
        var sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        List<GpuBuffer> frameBuffers = null;

        if (shaderActive) {
            for (SpatialScreen screen : visibleScreens) {
                if (screen.minimizeProgress < 0.999f) {
                    BufferBuilder backingVertices = new BufferBuilder(
                        VERTEX_BYTES,
                        PrimitiveTopology.QUADS,
                        DefaultVertexFormat.POSITION_COLOR
                    );
                    if (appendBackingQuad(backingVertices, screen, cameraPosition, maxRenderDist)) {
                        try (MeshData backingMesh = backingVertices.build()) {
                            if (backingMesh != null) {
                                if (frameBuffers == null) frameBuffers = new ArrayList<>();
                                GpuBufferSlice backingSlice = uploadVertices(activeRing, backingMesh.vertexBuffer(), "spatialweb screen backing vertices", frameBuffers);
                                drawBacking(dynamicTransform, backingSlice, backingMesh.drawState().indexCount(), true, activePass);
                            }
                        }
                    }
                    if (frameBuffers == null) frameBuffers = new ArrayList<>();
                    drawSingleTexturedScreen(screen, cameraPosition, maxRenderDist, dynamicTransform, sampler, activeRing, frameBuffers, true, activePass);
                }

                BufferBuilder chromeVertices = new BufferBuilder(
                    VERTEX_BYTES,
                    PrimitiveTopology.QUADS,
                    DefaultVertexFormat.POSITION_COLOR
                );
                appendScreenChrome(chromeVertices, screen, cameraPosition, maxRenderDist);
                try (MeshData chromeMesh = chromeVertices.build()) {
                    if (chromeMesh != null) {
                        if (frameBuffers == null) frameBuffers = new ArrayList<>();
                        GpuBufferSlice chromeSlice = uploadVertices(activeRing, chromeMesh.vertexBuffer(), "spatialweb chrome vertices", frameBuffers);
                        drawColored(dynamicTransform, chromeSlice, chromeMesh.drawState().indexCount(), true, activePass);
                    }
                }
            }
        } else {
            // 1. Solid monitor backing quads: batched across all screens into a single buffer and single draw call
            BufferBuilder backingVertices = new BufferBuilder(
                VERTEX_BYTES,
                PrimitiveTopology.QUADS,
                DefaultVertexFormat.POSITION_COLOR
            );
            boolean hasBacking = false;
            for (SpatialScreen screen : visibleScreens) {
                if (appendBackingQuad(backingVertices, screen, cameraPosition, maxRenderDist)) {
                    hasBacking = true;
                }
            }
            if (hasBacking) {
                try (MeshData backingMesh = backingVertices.build()) {
                    if (backingMesh != null) {
                        if (frameBuffers == null) frameBuffers = new ArrayList<>();
                        GpuBufferSlice backingSlice = uploadVertices(activeRing, backingMesh.vertexBuffer(), "spatialweb screen backing vertices", frameBuffers);
                        drawBacking(
                            dynamicTransform,
                            backingSlice,
                            backingMesh.drawState().indexCount(),
                            false,
                            activePass
                        );
                    }
                }
            }

            // 2. Main textured browser quads (individual per-screen textures)
            for (SpatialScreen screen : visibleScreens) {
                if (frameBuffers == null) frameBuffers = new ArrayList<>();
                drawSingleTexturedScreen(screen, cameraPosition, maxRenderDist, dynamicTransform, sampler, activeRing, frameBuffers, false, activePass);
            }

            // 3. Batched screen chrome
            BufferBuilder chromeVertices = new BufferBuilder(
                VERTEX_BYTES,
                PrimitiveTopology.QUADS,
                DefaultVertexFormat.POSITION_COLOR
            );
            for (SpatialScreen screen : visibleScreens) {
                appendScreenChrome(chromeVertices, screen, cameraPosition, maxRenderDist);
            }
            try (MeshData chromeMesh = chromeVertices.build()) {
                if (chromeMesh != null) {
                    if (frameBuffers == null) frameBuffers = new ArrayList<>();
                    GpuBufferSlice chromeSlice = uploadVertices(activeRing, chromeMesh.vertexBuffer(), "spatialweb chrome vertices", frameBuffers);
                    drawColored(dynamicTransform, chromeSlice, chromeMesh.drawState().indexCount(), false, activePass);
                }
            }
        }

        if (frameBuffers != null && !frameBuffers.isEmpty()) {
            IN_FLIGHT.addLast(frameBuffers);
        }
        while (IN_FLIGHT.size() > VERTEX_RING_FRAMES) {
            IN_FLIGHT.removeFirst().forEach(GpuBuffer::close);
        }
    }

    public static void cleanupGpuResources() {
        for (VertexRingSlot slot : VERTEX_RING) {
            slot.close();
        }
        while (!IN_FLIGHT.isEmpty()) {
            IN_FLIGHT.removeFirst().forEach(GpuBuffer::close);
        }
    }

    private static GpuBufferSlice uploadVertices(
        VertexRingSlot ringSlot,
        java.nio.ByteBuffer vertexBytes,
        String debugName,
        List<GpuBuffer> legacyFallbackBuffers
    ) {
        int byteLen = vertexBytes != null ? vertexBytes.remaining() : 0;
        if (ringSlot != null && ringSlot.buffer != null && !ringSlot.buffer.isClosed() && byteLen > 0) {
            int alignedOff = (ringSlot.offset + 15) & ~15;
            if (alignedOff + byteLen <= ringSlot.capacity) {
                try (var view = ringSlot.buffer.map(alignedOff, byteLen, false, true)) {
                    java.nio.ByteBuffer dst = view.data();
                    dst.clear();
                    dst.put(vertexBytes.duplicate());
                    ringSlot.offset = alignedOff + byteLen;
                    return ringSlot.buffer.slice(alignedOff, byteLen);
                } catch (Throwable t) {
                    usePersistentVertexRing = false;
                    for (VertexRingSlot s : VERTEX_RING) {
                        s.close();
                    }
                }
            } else {
                ringSlot.pendingMinCapacity = Math.max(
                    ringSlot.pendingMinCapacity,
                    Integer.highestOneBit(Math.max(VERTEX_RING_INITIAL_BYTES, (alignedOff + byteLen) * 2 - 1))
                );
            }
        }
        GpuBuffer fallback = RenderSystem.getDevice().createBuffer(
            () -> debugName,
            GpuBuffer.USAGE_VERTEX,
            vertexBytes
        );
        legacyFallbackBuffers.add(fallback);
        return fallback.slice();
    }

    private static boolean appendBackingQuad(
        BufferBuilder backingVertices,
        SpatialScreen screen,
        Vec3 cameraPosition,
        double maxRenderDist
    ) {
        if (screen.minimizeProgress >= 0.999f) return false;
        float renderDistAlpha = computeRenderDistanceAlpha(screen, cameraPosition, maxRenderDist);
        if (renderDistAlpha <= 0.002f) return false;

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
        return true;
    }

    private static void drawSingleTexturedScreen(
        SpatialScreen screen,
        Vec3 cameraPosition,
        double maxRenderDist,
        GpuBufferSlice dynamicTransform,
        com.mojang.renderpearl.api.textures.GpuSampler sampler,
        VertexRingSlot ringSlot,
        List<GpuBuffer> frameBuffers,
        boolean shaderActive,
        RenderPass activePass
    ) {
        boolean minimized = screen.minimizeProgress >= 0.999f;
        boolean hasBanner = SpatialCallManager.getIncomingRequest(screen.id) != null
            || SpatialCallManager.getOutgoingRequest(screen.id) != null;
        if (minimized && !hasBanner) return;
        float renderDistAlpha = computeRenderDistanceAlpha(screen, cameraPosition, maxRenderDist);
        if (renderDistAlpha <= 0.002f) return;

        float lifeScale = computeScreenScale(screen);
        float lifeAlpha = smoothstep(0.0f, 0.65f, screen.screenLifeProgress) * renderDistAlpha;
        float liftY = (1.0f - smoothstep(0.0f, 1.0f, screen.screenLifeProgress)) * -0.10f;

        Vector3f right = screen.getRight();
        Vector3f up = screen.getUp();
        Vec3 center = localPoint(screen.position.subtract(cameraPosition), right, up, 0.0f, liftY);

        if (hasBanner) {
            drawCallRequestBannerTextured(
                screen, center, right, up, lifeScale, lifeAlpha,
                dynamicTransform, sampler, ringSlot, frameBuffers, shaderActive, activePass
            );
        }
        if (minimized) return;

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

        if (SpatialCallManager.isScreenInCall(screen.id)) {
            drawCallOverlaySurface(
                screen,
                center,
                right,
                up,
                curHalfW,
                curTopY,
                curBottomY,
                lifeAlpha * minAlphaScale,
                dynamicTransform,
                sampler,
                ringSlot,
                frameBuffers,
                shaderActive,
                activePass
            );
            return;
        }
        if (screen.getActiveTextureView() == null) return;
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
            GpuBufferSlice vertexSlice = uploadVertices(ringSlot, mesh.vertexBuffer(), "spatialweb screen vertices", frameBuffers);
            drawTextured(
                dynamicTransform,
                screen.getActiveTextureView(),
                sampler,
                vertexSlice,
                mesh.drawState().indexCount(),
                shaderActive,
                activePass
            );
        }
    }

    private static void drawCallRequestBannerTextured(
        SpatialScreen screen,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        float lifeScale,
        float alpha,
        GpuBufferSlice dynamicTransform,
        com.mojang.renderpearl.api.textures.GpuSampler sampler,
        VertexRingSlot ringSlot,
        List<GpuBuffer> frameBuffers,
        boolean shaderActive,
        RenderPass activePass
    ) {
        if (alpha <= 0.002f) return;
        boolean incoming = SpatialCallManager.getIncomingRequest(screen.id) != null;
        if (!incoming && SpatialCallManager.getOutgoingRequest(screen.id) == null) return;

        var infoView = SpatialCallManager.getOrCreateCallBannerInfoTexture(screen);
        SpatialScreen.CallBannerLayout bl = screen.computeCallBannerLayout(lifeScale);
        Vector3f normal = screen.getNormal();
        double camDot = center.x * normal.x + center.y * normal.y + center.z * normal.z;
        float backSign = camDot >= 0.0 ? 1.0f : -1.0f;
        Vec3 bannerCenter = offset3D(center, normal, -backSign * 0.002f, right, 0.0f);
        int quadCol = scaleAlpha(0xFFFFFFFF, alpha);
        float sf = screen.getScaleFactor();

        if (infoView != null) {
            drawTexturedLocalQuad(
                bannerCenter, right, up,
                -bl.pillHalfW(), bl.pillY0(), bl.pillHalfW(), bl.pillY1(),
                quadCol, infoView, dynamicTransform, sampler, ringSlot, frameBuffers, shaderActive, activePass
            );
        }

        if (incoming) {
            boolean accHover = screen.callReqAcceptHoverProgress > 0.3f;
            float accExpand = 0.005f * sf * screen.callReqAcceptHoverProgress;
            var accView = SpatialCallManager.getOrCreateSideActionTexture("ACCEPT", accHover);
            if (accView != null) {
                float x0 = -bl.pillHalfW() - bl.sideGap() - bl.sideBtnW() - accExpand;
                float x1 = -bl.pillHalfW() - bl.sideGap() + accExpand;
                drawTexturedLocalQuad(
                    bannerCenter, right, up,
                    x0, bl.btnY0() - accExpand, x1, bl.btnY1() + accExpand,
                    quadCol, accView, dynamicTransform, sampler, ringSlot, frameBuffers, shaderActive, activePass
                );
            }

            boolean decHover = screen.callReqDeclineHoverProgress > 0.3f;
            float decExpand = 0.005f * sf * screen.callReqDeclineHoverProgress;
            var decView = SpatialCallManager.getOrCreateSideActionTexture("DECLINE", decHover);
            if (decView != null) {
                float x0 = bl.pillHalfW() + bl.sideGap() - decExpand;
                float x1 = bl.pillHalfW() + bl.sideGap() + bl.sideBtnW() + decExpand;
                drawTexturedLocalQuad(
                    bannerCenter, right, up,
                    x0, bl.btnY0() - decExpand, x1, bl.btnY1() + decExpand,
                    quadCol, decView, dynamicTransform, sampler, ringSlot, frameBuffers, shaderActive, activePass
                );
            }
        } else {
            boolean canHover = screen.callReqCancelHoverProgress > 0.3f;
            float canExpand = 0.005f * sf * screen.callReqCancelHoverProgress;
            var canView = SpatialCallManager.getOrCreateSideActionTexture("CANCEL", canHover);
            if (canView != null) {
                float x0 = bl.pillHalfW() + bl.sideGap() - canExpand;
                float x1 = bl.pillHalfW() + bl.sideGap() + bl.sideBtnW() + canExpand;
                drawTexturedLocalQuad(
                    bannerCenter, right, up,
                    x0, bl.btnY0() - canExpand, x1, bl.btnY1() + canExpand,
                    quadCol, canView, dynamicTransform, sampler, ringSlot, frameBuffers, shaderActive, activePass
                );
            }
        }
    }

    private static void drawCallOverlaySurface(
        SpatialScreen screen,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        float curHalfW,
        float curTopY,
        float curBottomY,
        float alpha,
        GpuBufferSlice dynamicTransform,
        com.mojang.renderpearl.api.textures.GpuSampler sampler,
        VertexRingSlot ringSlot,
        List<GpuBuffer> frameBuffers,
        boolean shaderActive,
        RenderPass activePass
    ) {
        if (alpha <= 0.002f) return;
        int quadColor = scaleAlpha(0xFFFFFFFF, alpha);
        List<SpatialCallManager.RemoteTile> tiles = REMOTE_TILES_SCRATCH;
        SpatialCallManager.fillRemoteTilesForScreen(screen.id, tiles);
        int n = tiles.size();
        if (n > 0) {
            int cols = (n == 1) ? 1 : (n <= 4 ? 2 : 3);
            int rows = (int) Math.ceil((double) n / cols);
            float pad = 0.01f;
            for (int i = 0; i < n; i++) {
                SpatialCallManager.RemoteTile tile = tiles.get(i);
                if (tile.textureView() == null) continue;
                int col = i % cols;
                int row = i / cols;
                float u0 = (float) col / cols + pad;
                float u1 = (float) (col + 1) / cols - pad;
                float v0 = (float) row / rows + pad;
                float v1 = (float) (row + 1) / rows - pad;
                drawTexturedSubQuad(
                    center, right, up, curHalfW, curTopY, curBottomY,
                    u0, v0, u1, v1, quadColor,
                    tile.textureView(), dynamicTransform, sampler, ringSlot, frameBuffers, shaderActive, activePass
                );
            }
        }
        tiles.clear();

        // Self-view Picture-in-Picture (slightly forward so it overlays remote grid cleanly)
        var selfView = SpatialCallManager.getLocalPreviewTextureView(screen.id);
        if (selfView != null) {
            Vec3 pipCenter = offset3D(center, screen.getNormal(), 0.0015f, right, 0.0f);
            drawTexturedSubQuad(
                pipCenter, right, up, curHalfW, curTopY, curBottomY,
                0.76f, 0.60f, 0.96f, 0.81f, quadColor,
                selfView, dynamicTransform, sampler, ringSlot, frameBuffers, shaderActive, activePass
            );
        }
    }

    private static void drawTexturedSubQuad(
        Vec3 center,
        Vector3f right,
        Vector3f up,
        float curHalfW,
        float curTopY,
        float curBottomY,
        float u0,
        float v0,
        float u1,
        float v1,
        int quadColor,
        com.mojang.renderpearl.api.textures.GpuTextureView textureView,
        GpuBufferSlice dynamicTransform,
        com.mojang.renderpearl.api.textures.GpuSampler sampler,
        VertexRingSlot ringSlot,
        List<GpuBuffer> frameBuffers,
        boolean shaderActive,
        RenderPass activePass
    ) {
        if (textureView == null) return;
        float x0 = lerp(-curHalfW, curHalfW, u0);
        float x1 = lerp(-curHalfW, curHalfW, u1);
        float yTop = lerp(curTopY, curBottomY, v0);
        float yBot = lerp(curTopY, curBottomY, v1);
        drawTexturedLocalQuad(
            center, right, up,
            x0, yBot, x1, yTop,
            quadColor, textureView, dynamicTransform, sampler, ringSlot, frameBuffers, shaderActive, activePass
        );
    }

    private static void drawTexturedLocalQuad(
        Vec3 center,
        Vector3f right,
        Vector3f up,
        float x0,
        float y0,
        float x1,
        float y1,
        int quadColor,
        com.mojang.renderpearl.api.textures.GpuTextureView textureView,
        GpuBufferSlice dynamicTransform,
        com.mojang.renderpearl.api.textures.GpuSampler sampler,
        VertexRingSlot ringSlot,
        List<GpuBuffer> frameBuffers,
        boolean shaderActive,
        RenderPass activePass
    ) {
        if (textureView == null) return;
        Vec3 tl = localPoint(center, right, up, x0, y1);
        Vec3 bl = localPoint(center, right, up, x0, y0);
        Vec3 br = localPoint(center, right, up, x1, y0);
        Vec3 tr = localPoint(center, right, up, x1, y1);

        BufferBuilder vertices = new BufferBuilder(
            VERTEX_BYTES,
            PrimitiveTopology.QUADS,
            DefaultVertexFormat.POSITION_TEX_COLOR
        );
        addVertex(vertices, tl, 0.0f, 0.0f, quadColor);
        addVertex(vertices, bl, 0.0f, 1.0f, quadColor);
        addVertex(vertices, br, 1.0f, 1.0f, quadColor);
        addVertex(vertices, tr, 1.0f, 0.0f, quadColor);

        try (MeshData mesh = vertices.buildOrThrow()) {
            GpuBufferSlice vertexSlice = uploadVertices(ringSlot, mesh.vertexBuffer(), "spatialweb quad vertices", frameBuffers);
            drawTextured(
                dynamicTransform,
                textureView,
                sampler,
                vertexSlice,
                mesh.drawState().indexCount(),
                shaderActive,
                activePass
            );
        }
    }

    private static void drawCallOverlayChrome(
        BufferBuilder vertices,
        SpatialScreen screen,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        Vector3f normal,
        float backSign,
        float halfW,
        float halfH,
        float alpha
    ) {
        Vec3 tilePlane = offset3D(center, normal, -backSign * 0.0028f, normal, 0.0f);
        Vec3 hudPlane = offset3D(center, normal, -backSign * 0.0046f, normal, 0.0f);

        List<SpatialCallManager.RemoteTile> tiles = REMOTE_TILES_SCRATCH;
        SpatialCallManager.fillRemoteTilesForScreen(screen.id, tiles);
        int n = tiles.size();
        if (n == 0) {
            // Waiting for peer placeholder
            int cardCol = scaleAlpha(0xD80B1320, alpha);
            addRect(vertices, tilePlane, right, up, -halfW * 0.96f, -halfH * 0.92f, halfW * 0.96f, halfH * 0.92f, cardCol);
            addCircle(vertices, hudPlane, right, up, 0.0f, halfH * 0.08f, Math.min(halfW, halfH) * 0.08f, scaleAlpha(0xFF38BDF8, alpha));
        } else {
            int cols = (n == 1) ? 1 : (n <= 4 ? 2 : 3);
            int rows = (int) Math.ceil((double) n / cols);
            float pad = 0.01f;
            for (int i = 0; i < n; i++) {
                SpatialCallManager.RemoteTile tile = tiles.get(i);
                int col = i % cols;
                int row = i / cols;
                float u0 = (float) col / cols + pad;
                float u1 = (float) (col + 1) / cols - pad;
                float v0 = (float) row / rows + pad;
                float v1 = (float) (row + 1) / rows - pad;
                float lx0 = lerp(-halfW, halfW, u0);
                float lx1 = lerp(-halfW, halfW, u1);
                float lyTop = lerp(halfH, -halfH, v0);
                float lyBot = lerp(halfH, -halfH, v1);

                if (tile.textureView() == null) {
                    addRect(vertices, tilePlane, right, up, lx0, lyBot, lx1, lyTop, scaleAlpha(0xDC0C1422, alpha));
                    // Avatar silhouette when peer camera is muted or connecting
                    float avatarR = Math.min(lx1 - lx0, lyTop - lyBot) * 0.14f;
                    float mcx = (lx0 + lx1) * 0.5f;
                    float mcy = (lyBot + lyTop) * 0.5f;
                    int avatarCol = scaleAlpha(tile.camEnabled() ? 0xFF38BDF8 : 0xFF64748B, alpha);
                    addCircle(vertices, hudPlane, right, up, mcx, mcy + avatarR * 0.45f, avatarR * 0.65f, avatarCol);
                    addPillH(vertices, hudPlane, right, up, mcx - avatarR * 1.1f, mcy - avatarR * 1.15f, mcx + avatarR * 1.1f, mcy - avatarR * 0.25f, avatarCol);
                }
                // Crisp subtle border around each tile
                float rimT = 0.005f;
                int rimCol = scaleAlpha(0x6038BDF8, alpha);
                addRect(vertices, hudPlane, right, up, lx0, lyTop - rimT, lx1, lyTop, rimCol);
                addRect(vertices, hudPlane, right, up, lx0, lyBot, lx1, lyBot + rimT, rimCol);
                addRect(vertices, hudPlane, right, up, lx0, lyBot, lx0 + rimT, lyTop, rimCol);
                addRect(vertices, hudPlane, right, up, lx1 - rimT, lyBot, lx1, lyTop, rimCol);
            }
        }

        tiles.clear();

        // Self PiP frame border
        if (SpatialCallManager.getLocalPreviewTextureView(screen.id) != null) {
            float px0 = lerp(-halfW, halfW, 0.76f);
            float px1 = lerp(-halfW, halfW, 0.96f);
            float pyTop = lerp(halfH, -halfH, 0.60f);
            float pyBot = lerp(halfH, -halfH, 0.81f);
            float rimT = 0.005f;
            int pipCol = scaleAlpha(0xCC34D399, alpha);
            addRect(vertices, hudPlane, right, up, px0 - rimT, pyTop, px1 + rimT, pyTop + rimT, pipCol);
            addRect(vertices, hudPlane, right, up, px0 - rimT, pyBot - rimT, px1 + rimT, pyBot, pipCol);
            addRect(vertices, hudPlane, right, up, px0 - rimT, pyBot, px0, pyTop, pipCol);
            addRect(vertices, hudPlane, right, up, px1, pyBot, px1 + rimT, pyTop, pipCol);
        }

        // Top-left live call indicator dot
        float badgeX = lerp(-halfW, halfW, 0.045f);
        float badgeY = lerp(halfH, -halfH, 0.055f);
        float pulse = 0.65f + 0.35f * (float) Math.sin(System.currentTimeMillis() * 0.006);
        addCircle(vertices, hudPlane, right, up, badgeX, badgeY, Math.min(halfW, halfH) * 0.025f, scaleAlpha(0xFF34D399, alpha * pulse));

        // Bottom Floating Glass Control Bar
        float barX0 = lerp(-halfW, halfW, SpatialCallManager.CAM_BTN_U_MIN - 0.02f);
        float barX1 = lerp(-halfW, halfW, SpatialCallManager.END_BTN_U_MAX + 0.02f);
        float barTop = lerp(halfH, -halfH, SpatialCallManager.CTRL_BAR_V_MIN - 0.01f);
        float barBot = lerp(halfH, -halfH, SpatialCallManager.CTRL_BAR_V_MAX + 0.01f);
        addPillH(vertices, tilePlane, right, up, barX0, barBot, barX1, barTop, scaleAlpha(0xDC080D16, alpha));
        addPillOuterGlow(vertices, tilePlane, right, up, barX0, barBot, barX1, barTop, 0x6038BDF8, 0.6f * alpha);

        boolean camOn = SpatialCallManager.isCallCamEnabled(screen.id);
        boolean micOn = SpatialCallManager.isCallMicEnabled(screen.id) && SpatialVoiceMicBridge.isVoicechatAvailable();

        drawCallControlButton3D(
            vertices, hudPlane, right, up, halfW, halfH,
            SpatialCallManager.CAM_BTN_U_MIN, SpatialCallManager.CAM_BTN_U_MAX,
            camOn ? 0xFF0EA5E9 : 0xFF334155,
            screen.callCamHoverProgress, alpha, 0
        );
        drawCallControlButton3D(
            vertices, hudPlane, right, up, halfW, halfH,
            SpatialCallManager.MIC_BTN_U_MIN, SpatialCallManager.MIC_BTN_U_MAX,
            micOn ? 0xFF10B981 : 0xFF334155,
            screen.callMicHoverProgress, alpha, 1
        );
        if (micOn) {
            float micLvl = SpatialVoiceMicBridge.getLiveMicLevel();
            if (micLvl > 0.05f) {
                float mx0 = lerp(-halfW, halfW, SpatialCallManager.MIC_BTN_U_MIN);
                float mx1 = lerp(-halfW, halfW, SpatialCallManager.MIC_BTN_U_MAX);
                float myTop = lerp(halfH, -halfH, SpatialCallManager.CTRL_BAR_V_MIN);
                float myBot = lerp(halfH, -halfH, SpatialCallManager.CTRL_BAR_V_MAX);
                addPillOuterGlow(
                    vertices, hudPlane, right, up,
                    mx0, myBot, mx1, myTop,
                    0xCC34D399, Math.clamp(0.35f + micLvl * 0.65f, 0.0f, 1.0f) * alpha
                );
            }
        }
        drawCallControlButton3D(
            vertices, hudPlane, right, up, halfW, halfH,
            SpatialCallManager.END_BTN_U_MIN, SpatialCallManager.END_BTN_U_MAX,
            0xFFEF4444,
            screen.callEndHoverProgress, alpha, 2
        );
    }

    private static void drawCallControlButton3D(
        BufferBuilder vertices,
        Vec3 plane,
        Vector3f right,
        Vector3f up,
        float halfW,
        float halfH,
        float uMin,
        float uMax,
        int baseColor,
        float hoverProgress,
        float alpha,
        int iconKind
    ) {
        float x0 = lerp(-halfW, halfW, uMin);
        float x1 = lerp(-halfW, halfW, uMax);
        float yTop = lerp(halfH, -halfH, SpatialCallManager.CTRL_BAR_V_MIN);
        float yBot = lerp(halfH, -halfH, SpatialCallManager.CTRL_BAR_V_MAX);
        float expand = 0.004f * hoverProgress;
        int pillCol = scaleAlpha(lerpColor(baseColor, 0xFFFFFFFF, 0.25f * hoverProgress), alpha * (0.85f + 0.15f * hoverProgress));
        addPillH(vertices, plane, right, up, x0 - expand, yBot - expand, x1 + expand, yTop + expand, pillCol);

        float cx = (x0 + x1) * 0.5f;
        float cy = (yBot + yTop) * 0.5f;
        float r = Math.min(x1 - x0, yTop - yBot) * 0.26f;
        int iconCol = scaleAlpha(0xFFFFFFFF, alpha);
        if (iconKind == 0) {
            // Camera body + lens
            addRect(vertices, plane, right, up, cx - r * 1.1f, cy - r * 0.65f, cx + r * 0.45f, cy + r * 0.65f, iconCol);
            addRect(vertices, plane, right, up, cx + r * 0.5f, cy - r * 0.45f, cx + r * 1.1f, cy + r * 0.45f, iconCol);
        } else if (iconKind == 1) {
            // Microphone capsule + stand
            addPillH(vertices, plane, right, up, cx - r * 0.45f, cy - r * 0.25f, cx + r * 0.45f, cy + r * 0.95f, iconCol);
            addRect(vertices, plane, right, up, cx - r * 0.14f, cy - r * 0.95f, cx + r * 0.14f, cy - r * 0.25f, iconCol);
            addRect(vertices, plane, right, up, cx - r * 0.55f, cy - r * 0.95f, cx + r * 0.55f, cy - r * 0.72f, iconCol);
        } else {
            // Hang-up bar
            addPillH(vertices, plane, right, up, cx - r * 1.15f, cy - r * 0.28f, cx + r * 1.15f, cy + r * 0.28f, iconCol);
        }
    }

    private static void appendScreenChrome(
        BufferBuilder chromeVertices,
        SpatialScreen screen,
        Vec3 cameraPosition,
        double maxRenderDist
    ) {
        float renderDistAlpha = computeRenderDistanceAlpha(screen, cameraPosition, maxRenderDist);
        if (renderDistAlpha <= 0.002f) return;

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

    private static boolean isScreenOccludedByBlocks(Minecraft client, Vec3 cameraPosition, SpatialScreen screen) {
        if (client == null || client.level == null || client.player == null) return false;
        Vector3f right = screen.getRight();
        Vector3f up = screen.getUp();
        float hw = screen.width * 0.42f;
        float hh = screen.height * 0.42f;
        float[] ox = { 0.0f, -hw, hw, -hw, hw };
        float[] oy = { 0.0f, hh, hh, -hh, -hh };
        for (int i = 0; i < ox.length; i++) {
            Vec3 sample = screen.position.add(
                right.x * ox[i] + up.x * oy[i],
                right.y * ox[i] + up.y * oy[i],
                right.z * ox[i] + up.z * oy[i]
            );
            Vec3 rayEnd = cameraPosition.lerp(sample, 0.985);
            BlockHitResult hit = client.level.clip(new ClipContext(
                cameraPosition,
                rayEnd,
                ClipContext.Block.VISUAL,
                ClipContext.Fluid.NONE,
                client.player
            ));
            if (hit.getType() != HitResult.Type.BLOCK
                || !client.level.getBlockState(hit.getBlockPos()).canOcclude()) {
                return false;
            }
        }
        return true;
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

        // Floating Call Request Banner outer neon glows (above top bar, outside the browser canvas)
        if (SpatialCallManager.getIncomingRequest(screen.id) != null
            || SpatialCallManager.getOutgoingRequest(screen.id) != null) {
            drawCallRequestBannerGlow(vertices, screen, center, right, up, normal, backSign, computeScreenScale(screen), lifeAlpha);
        }

        // Screen-to-Screen Call Overlay HUD (tile placeholders, dividers, PiP frame, live badge & 3D control buttons)
        if (openAlpha > 0.002f && SpatialCallManager.isScreenInCall(screen.id)) {
            drawCallOverlayChrome(vertices, screen, center, right, up, normal, backSign, halfW, halfH, openAlpha);
        }

        // Virtual Mouse Mode cursor: shown when keyboard/virtual-mouse mode is active and page hasn't requested Pointer Lock
        if (SpatialManager.keyboardFocusedScreen == screen
                && SpatialManager.forcedKeyboardMode
                && !screen.isPointerLocked
                && !screen.isCursorHidden
                && screen.minimizeProgress < 0.05f
                && openAlpha > 0.01f
                && screen.lockedCursorX >= 0.0
                && screen.lockedCursorY >= 0.0) {
            float u = Math.clamp((float) (screen.lockedCursorX / Math.max(1, screen.getBrowserWidth())), 0.0f, 1.0f);
            float v = Math.clamp((float) (screen.lockedCursorY / Math.max(1, screen.getBrowserHeight())), 0.0f, 1.0f);
            float cx = (u - 0.5f) * 2.0f * halfW;
            float cy = (0.5f - v) * 2.0f * halfH;
            float cursorSize = Math.clamp(Math.min(halfW, halfH) * 0.065f, 0.016f, 0.042f);
            Vec3 cursorCenter = offset3D(center, normal, -backSign * 0.003f, normal, 0.0f);
            Vec3 innerCursorCenter = offset3D(center, normal, -backSign * 0.0042f, normal, 0.0f);
            drawVirtualCursor(vertices, cursorCenter, innerCursorCenter, right, up, cx, cy, cursorSize, openAlpha * lifeAlpha);
        }
    }

    private static void drawCallRequestBannerGlow(
        BufferBuilder vertices,
        SpatialScreen screen,
        Vec3 center,
        Vector3f right,
        Vector3f up,
        Vector3f normal,
        float backSign,
        float lifeScale,
        float alpha
    ) {
        if (alpha <= 0.002f) return;
        boolean incoming = SpatialCallManager.getIncomingRequest(screen.id) != null;
        if (!incoming && SpatialCallManager.getOutgoingRequest(screen.id) == null) return;

        SpatialScreen.CallBannerLayout bl = screen.computeCallBannerLayout(lifeScale);
        Vec3 glowCenter = offset3D(center, normal, backSign * 0.002f, normal, 0.0f);
        float sf = screen.getScaleFactor();
        float pulse = 0.72f + 0.28f * (float) Math.sin(System.currentTimeMillis() * 0.006);

        int mainGlowColor = incoming ? 0x0038BDF8 : 0x0034D399;
        addPillOuterGlow(
            vertices, glowCenter, right, up,
            -bl.pillHalfW(), bl.pillY0(), bl.pillHalfW(), bl.pillY1(),
            mainGlowColor, 0.85f * pulse * alpha
        );

        if (incoming) {
            float accExpand = 0.005f * sf * screen.callReqAcceptHoverProgress;
            addPillOuterGlow(
                vertices, glowCenter, right, up,
                -bl.pillHalfW() - bl.sideGap() - bl.sideBtnW() - accExpand, bl.btnY0() - accExpand,
                -bl.pillHalfW() - bl.sideGap() + accExpand, bl.btnY1() + accExpand,
                0x0010B981, (0.55f + 0.45f * screen.callReqAcceptHoverProgress) * alpha
            );

            float decExpand = 0.005f * sf * screen.callReqDeclineHoverProgress;
            addPillOuterGlow(
                vertices, glowCenter, right, up,
                bl.pillHalfW() + bl.sideGap() - decExpand, bl.btnY0() - decExpand,
                bl.pillHalfW() + bl.sideGap() + bl.sideBtnW() + decExpand, bl.btnY1() + decExpand,
                0x00EF4444, (0.55f + 0.45f * screen.callReqDeclineHoverProgress) * alpha
            );
        } else {
            float canExpand = 0.005f * sf * screen.callReqCancelHoverProgress;
            addPillOuterGlow(
                vertices, glowCenter, right, up,
                bl.pillHalfW() + bl.sideGap() - canExpand, bl.btnY0() - canExpand,
                bl.pillHalfW() + bl.sideGap() + bl.sideBtnW() + canExpand, bl.btnY1() + canExpand,
                0x00EF4444, (0.55f + 0.45f * screen.callReqCancelHoverProgress) * alpha
            );
        }
    }

    /** Renders a high-contrast 3D arrow cursor on the screen plane for Virtual Mouse Mode. */
    private static void drawVirtualCursor(
        BufferBuilder vertices,
        Vec3 outlineCenter,
        Vec3 innerCenter,
        Vector3f right,
        Vector3f up,
        float cx,
        float cy,
        float size,
        float alpha
    ) {
        int outlineColor = scaleAlpha(0xFF10141A, alpha);
        int fillColor = scaleAlpha(0xFFFFFFFF, alpha);

        // Dark outline pass (split into non-overlapping left/right head triangles via degenerate quads + stem quad)
        Vec3 oTip = cursorPoint(outlineCenter, right, up, cx, cy, size, 0.00f, 0.00f);
        Vec3 oLeft = cursorPoint(outlineCenter, right, up, cx, cy, size, 0.00f, 0.78f);
        Vec3 oMid = cursorPoint(outlineCenter, right, up, cx, cy, size, 0.24f, 0.57f);
        Vec3 oRight = cursorPoint(outlineCenter, right, up, cx, cy, size, 0.58f, 0.56f);
        addColorQuad(vertices, oTip, oLeft, oMid, oMid, outlineColor);
        addColorQuad(vertices, oTip, oMid, oRight, oRight, outlineColor);
        addColorQuad(
            vertices,
            cursorPoint(outlineCenter, right, up, cx, cy, size, 0.14f, 0.52f),
            cursorPoint(outlineCenter, right, up, cx, cy, size, 0.32f, 0.96f),
            cursorPoint(outlineCenter, right, up, cx, cy, size, 0.46f, 0.90f),
            cursorPoint(outlineCenter, right, up, cx, cy, size, 0.28f, 0.46f),
            outlineColor
        );

        // White interior pass, slightly closer toward camera to prevent z-fighting
        Vec3 iTip = cursorPoint(innerCenter, right, up, cx, cy, size, 0.055f, 0.13f);
        Vec3 iLeft = cursorPoint(innerCenter, right, up, cx, cy, size, 0.055f, 0.66f);
        Vec3 iMid = cursorPoint(innerCenter, right, up, cx, cy, size, 0.23f, 0.515f);
        Vec3 iRight = cursorPoint(innerCenter, right, up, cx, cy, size, 0.45f, 0.51f);
        addColorQuad(vertices, iTip, iLeft, iMid, iMid, fillColor);
        addColorQuad(vertices, iTip, iMid, iRight, iRight, fillColor);
        addColorQuad(
            vertices,
            cursorPoint(innerCenter, right, up, cx, cy, size, 0.167f, 0.484f),
            cursorPoint(innerCenter, right, up, cx, cy, size, 0.340f, 0.902f),
            cursorPoint(innerCenter, right, up, cx, cy, size, 0.406f, 0.874f),
            cursorPoint(innerCenter, right, up, cx, cy, size, 0.233f, 0.456f),
            fillColor
        );
    }

    private static Vec3 cursorPoint(
        Vec3 planeCenter, Vector3f right, Vector3f up, float cx, float cy, float size, float nx, float ny
    ) {
        return localPoint(planeCenter, right, up, cx + nx * size, cy - ny * size);
    }

    private static void addColorQuad(BufferBuilder vertices, Vec3 p0, Vec3 p1, Vec3 p2, Vec3 p3, int color) {
        addColorVertex(vertices, p0, color);
        addColorVertex(vertices, p1, color);
        addColorVertex(vertices, p2, color);
        addColorVertex(vertices, p3, color);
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
        GpuBufferSlice vertexBufferSlice,
        int indexCount,
        boolean shaderActive,
        RenderPass activePass
    ) {
        if (activePass != null) {
            emitTextured(activePass, dynamicTransform, texture, sampler, vertexBufferSlice, indexCount, shaderActive);
        }
    }

    private static void emitTextured(
        RenderPass pass,
        GpuBufferSlice dynamicTransform,
        com.mojang.renderpearl.api.textures.GpuTextureView texture,
        com.mojang.renderpearl.api.textures.GpuSampler sampler,
        GpuBufferSlice vertexBufferSlice,
        int indexCount,
        boolean shaderActive
    ) {
        pass.setPipeline(RenderSystem.getCompiledPipeline(shaderActive ? TEXTURED_SHADER : TEXTURED_TESTED, pass.activeSubpass()));
        RenderSystem.bindDefaultUniforms(pass);
        pass.setUniform("DynamicTransforms", dynamicTransform);
        pass.setUniform("Sampler0", texture, sampler);
        var sequentialBuffer = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        pass.setIndexBuffer(sequentialBuffer.getBuffer(indexCount), sequentialBuffer.type());
        pass.setVertexBuffer(0, vertexBufferSlice);
        pass.drawIndexed(indexCount, 1, 0, 0, 0);
    }

    private static void drawBacking(
        GpuBufferSlice dynamicTransform,
        GpuBufferSlice vertexBufferSlice,
        int indexCount,
        boolean shaderActive,
        RenderPass activePass
    ) {
        if (activePass != null) {
            emitSolid(activePass, shaderActive ? BACKING_SHADER : BACKING_TESTED, dynamicTransform, vertexBufferSlice, indexCount);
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
        GpuBufferSlice vertexBufferSlice,
        int indexCount,
        boolean shaderActive,
        RenderPass activePass
    ) {
        if (activePass != null) {
            emitSolid(activePass, shaderActive ? COLOR_SHADER : COLOR_TESTED, dynamicTransform, vertexBufferSlice, indexCount);
        }
    }

    private static void emitSolid(
        RenderPass pass,
        RenderPipeline pipeline,
        GpuBufferSlice dynamicTransform,
        GpuBufferSlice vertexBufferSlice,
        int indexCount
    ) {
        pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass()));
        RenderSystem.bindDefaultUniforms(pass);
        pass.setUniform("DynamicTransforms", dynamicTransform);
        var sequentialBuffer = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        pass.setIndexBuffer(sequentialBuffer.getBuffer(indexCount), sequentialBuffer.type());
        pass.setVertexBuffer(0, vertexBufferSlice);
        pass.drawIndexed(indexCount, 1, 0, 0, 0);
    }

}
