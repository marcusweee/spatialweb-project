package com.example.spatialweb.mixin;

import com.example.spatialweb.SpatialManager;
import com.example.spatialweb.SpatialStreamManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.dimaskama.mcef.api.MCEFBrowser;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.MouseButtonEvent;
import org.cef.browser.CefBrowser;
import org.cef.browser.CustomCefBrowserOsr;
import org.cef.callback.CefDragData;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.awt.Rectangle;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

@Mixin(targets = "net.dimaskama.mcef.impl.MCEFBrowserImpl", remap = false)
public abstract class MCEFBrowserImplMixin extends CustomCefBrowserOsr {

    private MCEFBrowserImplMixin() {
        super(null, null, false, null, null);
    }

    @Shadow(remap = false)
    private int lastPressedMouseButton;

    @Shadow(remap = false)
    private boolean lastMouseEntered;

    @Shadow(remap = false)
    private GpuTexture gpuTexture;

    @Shadow(remap = false)
    private GpuTextureView gpuTextureView;

    @Unique
    private final Object spatialweb$paintLock = new Object();
    @Unique
    private ByteBuffer spatialweb$pendingBuf = null;
    @Unique
    private ByteBuffer spatialweb$recycleBuf = null;
    @Unique
    private int spatialweb$pendingW = 0;
    @Unique
    private int spatialweb$pendingH = 0;
    @Unique
    private int spatialweb$dirtyX = 0;
    @Unique
    private int spatialweb$dirtyY = 0;
    @Unique
    private int spatialweb$dirtyW = 0;
    @Unique
    private int spatialweb$dirtyH = 0;
    @Unique
    private boolean spatialweb$pendingFull = false;
    @Unique
    private boolean spatialweb$uploadQueued = false;
    @Unique
    private boolean spatialweb$closed = false;
    @Unique
    private final Runnable spatialweb$flushTask = this::spatialweb$flushPendingPaint;

    @Shadow(remap = false)
    private static int toAwtInputModifiers(int mods) {
        return 0;
    }

    @Shadow(remap = false)
    private static int toAwtMouseButton(int button) {
        return 0;
    }

    @Inject(method = "onMouseClicked", at = @At("HEAD"), cancellable = true, remap = false)
    private void spatialweb$fixMousePressedModifiers(MouseButtonEvent event, boolean doubleClick, CallbackInfo ci) {
        int btn = toAwtMouseButton(event.button());
        this.lastPressedMouseButton = btn;
        int mods = toAwtInputModifiers(event.modifiers());
        if (btn != 0) {
            mods |= InputEvent.getMaskForButton(btn);
        }
        this.sendMouseEvent(new MouseEvent(
            this.component,
            MouseEvent.MOUSE_PRESSED,
            System.currentTimeMillis(),
            mods,
            (int) event.x(),
            (int) event.y(),
            doubleClick ? 2 : 1,
            false,
            btn
        ));
        ci.cancel();
    }

    @Inject(method = "onMouseMoved", at = @At("HEAD"), cancellable = true, remap = false)
    private void spatialweb$fixMouseMovedModifiers(int x, int y, CallbackInfo ci) {
        long time = System.currentTimeMillis();
        boolean inside = x >= 0 && x < this.browserRect.width && y >= 0 && y < this.browserRect.height;
        if (this.lastMouseEntered) {
            if (!inside) {
                this.lastMouseEntered = false;
                this.sendMouseEvent(new MouseEvent(this.component, MouseEvent.MOUSE_EXITED, time, 0, x, y, 0, false));
            }
        } else if (inside) {
            this.lastMouseEntered = true;
            this.sendMouseEvent(new MouseEvent(this.component, MouseEvent.MOUSE_ENTERED, time, 0, x, y, 0, false));
        }
        int moveMods = 0;
        if (this.lastPressedMouseButton > 0) {
            moveMods = InputEvent.getMaskForButton(this.lastPressedMouseButton);
        }
        this.sendMouseEvent(new MouseEvent(
            this.component,
            this.lastPressedMouseButton == 0 ? MouseEvent.MOUSE_MOVED : MouseEvent.MOUSE_DRAGGED,
            time,
            moveMods,
            x,
            y,
            0,
            false
        ));
        ci.cancel();
    }

