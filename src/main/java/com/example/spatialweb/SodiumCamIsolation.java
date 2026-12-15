package com.example.spatialweb;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3d;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Isolates chunk occlusion culling, render lists, Distant Horizons injections, and
 * frustum state when rendering offscreen Virtual Cam / Call Cam frames.
 */
public final class SodiumCamIsolation {

    private static volatile boolean sodiumInitAttempted = false;
    private static volatile boolean sodiumAvailable = false;
    private static Method mSodiumInstanceNullable;
    private static Field fSwrLastCameraPos;
    private static Field fSwrLastCameraPitch;
    private static Field fSwrLastCameraYaw;
    private static Field fSwrCullMatrix;
    private static Field fSwrLastFogParameters;
    private static Field fSwrRenderSectionManager;

    private static Field fRsmCullResults;
    private static Field fRsmRenderTree;
    private static Field fRsmRenderLists;
    private static Field fRsmTaskLists;
    private static Field fRsmCameraPosition;
    private static Field fRsmNeedsGraphUpdate;
    private static Field fRsmNeedsRenderListUpdate;
    private static Field fRsmCameraChanged;
    private static Field fRsmCameraStableSince;
    private static Field fRsmCameraTimingControl;
    private static Field fRsmRegions;
    private static Method mRsmConsumeCullTaskResults;
    private static Method mRrmGetLoadedRegions;
    private static Method mRrClearAllCachedBatches;

    private static Field fAtcPreviousPosition;
    private static Field fAtcIsSyncRendering;

    private static volatile boolean irisInitAttempted = false;
    private static volatile boolean irisApiReady = false;
    private static Method mIrisGetInstance;
    private static Method mIrisIsShaderPackInUse;

    private static volatile boolean dhInitAttempted = false;
    private static volatile boolean dhReflectReady = false;
    private static volatile boolean loggedDhSkip = false;
    private static Field fDhRenderProxy;
    private static Method mDhGetUseInjections;
    private static Method mDhSetUseInjections;

    private static volatile boolean vanillaInitAttempted = false;
    private static volatile boolean vanillaAvailable = false;
    private static Field fSogFullUpdateTask;
    private static Field fSogCurrentGraph;
    private static Field fSogNeedsFrustumUpdate;
    private static Field fSogNeedsFullUpdate;
    private static Field fSogPrevCamX;
    private static Field fSogPrevCamY;
    private static Field fSogPrevCamZ;
    private static Field fSogPrevFov;
    private static Field fSogLastSmartCull;

    public static final class Snapshot {
        final UUID screenId;
        final Vec3 camPos;
        final float camYaw;
        final float camPitch;

        Object dhRenderProxy;
        boolean disabledDhRenderInjections;

        Object sodiumRenderer;
        Object sodiumRsm;
        Object sodiumAtc;
        Vector3d savedLastCameraPos;
        double savedLastCameraPitch;
        double savedLastCameraYaw;
        Matrix4f savedCullMatrix;
        Object savedLastFogParameters;
        Map<Object, Object> savedCullResults;
        Object savedRenderTree;
        Object savedRenderLists;
        Object savedTaskLists;
        Object savedCameraPosition;
        boolean savedNeedsGraphUpdate;
        boolean savedNeedsRenderListUpdate;
        boolean savedCameraChanged;
        int savedCameraStableSince;
        Vec3 savedAtcPrevPos;
        boolean savedAtcSyncRendering;

        SectionOcclusionGraph vanillaSog;
        Object savedVanillaGraph;
        boolean savedVanillaNeedsFullUpdate;
        double savedVanillaPrevCamX;
        double savedVanillaPrevCamY;
        double savedVanillaPrevCamZ;
        int savedVanillaPrevFov;
        boolean savedVanillaSmartCull;

        Snapshot(UUID screenId, Vec3 camPos, float camYaw, float camPitch) {
            this.screenId = screenId;
            this.camPos = camPos;
            this.camYaw = camYaw;
            this.camPitch = camPitch;
        }
    }

    private SodiumCamIsolation() {}

