# Drift

Open-source, non-root **pure-vision** automation macro for Android with a clean monochrome UI, floating circle overlay, and Discord webhook alerts.

> **Pure Vision Only** — No root, no ADB/Wireless Debugging, and no memory reading required.

## Features (v0.1.0)
- **Minimal Monochrome UI** — Pure OLED dark surfaces (`#060607` / `#0F0F11`) with crisp white controls.
- **Floating Circle Overlay** — Draggable circular bubble:
  - **Tap** to expand the Basics / Settings / Webhook panel
  - **Drag** to move anywhere on screen
  - **Long-press** to start/stop immediately
- **60 FPS Native C++ Vision (`libdriftvision.so`)** — Zero-copy `MediaProjection` frame analysis for auto-hotbar detection, Shake button detection (with overlay exclusion), and multi-row auto-locking Reel bar + fish tracking.
- **Smooth Accessibility Touch Engine** — Uses `GestureDescription.StrokeDescription` stroke continuation for unbroken continuous holds without root or ADB.
- **Settings & Visual Calibrator** — Adjustable Cast Hold, Sensitivity (`Kp`), Damping (`Kd`), Circle Opacity, Skip Shake, Auto-Detect Hotbar, and drag-and-drop on-screen calibration.
- **Discord Webhooks** — Real-time Start/Stop alerts, configurable catch milestone alerts, and 1-tap Test Webhook button.

## Downloads
Download the latest APK directly from the [Releases](../../releases) tab — each release includes the APK and its changelog.

## Building Locally
Requires JDK 17+ and Android SDK (API 35 + NDK + CMake 3.22.1):

```bash
./gradlew assembleDebug
```

Output APK: `app/build/outputs/apk/debug/app-debug.apk`

## License
MIT License — see [LICENSE](LICENSE).
