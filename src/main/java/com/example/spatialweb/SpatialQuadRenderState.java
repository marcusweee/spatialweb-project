package com.example.spatialweb;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;

public final class SpatialQuadRenderState implements GuiElementRenderState {
    private final RenderPipeline pipeline;
    private final TextureSetup textureSetup;
    private final float[] projectedX;
    private final float[] projectedY;
    private final boolean[] visibleCells;
    private final int gridSize;
    private final ScreenRectangle bounds;

    public SpatialQuadRenderState(
        RenderPipeline pipeline,
        TextureSetup textureSetup,
        float[] projectedX,
        float[] projectedY,
        boolean[] visibleCells,
        int gridSize
    ) {
        this.pipeline = pipeline;
        this.textureSetup = textureSetup;
        this.projectedX = projectedX;
        this.projectedY = projectedY;
        this.visibleCells = visibleCells;
        this.gridSize = gridSize;

        float minX = Float.MAX_VALUE;
        float minY = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE;
        float maxY = -Float.MAX_VALUE;
        for (int i = 0; i < projectedX.length; i++) {
            minX = Math.min(minX, projectedX[i]);
            minY = Math.min(minY, projectedY[i]);
            maxX = Math.max(maxX, projectedX[i]);
            maxY = Math.max(maxY, projectedY[i]);
        }
        this.bounds = new ScreenRectangle(
            (int) Math.floor(minX),
            (int) Math.floor(minY),
            (int) Math.ceil(maxX - minX),
            (int) Math.ceil(maxY - minY)
        );
    }

    @Override
    public void buildVertices(VertexConsumer vertices) {
        for (int row = 0; row < gridSize; row++) {
            for (int column = 0; column < gridSize; column++) {
                if (!visibleCells[row * gridSize + column]) continue;
                addCell(vertices, row, column);
            }
        }
    }

    private void addCell(VertexConsumer vertices, int row, int column) {
        float u0 = (float) column / gridSize;
        float u1 = (float) (column + 1) / gridSize;
        float v0 = (float) row / gridSize;
        float v1 = (float) (row + 1) / gridSize;
        addVertex(vertices, row, column, u0, v0);
        addVertex(vertices, row + 1, column, u0, v1);
        addVertex(vertices, row + 1, column + 1, u1, v1);
        addVertex(vertices, row, column + 1, u1, v0);
    }

    private void addVertex(VertexConsumer vertices, int row, int column, float u, float v) {
        int index = row * (gridSize + 1) + column;
        vertices.addVertex(projectedX[index], projectedY[index], 0)
            .setUv(u, v)
            .setColor(0xFFFFFFFF);
    }

    @Override
    public RenderPipeline pipeline() {
        return pipeline;
    }

    @Override
    public TextureSetup textureSetup() {
        return textureSetup;
    }

    @Override
    public ScreenRectangle scissorArea() {
        return null;
    }

    @Override
    public ScreenRectangle bounds() {
        return bounds;
    }
}