    private static void ensureDhReflection() {
        if (dhInitAttempted) return;
        dhInitAttempted = true;
        if (!FabricLoader.getInstance().isModLoaded("distanthorizons")) {
            dhReflectReady = false;
            return;
        }
        try {
            Class<?> delayedClass = Class.forName("com.seibel.distanthorizons.api.DhApi$Delayed");
            Class<?> proxyClass = Class.forName("com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderProxy");
            fDhRenderProxy = delayedClass.getField("renderProxy");
            mDhGetUseInjections = proxyClass.getMethod("getUseDhRenderInjections");
            mDhSetUseInjections = proxyClass.getMethod("setUseDhRenderInjections", boolean.class);
            dhReflectReady = true;
        } catch (Throwable t) {
            dhReflectReady = false;
        }
    }

    private static void ensureSodiumReflection() {
        if (sodiumInitAttempted) return;
        sodiumInitAttempted = true;
        try {
            Class<?> swrClass = Class.forName("net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer");
            Class<?> rsmClass = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager");
            Class<?> atcClass = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.occlusion.AsyncCameraTimingControl");

            mSodiumInstanceNullable = swrClass.getMethod("instanceNullable");
            fSwrLastCameraPos = accessibleField(swrClass, "lastCameraPos");
            fSwrLastCameraPitch = accessibleField(swrClass, "lastCameraPitch");
            fSwrLastCameraYaw = accessibleField(swrClass, "lastCameraYaw");
            fSwrCullMatrix = accessibleField(swrClass, "cullMatrix");
            fSwrLastFogParameters = accessibleField(swrClass, "lastFogParameters");
            fSwrRenderSectionManager = accessibleField(swrClass, "renderSectionManager");

            fRsmCullResults = accessibleField(rsmClass, "cullResults");
            fRsmRenderTree = accessibleField(rsmClass, "renderTree");
            fRsmRenderLists = accessibleField(rsmClass, "renderLists");
            fRsmTaskLists = accessibleField(rsmClass, "taskLists");
            fRsmCameraPosition = accessibleField(rsmClass, "cameraPosition");
            fRsmNeedsGraphUpdate = accessibleField(rsmClass, "needsGraphUpdate");
            fRsmNeedsRenderListUpdate = accessibleField(rsmClass, "needsRenderListUpdate");
            fRsmCameraChanged = accessibleField(rsmClass, "cameraChanged");
            fRsmCameraStableSince = accessibleField(rsmClass, "cameraStableSince");
            fRsmCameraTimingControl = accessibleField(rsmClass, "cameraTimingControl");
            fRsmRegions = accessibleField(rsmClass, "regions");
            mRsmConsumeCullTaskResults = rsmClass.getDeclaredMethod("consumeCullTaskResults", boolean.class);
            mRsmConsumeCullTaskResults.setAccessible(true);

            Class<?> rrmClass = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegionManager");
            mRrmGetLoadedRegions = rrmClass.getMethod("getLoadedRegions");
            Class<?> rrClass = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion");
            mRrClearAllCachedBatches = rrClass.getMethod("clearAllCachedBatches");

            fAtcPreviousPosition = accessibleField(atcClass, "previousPosition");
            fAtcIsSyncRendering = accessibleField(atcClass, "isSyncRendering");

            sodiumAvailable = true;
            System.out.println("[SpatialWeb] Sodium cam culling isolation enabled.");
        } catch (Throwable t) {
            sodiumAvailable = false;
        }
    }

    private static void ensureIrisReflection() {
        if (irisInitAttempted) return;
        irisInitAttempted = true;
        if (!FabricLoader.getInstance().isModLoaded("iris")) {
            irisApiReady = false;
            return;
        }
        try {
            Class<?> irisApiClass = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            mIrisGetInstance = irisApiClass.getMethod("getInstance");
            mIrisIsShaderPackInUse = irisApiClass.getMethod("isShaderPackInUse");
            irisApiReady = true;
        } catch (Throwable t) {
            irisApiReady = false;
        }
    }

    public static boolean isIrisShaderPackInUse() {
        ensureIrisReflection();
        if (!irisApiReady) return false;
        try {
            Object api = mIrisGetInstance.invoke(null);
            return api != null && Boolean.TRUE.equals(mIrisIsShaderPackInUse.invoke(api));
        } catch (Throwable t) {
            return false;
        }
    }

