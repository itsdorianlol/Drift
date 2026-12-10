# Changelog

All notable changes to **Drift** are documented in this file.

## [0.3.0] - 2026-12-10

### Fixed
- **Critical 220ms Touch Lag Fix (`DriftTouchService`)**: Replaced 200ms timer-based holds with a callback-chained **28ms `GestureResultCallback` state machine** (~14ms average release latency, zero gesture collisions, automatic recovery from OS `onCancelled` events).
- **Critical Landscape `MediaProjection` Letterbox Fix (`VisionCaptureManager`)**: Uses live `DisplayManager` physical mode + `Display.rotation` + `DisplayListener` so switching from portrait to landscape immediately resizes capture to full native resolution with zero black bars.
- **Landscape Overlay UI Overhaul (`overlay_circle.xml`, `DriftOverlayService`)**: Replaced tall nested ScrollViews with a single dynamically screen-sized `ScrollView`, pinned compact header, pinned bottom Radar + `START`/`STOP` bar, screen-edge position clamping on drag & rotation, and **Auto-Collapse to Circle on Start** so the overlay never clips or covers the reel bar.
- **Instant Active Reel Lock (`DriftEngine`)**: Immediately jumps into `REEL` whenever a Fisch reel bar is detected during `EQUIP` or `CAST`.

### Improved
- **Predictive Stopping-Distance Bang-Bang Physics (`ReelController`)**: Explicitly tracks bar velocity (`barVel`) and quadratic stopping inertia alongside fish velocity lead, Bar Left/Right `SideBarRatio` wall locks, and Ankle-Break counter-braking (verified in closed-loop simulation: Normal 91% on-fish / 100% catch, Mythical 100% catch, Boss 95% catch).

## [0.2.0] - 2026-12-10

### Added
- **Full Roblox Fisch RGB Color & Pixel Detection Engine (`libdriftvision.so`)**:
  - Exact RGB fish marker detection (`#434B5B` + lighting variants `#4A4A5C` / `#47515D`) with vertical multi-row verification, white-bar notch fallback, and configurable hex override + RGB tolerance slider.
  - Exact white catch bar (`#FFFFFF`) tracking with fish-gap bridging and live `barLeft`, `barRight`, `barCenter`, and `barWidth` measurement.
  - Moving bar / directional arrow RGB detection (`#848587` / `#878584` / `#787773` / `#7A7873`) so Drift never loses tracking when the fish darts outside the white bar and the bar dims.
- **Bar Left / Bar Right Edge-Lock & Ankle-Break Physics (`ReelController`)**:
  - `SideBarRatio` wall-lock zones (`MaxLeftBar` / `MaxRightBar`) that pin cleanly against the left and right edges without bouncing.
  - Directional `Bar Left` & `Bar Right` multipliers, **Ankle-Break** counter-braking on rapid fish reversals, and Arrow Left/Right off-fish chase (`ARROW <<<` / `ARROW >>>`).
  - Auto-Adaptive bar-width gain scaling for any rod.
- **24 Built-In Rod Presets + Unlimited Custom Rods (`RodProfile`)**:
  - Includes `Auto-Adaptive (Any Rod)`, `Flimsy`, `Training`, `Carbon`, `Steady`, `Magnet`, `Fortune`, `Mythical`, `Aurora`, `Trident`, `Kings`, `Destiny`, `Sunken`, `Rod of the Depths`, `Heaven's`, `Kraken`, `Poseidon`, `Tempest`, `Challenger's`, `No-Life`, `Ethereal Prism`, `Seraphic`, `Verdant Oath`, and `Masterline` rods with official `Control` stats and instant-lure `Skip Shake` flags.
  - Add, tune, reset, and delete unlimited **Custom Rods** persisted locally via JSON.
  - Crash-proof inline monochrome rod selector inside the floating overlay (zero `PopupWindow` Android 14/15/16 overlay crashes).
- **Live Monochrome Reel Radar (`ReelPreviewBarView`)**: Real-time mini bar inside the `Basics` tab showing `barLeft..barRight`, `SideBarRatio` edge ticks, white vs. arrow tracking mode, and exact detected fish needle.
- **Offline Fisch Test Simulator (`ReelSimulatorActivity`)**: Built-in landscape simulator rendering authentic Roblox Fisch RGB colors (`#434B5B` fish, `#FFFFFF` bar, `#848587` directional arrow, `#FFFFFF` `"Shake"` pill) across 4 difficulties (`Easy`, `Normal`, `Mythical`, `Boss`) so you can test Drift live without Wi-Fi or Roblox.

### Changed
- Expanded floating panel to 4 clean monochrome tabs: **Basics**, **Rods**, **Vision**, and **Webhook**.

## [0.1.0] - 2026-12-10

### Added
- Brand-new open-source pure-vision Android app (`com.dorian.drift`) with zero memory reading and zero ADB/root dependencies.
- Pure monochrome OLED UI (`MainActivity` + `DriftOverlayService`).
- Floating circular overlay bubble (drag to reposition, tap to expand panel, long-press to quick start/stop).
- Native C++ (`-O3`) 60 FPS vision engine (`libdriftvision.so`) with automatic orientation resize, overlay-masked Shake detection, multi-row auto-locking Reel tracking, and smart hotbar equipped detection.
- Isolated `AccessibilityService` touch engine using unbroken stroke continuation (`continueStroke`).
- **Basics**, **Settings**, and **Webhook** overlay tabs plus monochrome drag-and-drop visual calibrator.
- Discord Webhook integration with instant **Test Webhook**, session Start/Stop alerts, and configurable catch milestone embeds.