    @Inject(method = "onPaint", at = @At("HEAD"), cancellable = true, remap = false)
    private void spatialweb$optimizedOnPaint(
        CefBrowser cefBrowser,
        boolean popup,
        Rectangle[] dirtyRects,
        ByteBuffer buffer,
        int width,
        int height,
        CallbackInfo ci
    ) {
        if (dirtyRects == null || dirtyRects.length == 0 || popup || buffer == null || width <= 0 || height <= 0) {
            super.onPaint(cefBrowser, popup, dirtyRects, buffer, width, height);
            ci.cancel();
            return;
        }
        MCEFBrowser selfBrowser = (Object) this instanceof MCEFBrowser b ? b : null;
        if (this.gpuTexture != null && selfBrowser != null && SpatialManager.shouldSkipBrowserPaint(selfBrowser)) {
            super.onPaint(cefBrowser, popup, dirtyRects, buffer, width, height);
            ci.cancel();
            return;
        }

        int minX = width;
        int minY = height;
        int maxX = 0;
        int maxY = 0;
        for (Rectangle r : dirtyRects) {
            if (r == null || r.width <= 0 || r.height <= 0) continue;
            if (r.x < minX) minX = r.x;
            if (r.y < minY) minY = r.y;
            int rx2 = r.x + r.width;
            int ry2 = r.y + r.height;
            if (rx2 > maxX) maxX = rx2;
            if (ry2 > maxY) maxY = ry2;
        }
        minX = Math.max(0, minX);
        minY = Math.max(0, minY);
        maxX = Math.min(width, maxX);
        maxY = Math.min(height, maxY);
        int boxW = maxX - minX;
        int boxH = maxY - minY;
        if (boxW <= 0 || boxH <= 0) {
            super.onPaint(cefBrowser, popup, dirtyRects, buffer, width, height);
            ci.cancel();
            return;
        }

        boolean full;
        int copyX;
        int copyY;
        int copyW;
        int copyH;
        int pixelCount;
        int neededBytes;
        ByteBuffer dst;

        synchronized (this.spatialweb$paintLock) {
            if (this.spatialweb$closed) {
                ci.cancel();
                return;
            }
            GpuTexture curTex = this.gpuTexture;
            boolean broadcasting = SpatialStreamManager.hasActiveBroadcasters();
            boolean canPartial = curTex != null
                && curTex.getWidth(0) == width
                && curTex.getHeight(0) == height
                && !broadcasting
                && (long) boxW * (long) boxH * 2L < (long) width * (long) height;

            full = this.spatialweb$pendingBuf != null || !canPartial;
            copyX = full ? 0 : minX;
            copyY = full ? 0 : minY;
            copyW = full ? width : boxW;
            copyH = full ? height : boxH;
            pixelCount = copyW * copyH;
            neededBytes = pixelCount * 4;

            dst = this.spatialweb$recycleBuf;
            if (dst != null) {
                this.spatialweb$recycleBuf = null;
            }
        }

        if (dst == null || dst.capacity() < neededBytes || dst.capacity() > Math.max(neededBytes * 3, 256 * 1024)) {
            if (dst != null) {
                MemoryUtil.memFree(dst);
            }
            dst = MemoryUtil.memAlloc(neededBytes);
        }

        dst.position(0).limit(neededBytes);
        long totalSrcBytes = (long) width * (long) height * 4L;
        if (ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN
            && buffer.isDirect()
            && buffer.remaining() >= totalSrcBytes) {
            long srcAddr = MemoryUtil.memAddress(buffer);
            long dstAddr = MemoryUtil.memAddress(dst);
            if (full) {
                long byteOff = 0L;
                long limit8 = ((long) pixelCount & ~7L) * 4L;
                while (byteOff < limit8) {
                    long p01 = MemoryUtil.memGetLong(srcAddr + byteOff);
                    long p23 = MemoryUtil.memGetLong(srcAddr + byteOff + 8L);
                    long p45 = MemoryUtil.memGetLong(srcAddr + byteOff + 16L);
                    long p67 = MemoryUtil.memGetLong(srcAddr + byteOff + 24L);
                    MemoryUtil.memPutLong(dstAddr + byteOff, (p01 & 0xFF00FF00FF00FF00L) | ((p01 >>> 16) & 0x000000FF000000FFL) | ((p01 & 0x000000FF000000FFL) << 16));
                    MemoryUtil.memPutLong(dstAddr + byteOff + 8L, (p23 & 0xFF00FF00FF00FF00L) | ((p23 >>> 16) & 0x000000FF000000FFL) | ((p23 & 0x000000FF000000FFL) << 16));
                    MemoryUtil.memPutLong(dstAddr + byteOff + 16L, (p45 & 0xFF00FF00FF00FF00L) | ((p45 >>> 16) & 0x000000FF000000FFL) | ((p45 & 0x000000FF000000FFL) << 16));
                    MemoryUtil.memPutLong(dstAddr + byteOff + 24L, (p67 & 0xFF00FF00FF00FF00L) | ((p67 >>> 16) & 0x000000FF000000FFL) | ((p67 & 0x000000FF000000FFL) << 16));
                    byteOff += 32L;
                }
                long limit2 = ((long) pixelCount & ~1L) * 4L;
                while (byteOff < limit2) {
                    long p = MemoryUtil.memGetLong(srcAddr + byteOff);
                    MemoryUtil.memPutLong(dstAddr + byteOff, (p & 0xFF00FF00FF00FF00L) | ((p >>> 16) & 0x000000FF000000FFL) | ((p & 0x000000FF000000FFL) << 16));
                    byteOff += 8L;
                }
                if ((pixelCount & 1) != 0) {
                    int bgra = MemoryUtil.memGetInt(srcAddr + byteOff);
                    MemoryUtil.memPutInt(
                        dstAddr + byteOff,
                        (bgra & 0xFF00FF00) | ((bgra >>> 16) & 0xFF) | ((bgra & 0xFF) << 16)
                    );
                }
            } else {
                int pairEnd = copyW & ~1;
                for (int row = 0; row < copyH; row++) {
                    long srcRowOff = ((long) (copyY + row) * width + copyX) * 4L;
                    long dstRowOff = ((long) row * copyW) * 4L;
                    long cOff = 0L;
                    long pairBytes = (long) pairEnd * 4L;
                    while (cOff < pairBytes) {
                        long p = MemoryUtil.memGetLong(srcAddr + srcRowOff + cOff);
                        MemoryUtil.memPutLong(dstAddr + dstRowOff + cOff, (p & 0xFF00FF00FF00FF00L) | ((p >>> 16) & 0x000000FF000000FFL) | ((p & 0x000000FF000000FFL) << 16));
                        cOff += 8L;
                    }
                    if ((copyW & 1) != 0) {
                        int bgra = MemoryUtil.memGetInt(srcAddr + srcRowOff + cOff);
                        MemoryUtil.memPutInt(
                            dstAddr + dstRowOff + cOff,
                            (bgra & 0xFF00FF00) | ((bgra >>> 16) & 0xFF) | ((bgra & 0xFF) << 16)
                        );
                    }
                }
            }
        } else {
            IntBuffer srcInts = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
            IntBuffer dstInts = dst.duplicate().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
            if (full) {
                int total = Math.min(pixelCount, srcInts.remaining());
                for (int i = 0; i < total; i++) {
                    int bgra = srcInts.get(i);
                    dstInts.put(i, (bgra & 0xFF00FF00) | ((bgra >>> 16) & 0xFF) | ((bgra & 0xFF) << 16));
                }
            } else {
                for (int row = 0; row < copyH; row++) {
                    int srcBase = (copyY + row) * width + copyX;
                    int dstBase = row * copyW;
                    for (int col = 0; col < copyW; col++) {
                        int bgra = srcInts.get(srcBase + col);
                        dstInts.put(dstBase + col, (bgra & 0xFF00FF00) | ((bgra >>> 16) & 0xFF) | ((bgra & 0xFF) << 16));
                    }
                }
            }
        }
        dst.position(0).limit(neededBytes);

        synchronized (this.spatialweb$paintLock) {
            if (this.spatialweb$closed) {
                MemoryUtil.memFree(dst);
                ci.cancel();
                return;
            }
            if (this.spatialweb$pendingBuf != null) {
                if (this.spatialweb$recycleBuf == null) {
                    this.spatialweb$recycleBuf = this.spatialweb$pendingBuf;
                } else {
                    MemoryUtil.memFree(this.spatialweb$pendingBuf);
                }
            }
            this.spatialweb$pendingBuf = dst;
            this.spatialweb$pendingW = width;
            this.spatialweb$pendingH = height;
            this.spatialweb$pendingFull = full;
            this.spatialweb$dirtyX = copyX;
            this.spatialweb$dirtyY = copyY;
            this.spatialweb$dirtyW = copyW;
            this.spatialweb$dirtyH = copyH;

            if (!this.spatialweb$uploadQueued) {
                Minecraft mc = Minecraft.getInstance();
                if (mc != null) {
                    this.spatialweb$uploadQueued = true;
                    mc.execute(this.spatialweb$flushTask);
                }
            }
        }

        super.onPaint(cefBrowser, popup, dirtyRects, buffer, width, height);
        ci.cancel();
    }

