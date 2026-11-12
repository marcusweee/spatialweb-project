package com.example.spatialweb;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

public final class SpatialHudElement implements HudElement {
    private static final int MAX_GRID_SIZE = 256;
    private static final int MIN_GRID_SIZE = 16;

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
        Minecraft client = Minecraft.getInstance();
        float screenWidth = graphics.guiWidth();
        float screenHeight = graphics.guiHeight();
        var sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        for (SpatialScreen screen : SpatialManager.SCREENS) {
            if (screen.browser == null || screen.browser.getTextureView() == null) continue;
            var right = screen.getRight();
            var up = screen.getUp();
            float halfWidth = screen.width / 2.0f;
            float halfHeight = screen.height / 2.0f;
            Vec3 cameraPosition = client.player.getEyePosition(1.0f);
            var cameraForward = client.player.getViewVector(1.0f).toVector3f();
            if (!isInFront(cameraPosition, cameraForward, screen.position)) continue;
            Matrix4f projection = stableProjection(client);
            int gridSize = gridSizeForScreen(screen, halfWidth, halfHeight, cameraPosition, projection, screenWidth, screenHeight);
            float[] projectedX = new float[(gridSize + 1) * (gridSize + 1)];
            float[] projectedY = new float[projectedX.length];
            boolean[] visibleCells = new boolean[gridSize * gridSize];
            for (int row = 0; row < gridSize; row++) {
                for (int column = 0; column < gridSize; column++) {
                    float u = (column + 0.5f) / gridSize;
                    float v = (row + 0.5f) / gridSize;
                    Vec3 cell = worldPoint(screen, halfWidth, halfHeight, u, v);
                    boolean visible = !isOccluded(client, cameraPosition, cell);
                    visibleCells[row * gridSize + column] = visible;
                }
            }
            for (int row = 0; row <= gridSize; row++) {
                for (int column = 0; column <= gridSize; column++) {
                    Vec3 point = worldPoint(
                        screen,
                        halfWidth,
                        halfHeight,
                        (float) column / gridSize,
                        (float) row / gridSize
                    );
                    Vec3 projected = project(point, cameraPosition, projection);
                    if (!isStableProjection(projected)) {
                        projectedX = null;
                        break;
                    }
                    int index = row * (gridSize + 1) + column;
                    projectedX[index] = toX(projected.x, screenWidth);
                    projectedY[index] = toY(projected.y, screenHeight);
                }
                if (projectedX == null) break;
            }
            if (projectedX == null) continue;

            graphics.guiRenderState.addGuiElement(new SpatialQuadRenderState(
                RenderPipelines.GUI_TEXTURED,
                TextureSetup.singleTexture(screen.browser.getTextureView(), sampler),
                projectedX, projectedY, visibleCells, gridSize
            ));
        }
    }

    private static Vec3 worldPoint(SpatialScreen screen, float halfWidth, float halfHeight, float u, float v) {
        var right = screen.getRight();
        var up = screen.getUp();
        float x = (u - 0.5f) * 2.0f * halfWidth;
        float y = (0.5f - v) * 2.0f * halfHeight;
        return screen.position.add(
            new Vec3(right.x * x + up.x * y, right.y * x + up.y * y, right.z * x + up.z * y)
        );
    }

    private static Vec3 project(Vec3 point, Vec3 cameraPosition, Matrix4f projection) {
        return new Vec3(projection.transformProject(point.subtract(cameraPosition).toVector3f()));
    }

    private static int gridSizeForScreen(
        SpatialScreen screen,
        float halfWidth,
        float halfHeight,
        Vec3 cameraPosition,
        Matrix4f projection,
        float screenWidth,
        float screenHeight
    ) {
        double distance = screen.position.distanceTo(cameraPosition);
        int distanceGrid = distance < 4.0 ? 128 : distance < 8.0 ? 64 : distance < 16.0 ? 32 : MIN_GRID_SIZE;
        boolean fullyInView = true;
        for (float u : new float[] { 0.0f, 1.0f }) {
            for (float v : new float[] { 0.0f, 1.0f }) {
                Vec3 projected = project(worldPoint(screen, halfWidth, halfHeight, u, v), cameraPosition, projection);
                fullyInView &= isStableProjection(projected)
                    && projected.x >= -1.0
                    && projected.x <= 1.0
                    && projected.y >= -1.0
                    && projected.y <= 1.0;
            }
        }
        if (fullyInView) {
            return Math.max(MIN_GRID_SIZE, distanceGrid / 2);
        }
        return Math.min(MAX_GRID_SIZE, distanceGrid * 2);
    }

    private static Matrix4f stableProjection(Minecraft client) {
        var camera = client.gameRenderer.mainCamera();
        Matrix4f projection = camera.getViewRotationProjectionMatrix(new Matrix4f())
            .mul(camera.getViewRotationMatrix(new Matrix4f()).invert());
        Quaternionf stableCameraRotation = new Quaternionf().rotationYXZ(
            (float) Math.toRadians(180.0f - camera.yRot()),
            (float) Math.toRadians(-camera.xRot()),
            0.0f
        );
        return projection.mul(new Matrix4f().rotation(stableCameraRotation.conjugate()));
    }

    private static boolean isInFront(Vec3 cameraPosition, org.joml.Vector3fc cameraForward, Vec3 point) {
        Vec3 offset = point.subtract(cameraPosition);
        return offset.x * cameraForward.x() + offset.y * cameraForward.y() + offset.z * cameraForward.z() > 0.15;
    }

    private static boolean isStableProjection(Vec3 projected) {
        return Double.isFinite(projected.x)
            && Double.isFinite(projected.y)
            && Double.isFinite(projected.z)
            && Math.abs(projected.x) < 4.0
            && Math.abs(projected.y) < 4.0
            && projected.z > 0.0;
    }

    private static boolean isOccluded(Minecraft client, Vec3 camera, Vec3 target) {
        if (client.level == null) return false;
        var hit = client.level.clip(new ClipContext(
            camera, target, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, client.player
        ));
        return hit.getType() == HitResult.Type.BLOCK
            && hit.getLocation().distanceToSqr(camera) < target.distanceToSqr(camera) - 0.0025;
    }

    private static int toX(double value, float width) {
        return (int) ((value + 1.0) * width / 2.0);
    }

    private static int toY(double value, float height) {
        return (int) ((1.0 - value) * height / 2.0);
    }
}
