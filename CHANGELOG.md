# Changelog

All notable changes to **Drift** are documented in this file.

## [0.1.0] - 2026-12-10

### Added
- Brand-new open-source pure-vision Android app (`com.dorian.drift`) with zero memory reading and zero ADB/root dependencies.
- Pure monochrome OLED UI (`MainActivity` + `DriftOverlayService`).
- Floating circular overlay bubble (drag to reposition, tap to expand panel, long-press to quick start/stop).
- Native C++ (`-O3`) 60 FPS vision engine (`libdriftvision.so`) with automatic orientation resize, overlay-masked Shake detection, multi-row auto-locking Reel tracking, and smart hotbar equipped detection.
- Isolated `AccessibilityService` touch engine using unbroken stroke continuation (`continueStroke`).
- **Basics**, **Settings**, and **Webhook** overlay tabs plus monochrome drag-and-drop visual calibrator.
- Discord Webhook integration with instant **Test Webhook**, session Start/Stop alerts, and configurable catch milestone embeds.