    @Unique
    private void spatialweb$flushPendingPaint() {
        ByteBuffer buf;
        int w;
        int h;
        boolean full;
        int dx;
        int dy;
        int dw;
        int dh;
        synchronized (this.spatialweb$paintLock) {
            this.spatialweb$uploadQueued = false;
            if (this.spatialweb$closed || this.spatialweb$pendingBuf == null) {
                return;
            }
            buf = this.spatialweb$pendingBuf;
            this.spatialweb$pendingBuf = null;
            w = this.spatialweb$pendingW;
            h = this.spatialweb$pendingH;
            full = this.spatialweb$pendingFull;
            dx = this.spatialweb$dirtyX;
            dy = this.spatialweb$dirtyY;
            dw = this.spatialweb$dirtyW;
            dh = this.spatialweb$dirtyH;
        }

        try {
            if (full && SpatialStreamManager.hasActiveBroadcasters() && (Object) this instanceof MCEFBrowser browser) {
                SpatialStreamManager.onBrowserFrame(browser, buf, w, h);
            }
            if (this.gpuTexture == null || this.gpuTexture.getWidth(0) != w || this.gpuTexture.getHeight(0) != h) {
                if (!full) {
                    return;
                }
                if (this.gpuTextureView != null) {
                    this.gpuTextureView.close();
                    this.gpuTextureView = null;
                }
                if (this.gpuTexture != null) {
                    this.gpuTexture.close();
                    this.gpuTexture = null;
                }
                this.gpuTexture = RenderSystem.getDevice().createTexture(
                    "MCEFBrowser",
                    15,
                    GpuFormat.RGBA8_UNORM,
                    w,
                    h,
                    1,
                    1
                );
                this.gpuTextureView = RenderSystem.getDevice().createTextureView(this.gpuTexture);
            }
            int bytes = (full ? w * h : dw * dh) * 4;
            buf.position(0).limit(bytes);
            RenderSystem.getDevice().createCommandEncoder().writeToTexture(
                this.gpuTexture,
                buf,
                0,
                0,
                full ? 0 : dx,
                full ? 0 : dy,
                full ? w : dw,
                full ? h : dh
            );
        } catch (Throwable t) {
            System.err.println("[SpatialWeb] Mixin upload error: " + t.getMessage());
        } finally {
            synchronized (this.spatialweb$paintLock) {
                if (this.spatialweb$closed || this.spatialweb$recycleBuf != null) {
                    MemoryUtil.memFree(buf);
                } else {
                    this.spatialweb$recycleBuf = buf;
                }
            }
        }
    }

    @Inject(method = "close()V", at = @At("HEAD"), remap = false)
    private void spatialweb$freePaintBuffers(CallbackInfo ci) {
        synchronized (this.spatialweb$paintLock) {
            this.spatialweb$closed = true;
            this.spatialweb$uploadQueued = false;
            if (this.spatialweb$pendingBuf != null) {
                MemoryUtil.memFree(this.spatialweb$pendingBuf);
                this.spatialweb$pendingBuf = null;
            }
            if (this.spatialweb$recycleBuf != null) {
                MemoryUtil.memFree(this.spatialweb$recycleBuf);
                this.spatialweb$recycleBuf = null;
            }
        }
    }

    /**
     * CustomCefBrowserOsr.startDragging returns true without ever calling dragSourceEndedAt /
     * dragSourceSystemDragEnded, leaving Chromium stuck in an unterminated drag state that drops
     * subsequent mouseup/click events on web pages and canvas games.
     */
    public boolean startDragging(CefBrowser browser, CefDragData dragData, int mask, int x, int y) {
        return false;
    }
}
