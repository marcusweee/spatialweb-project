package com.example.spatialweb;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.lang.reflect.Method;

public final class SoundPhysicsBridge {
    private static boolean checked = false;
    private static Method calculateOcclusionMethod = null;
    private static Method runOcclusionMethod = null;
    private static final Identifier SCREEN_SOUND_ID = Identifier.fromNamespaceAndPath("spatialweb", "screen");

    public record Acoustics(float gainFactor, float cutoffFrequency) {}
    public static final Acoustics DEFAULT_ACOUSTICS = new Acoustics(1.0f, 20000.0f);
    public static final boolean SOUND_PHYSICS_LOADED =
        net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("sound_physics_remastered");

    private SoundPhysicsBridge() {}

    private static void init() {
        if (checked) return;
        checked = true;
        try {
            Class<?> spClass = Class.forName("com.sonicether.soundphysics.SoundPhysics");
            try {
                calculateOcclusionMethod = spClass.getDeclaredMethod(
                    "calculateOcclusion",
                    Vec3.class,
                    Vec3.class,
                    SoundSource.class,
                    Identifier.class
                );
                calculateOcclusionMethod.setAccessible(true);
            } catch (Throwable ignored) {}

            try {
                runOcclusionMethod = spClass.getDeclaredMethod("runOcclusion", Vec3.class, Vec3.class);
                runOcclusionMethod.setAccessible(true);
            } catch (Throwable ignored) {}

            System.out.println("[SpatialWeb] Sound Physics Remastered integration hooked successfully!");
        } catch (ClassNotFoundException e) {
            // Sound Physics Remastered not present; physical world raycasting fallback active
        } catch (Throwable t) {
            System.err.println("[SpatialWeb] Could not hook Sound Physics: " + t.getMessage());
        }
    }

    public static boolean isSoundPhysicsLoaded() {
        return SOUND_PHYSICS_LOADED;
    }

    public static Acoustics evaluate(Vec3 soundPos, Vec3 listenerPos, ClientLevel level) {
        if (!SOUND_PHYSICS_LOADED) {
            return DEFAULT_ACOUSTICS;
        }
        init();
        double occlusion = 0.0;
        boolean computedBySp = false;

        if (calculateOcclusionMethod != null) {
            try {
                Object res = calculateOcclusionMethod.invoke(null, soundPos, listenerPos, SoundSource.RECORDS, SCREEN_SOUND_ID);
                if (res instanceof Number num) {
                    occlusion = num.doubleValue();
                    computedBySp = true;
                }
            } catch (Throwable ignored) {}
        }

        if (!computedBySp && runOcclusionMethod != null) {
            try {
                Object res = runOcclusionMethod.invoke(null, soundPos, listenerPos);
                if (res instanceof Number num) {
                    occlusion = num.doubleValue();
                    computedBySp = true;
                }
            } catch (Throwable ignored) {}
        }

        if (!computedBySp && level != null) {
            try {
                occlusion = raycastOcclusion(soundPos, listenerPos, level);
            } catch (Throwable t) {
                occlusion = 0.0;
            }
        }

        // Sound Physics Remastered acoustic mapping:
        // cutoffFactor = exp(-occlusion * 0.85)
        // gainFactor = pow(cutoffFactor, 0.15)
        // cutoffFrequency = 20000 * cutoffFactor (clamped between 400Hz and 20000Hz)
        float cutoffFactor = (float) Math.exp(-Math.max(0.0, occlusion) * 0.85);
        float cutoffFreq = (float) Math.clamp(Math.round(20000.0f * cutoffFactor), 400.0f, 20000.0f);
        float gainFactor = (float) Math.clamp(Math.pow(cutoffFactor, 0.15), 0.28f, 1.0f);

        return new Acoustics(gainFactor, cutoffFreq);
    }

    private static double raycastOcclusion(Vec3 start, Vec3 end, ClientLevel level) {
        double dist = start.distanceTo(end);
        if (dist < 0.1) return 0.0;

        BlockHitResult hit = level.clip(new ClipContext(start, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, net.minecraft.world.phys.shapes.CollisionContext.empty()));
        if (hit.getType() == HitResult.Type.MISS) {
            return 0.0;
        }

        // Trace along line of sight to accumulate block occlusion
        int steps = (int) Math.min(32, Math.max(4, Math.ceil(dist / 0.5)));
        double occ = 0.0;
        BlockPos lastPos = null;
        Vec3 delta = end.subtract(start);

        for (int i = 1; i < steps; i++) {
            double frac = (double) i / steps;
            Vec3 sample = start.add(delta.scale(frac));
            BlockPos pos = BlockPos.containing(sample.x, sample.y, sample.z);
            if (pos.equals(lastPos)) continue;
            lastPos = pos;

            BlockState state = level.getBlockState(pos);
            if (state.isAir()) continue;

            if (!state.getFluidState().isEmpty()) {
                occ += 0.35;
            } else if (state.isSolidRender()) {
                occ += 1.0;
            } else {
                occ += 0.40;
            }
        }
        return Math.min(occ, 6.0);
    }
}
