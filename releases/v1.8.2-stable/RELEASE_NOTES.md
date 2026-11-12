# SpatialWeb v1.8.2 - Stable Release Notes

**Minecraft Version**: 26.3  
**Mod Loader**: Fabric Loader (>= 0.19.5), Fabric API (>= 0.161.0+26.3)  
**Dependencies**: MCEF Modern (`mcef-modern-0.3.3+mc26.3.jcef146.0.10`)  
**Release Tag**: `v1.8.2-stable`  
**Date**: November 12, 2026  

---

### Highlights & Features

1. **In-World Chromium Web Screens**
   - Live web browsing directly in Minecraft 3D space with high-performance hardware rendering powered by MCEF Modern & RenderPearl.
   - Zero-overhead rendering lifecycle via `LevelRenderEvents.END_MAIN` ensuring full compatibility with classic and translucent render passes.

2. **Per-World & Per-Server Session Persistence**
   - Automatically saves and restores active tabs, URLs, positions, orientations, and sizes per singleplayer world and per multiplayer server (`SpatialSessionManager`).
   - Clean shutdown hooks and auto-sync when closing or leaving worlds.

3. **Player Follow Mode**
   - Toggleable follow button located next to the top move bar.
   - Screens smoothly track player position without overriding user-set facing and rotation angles.

4. **Dynamic & Proportional Chrome Scaling**
   - Handles (top move bar, follow button, bottom minimize bar, and corner L-brackets) scale dynamically according to screen dimensions.
   - Prevents handles from protruding or overlapping on small, narrow, or portrait-oriented screens.
   - Precise 1:1 hit-zone raycasting matching visual geometry.

5. **3D Gizmo & Orientation Control**
   - Move screens in 3D space with mouse drag and distance adjustments.
   - Smooth corner-anchored resizing with aspect-ratio flexibility.
   - 3-axis rotation gizmo (X, Y, Z) with optional angle-grid snapping.

6. **Audio & Mod Integrations**
   - Optional 3D spatial audio with Sound Physics Remastered acoustic occlusion and attenuation.
   - Soft-dependency architecture: works standalone if optional audio mods are absent.

7. **Keybindings & Quick Controls**
   - Custom keybinds for screen spawning, closing focused screen, closing all screens, minimizing, and settings UI.

---

### File Inventory in this Release

- `spatialweb-1.8.2.jar` - Compiled mod binary ready to place in `.minecraft/mods/`
- `spatialweb-1.8.2-sources.jar` - Compiled source jar for development or debugging
- `spatialweb-mc26.3-v1.8.2-source-backup.zip` - Complete, clean standalone source code snapshot
