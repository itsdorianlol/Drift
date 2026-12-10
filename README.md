# Drift

Open-source, non-root **pure RGB color & pixel vision** automation macro for Roblox Fisch on Android — featuring a clean monochrome OLED UI, floating circle overlay, 24 rod presets + custom rods, Bar Left/Right & Ankle-Break physics, Discord webhooks, and an offline Fisch test simulator.

> **Pure Vision Only** — No root, no ADB/Wireless Debugging, and no memory reading required.

## Features (v0.2.0)
- **Full Fisch RGB Color & Pixel Detection (`libdriftvision.so`)**
  - **Fish Color Detection:** Tracks exact Roblox Fisch fish RGB `#434B5B` (+ lighting variants `#4A4A5C` / `#47515D`) with multi-row vertical verification, customizable hex color override, and RGB tolerance slider.
  - **White Catch Bar & Directional Arrow Detection:** Measures exact `barLeft`, `barRight`, `barCenter`, and `barWidth` on `#FFFFFF` AND switches seamlessly to Fisch's `#848587` / `#787773` moving directional arrow when off-fish so tracking never drops.
  - **Shake & Hotbar Vision:** 60 FPS overlay-masked `"Shake"` pill detector and auto-hotbar slot equipped check.
- **Bar Left / Bar Right & Ankle-Break Reel Physics**
  - `SideBarRatio` edge-lock zones (`MaxLeftBar` / `MaxRightBar`) for clean wall pinning without bouncing.
  - Directional `Bar Left` / `Bar Right` multipliers, **Ankle-Break** counter-braking on sudden fish reversals, and **Auto-Adaptive** bar-width gain scaling.
- **24 Built-In Rod Presets + Custom Rod Manager**
  - Pre-configured official Fisch rod presets (from `Auto-Adaptive` and `Steady Rod` to `Rod of the Depths`, `Heaven's Rod`, `No-Life Rod`, `Ethereal Prism Rod`, and `Seraphic Rod`) plus unlimited **Custom Rods** with per-rod `Control`, `Cast Hold`, `SideBarRatio`, `Left/Right Mult`, `Ankle-Break`, `Kp`/`Kd`, and `Skip Shake`.
- **Clean Monochrome UI + Floating Circle Overlay**
  - Draggable circular bubble: **Tap** to expand (`Basics` / `Rods` / `Vision` / `Webhook`), **Drag** to move, **Long-press** to start/stop.
  - Live monochrome **Reel Radar** bar showing `barLeft..barRight`, edge-lock ticks, and exact fish needle.
- **Offline Fisch Test Simulator**
  - Built-in simulator using authentic Roblox Fisch RGB colors (`#434B5B`, `#FFFFFF`, `#848587`) so you can test Drift's 60 FPS color detection and touch physics offline without Wi-Fi.
- **Discord Webhooks**
  - Monochrome embeds for session Start/Stop, configurable catch milestones, and 1-tap Test Webhook.

## Downloads
Download the latest APK directly from the [Releases](../../releases) tab — each release includes only the downloadable `.apk` and its changelog.

## Building Locally
Requires JDK 17+ and Android SDK (API 35 + NDK + CMake 3.22.1):

```bash
./gradlew assembleDebug
```

Output APK: `app/build/outputs/apk/debug/app-debug.apk`

## License
MIT License — see [LICENSE](LICENSE).