    private static void clearAllRegionCachedBatches(Object rsm) {
        if (rsm == null || fRsmRegions == null || mRrmGetLoadedRegions == null || mRrClearAllCachedBatches == null) {
            return;
        }
        try {
            Object regions = fRsmRegions.get(rsm);
            if (regions == null) return;
            Collection<?> loaded = (Collection<?>) mRrmGetLoadedRegions.invoke(regions);
            if (loaded == null) return;
            for (Object region : loaded) {
                if (region != null) {
                    mRrClearAllCachedBatches.invoke(region);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void ensureVanillaReflection() {
        if (vanillaInitAttempted) return;
        vanillaInitAttempted = true;
        try {
            Class<SectionOcclusionGraph> sogClass = SectionOcclusionGraph.class;
            fSogFullUpdateTask = accessibleField(sogClass, "fullUpdateTask");
            fSogCurrentGraph = accessibleField(sogClass, "currentGraph");
            fSogNeedsFrustumUpdate = accessibleField(sogClass, "needsFrustumUpdate");
            fSogNeedsFullUpdate = accessibleField(sogClass, "needsFullUpdate");
            fSogPrevCamX = accessibleField(sogClass, "prevCamX");
            fSogPrevCamY = accessibleField(sogClass, "prevCamY");
            fSogPrevCamZ = accessibleField(sogClass, "prevCamZ");
            fSogPrevFov = accessibleField(sogClass, "prevFov");
            fSogLastSmartCull = accessibleField(sogClass, "lastSmartCull");
            vanillaAvailable = true;
        } catch (Throwable t) {
            vanillaAvailable = false;
        }
    }

    private static Field accessibleField(Class<?> cls, String name) throws NoSuchFieldException {
        Field f = cls.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    public static void cleanupScreen(UUID screenId) {
        // Isolation state is scoped per capture snapshot
    }

    public static void clearAll() {
        // Isolation state is scoped per capture snapshot
    }

    public static void evictStaleCaches(long maxAgeMs) {
        // Isolation state is scoped per capture snapshot
    }

    public static Snapshot beginCamCapture(Minecraft mc, UUID screenId) {
        return beginCamCapture(mc, screenId, SpatialVoiceCamBridge.captureCamPos, SpatialVoiceCamBridge.captureCamYaw, SpatialVoiceCamBridge.captureCamPitch);
    }

    @SuppressWarnings("unchecked")
    public static Snapshot beginCamCapture(Minecraft mc, UUID screenId, Vec3 camPos, float camYaw, float camPitch) {
        if (mc == null || mc.levelRenderer == null || screenId == null) return null;
        Snapshot snap = new Snapshot(screenId, camPos, camYaw, camPitch);

        ensureDhReflection();
        if (dhReflectReady) {
            try {
                Object proxy = fDhRenderProxy.get(null);
                if (proxy != null && Boolean.TRUE.equals(mDhGetUseInjections.invoke(proxy))) {
                    mDhSetUseInjections.invoke(proxy, Boolean.FALSE);
                    snap.dhRenderProxy = proxy;
                    snap.disabledDhRenderInjections = true;
                    if (!loggedDhSkip) {
                        loggedDhSkip = true;
                        System.out.println("[SpatialWeb] Distant Horizons cam pass skip enabled.");
                    }
                }
            } catch (Throwable ignored) {}
        }

        ensureSodiumReflection();
        if (sodiumAvailable) {
            try {
                Object swr = mSodiumInstanceNullable.invoke(null);
                if (swr != null) {
                    Object rsm = fSwrRenderSectionManager.get(swr);
                    if (rsm != null) {
                        mRsmConsumeCullTaskResults.invoke(rsm, Boolean.TRUE);
                        Object atc = fRsmCameraTimingControl.get(rsm);

                        snap.sodiumRenderer = swr;
                        snap.sodiumRsm = rsm;
                        snap.sodiumAtc = atc;

                        Vector3d pos = (Vector3d) fSwrLastCameraPos.get(swr);
                        snap.savedLastCameraPos = pos != null ? new Vector3d(pos) : null;
                        snap.savedLastCameraPitch = fSwrLastCameraPitch.getDouble(swr);
                        snap.savedLastCameraYaw = fSwrLastCameraYaw.getDouble(swr);
                        Matrix4f mat = (Matrix4f) fSwrCullMatrix.get(swr);
                        snap.savedCullMatrix = mat != null ? new Matrix4f(mat) : null;
                        snap.savedLastFogParameters = fSwrLastFogParameters.get(swr);

                        Map<Object, Object> cullResults = (Map<Object, Object>) fRsmCullResults.get(rsm);
                        snap.savedCullResults = cullResults != null ? new HashMap<>(cullResults) : null;
                        snap.savedRenderTree = fRsmRenderTree.get(rsm);
                        snap.savedRenderLists = fRsmRenderLists.get(rsm);
                        snap.savedTaskLists = fRsmTaskLists.get(rsm);
                        snap.savedCameraPosition = fRsmCameraPosition.get(rsm);
                        snap.savedNeedsGraphUpdate = fRsmNeedsGraphUpdate.getBoolean(rsm);
                        snap.savedNeedsRenderListUpdate = fRsmNeedsRenderListUpdate.getBoolean(rsm);
                        snap.savedCameraChanged = fRsmCameraChanged.getBoolean(rsm);
                        snap.savedCameraStableSince = fRsmCameraStableSince.getInt(rsm);

                        if (atc != null) {
                            snap.savedAtcPrevPos = (Vec3) fAtcPreviousPosition.get(atc);
                            snap.savedAtcSyncRendering = fAtcIsSyncRendering.getBoolean(atc);
                        }

                        if (camPos != null) {
                            fSwrLastCameraPos.set(swr, new Vector3d(camPos.x, camPos.y, camPos.z));
                        }
                        fRsmNeedsGraphUpdate.setBoolean(rsm, false);
                        fRsmNeedsRenderListUpdate.setBoolean(rsm, true);
                        fRsmCameraChanged.setBoolean(rsm, false);
                        if (atc != null) {
                            // Setting previousPosition=null forces AsyncCameraTimingControl.getShouldRenderSync=true,
                            // running Sodium's synchronous renderOutOfGraph path without disrupting player cull trees
                            fAtcPreviousPosition.set(atc, null);
                            fAtcIsSyncRendering.setBoolean(atc, true);
                        }
                        clearAllRegionCachedBatches(rsm);
                        return snap;
                    }
                }
            } catch (Throwable t) {
                sodiumAvailable = false;
            }
        }

        ensureVanillaReflection();
        if (vanillaAvailable) {
            try {
                SectionOcclusionGraph sog = mc.levelRenderer.sectionOcclusionGraph();
                if (sog != null) {
                    Future<?> task = (Future<?>) fSogFullUpdateTask.get(sog);
                    if (task != null) {
                        try { task.get(); } catch (Throwable ignored) {}
                        fSogFullUpdateTask.set(sog, null);
                    }
                    snap.vanillaSog = sog;
                    AtomicReference<?> graphRef = (AtomicReference<?>) fSogCurrentGraph.get(sog);
                    snap.savedVanillaGraph = graphRef != null ? graphRef.get() : null;
                    snap.savedVanillaNeedsFullUpdate = fSogNeedsFullUpdate.getBoolean(sog);
                    snap.savedVanillaPrevCamX = fSogPrevCamX.getDouble(sog);
                    snap.savedVanillaPrevCamY = fSogPrevCamY.getDouble(sog);
                    snap.savedVanillaPrevCamZ = fSogPrevCamZ.getDouble(sog);
                    snap.savedVanillaPrevFov = fSogPrevFov.getInt(sog);
                    snap.savedVanillaSmartCull = fSogLastSmartCull.getBoolean(sog);
                    fSogNeedsFullUpdate.setBoolean(sog, true);
                    return snap;
                }
            } catch (Throwable t) {
                vanillaAvailable = false;
            }
        }
        return snap.disabledDhRenderInjections ? snap : null;
    }

    private static void restoreDh(Snapshot snap) {
        if (snap != null && snap.disabledDhRenderInjections && snap.dhRenderProxy != null && mDhSetUseInjections != null) {
            try {
                mDhSetUseInjections.invoke(snap.dhRenderProxy, Boolean.TRUE);
            } catch (Throwable ignored) {}
        }
    }

    @SuppressWarnings("unchecked")
    public static void endCamCapture(Minecraft mc, Snapshot snap) {
        if (snap == null) return;
        try {
            if (snap.sodiumRenderer != null && snap.sodiumRsm != null && sodiumAvailable) {
                try {
                    Object rsm = snap.sodiumRsm;
                    Object swr = snap.sodiumRenderer;

                    mRsmConsumeCullTaskResults.invoke(rsm, Boolean.TRUE);
                    boolean dirtiedGraph = fRsmNeedsGraphUpdate.getBoolean(rsm);

                    fSwrLastCameraPos.set(swr, snap.savedLastCameraPos);
                    fSwrLastCameraPitch.setDouble(swr, snap.savedLastCameraPitch);
                    fSwrLastCameraYaw.setDouble(swr, snap.savedLastCameraYaw);
                    fSwrCullMatrix.set(swr, snap.savedCullMatrix);
                    fSwrLastFogParameters.set(swr, snap.savedLastFogParameters);

                    Map<Object, Object> cullResults = (Map<Object, Object>) fRsmCullResults.get(rsm);
                    if (cullResults != null) {
                        cullResults.clear();
                        if (snap.savedCullResults != null) {
                            cullResults.putAll(snap.savedCullResults);
                        }
                    }
                    fRsmRenderTree.set(rsm, snap.savedRenderTree);
                    fRsmRenderLists.set(rsm, snap.savedRenderLists);
                    fRsmTaskLists.set(rsm, snap.savedTaskLists);
                    fRsmCameraPosition.set(rsm, snap.savedCameraPosition);
                    fRsmNeedsGraphUpdate.setBoolean(rsm, snap.savedNeedsGraphUpdate || dirtiedGraph);
                    // Force main pass to re-traverse the restored SectionTree so per-region ChunkRenderLists match the player view
                    fRsmNeedsRenderListUpdate.setBoolean(rsm, true);
                    fRsmCameraChanged.setBoolean(rsm, snap.savedCameraChanged);
                    fRsmCameraStableSince.setInt(rsm, snap.savedCameraStableSince);

                    if (snap.sodiumAtc != null) {
                        fAtcPreviousPosition.set(snap.sodiumAtc, snap.savedAtcPrevPos);
                        fAtcIsSyncRendering.setBoolean(snap.sodiumAtc, snap.savedAtcSyncRendering);
                    }
                    clearAllRegionCachedBatches(rsm);
                    return;
                } catch (Throwable t) {
                    sodiumAvailable = false;
                }
            }

            if (snap.vanillaSog != null && vanillaAvailable) {
                try {
                    SectionOcclusionGraph sog = snap.vanillaSog;
                    Future<?> task = (Future<?>) fSogFullUpdateTask.get(sog);
                    if (task != null) {
                        try { task.get(); } catch (Throwable ignored) {}
                        fSogFullUpdateTask.set(sog, null);
                    }
                    AtomicReference<Object> graphRef = (AtomicReference<Object>) fSogCurrentGraph.get(sog);
                    if (graphRef != null && snap.savedVanillaGraph != null) {
                        graphRef.set(snap.savedVanillaGraph);
                    }
                    fSogNeedsFullUpdate.setBoolean(sog, snap.savedVanillaNeedsFullUpdate);
                    fSogPrevCamX.setDouble(sog, snap.savedVanillaPrevCamX);
                    fSogPrevCamY.setDouble(sog, snap.savedVanillaPrevCamY);
                    fSogPrevCamZ.setDouble(sog, snap.savedVanillaPrevCamZ);
                    fSogPrevFov.setInt(sog, snap.savedVanillaPrevFov);
                    fSogLastSmartCull.setBoolean(sog, snap.savedVanillaSmartCull);

                    AtomicBoolean needsFrustum = (AtomicBoolean) fSogNeedsFrustumUpdate.get(sog);
                    if (needsFrustum != null) {
                        needsFrustum.set(true);
                    }
                } catch (Throwable ignored) {}
            }
        } finally {
            restoreDh(snap);
        }
    }
}
