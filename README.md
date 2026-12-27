<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" alt="Pooline App Icon" width="120" height="120" />
</p>

<h1 align="center">Pooline</h1>

<p align="center">
  <strong>Minimal Passive Pocket-Lines &amp; Bank-Shot Overlay for Android 8 Ball Pool</strong>
</p>

<p align="center">
  <img alt="Platform" src="https://img.shields.io/badge/Platform-Android%2015%2B%20(API%2035%E2%80%9337)-10B981?style=flat-square" />
  <img alt="Language" src="https://img.shields.io/badge/Language-Kotlin-38BDF8?style=flat-square" />
  <img alt="Shizuku" src="https://img.shields.io/badge/Ball%20Scan-1--Shot%20Shizuku-34D399?style=flat-square" />
  <img alt="Privacy" src="https://img.shields.io/badge/Network-Offline%20Only-64748B?style=flat-square" />
</p>

---

## Overview

**Pooline** is a lightweight, passive, touch-passthrough Android aiming overlay built for **8 Ball Pool** training and shot visualization. It renders calibrated cushion boundaries, direct pocket lines, 1-rail bank-shot projections, and obstruction redline warnings directly on top of the table without interfering with normal game touches.

Key design principles:
- **Zero continuous screen capture** — `MediaProjection` is never used (no screen-casting icon or consent dialog).
- **On-demand 1-shot Shizuku scanning** — only when you tap the target button (`🎯`), Pooline briefly hides the overlay, captures a single raw framebuffer snapshot via a Shizuku `UserService`, detects every ball on the table, and discards the pixel buffer immediately after selection.
- **Fully offline** — no network permission, no telemetry, and no external backend.
- **Persistent ergonomics** — table cushion calibration, overlay preferences, and floating dock button positions (`☰`, `🎯`, `👁`) are saved locally and restored on next launch.

---

## Features

- **6-Pocket Direct Guidelines**: Projects clean lines from the selected ball directly into all 6 calibrated pocket entry mouths with optional animated light pulses.
- **1-Rail Bank Shot Projection**: Mirrors pocket entry targets across the opposite inset cushion planes (accounting for 1 ball radius offset) to draw accurate bank-shot rails.
- **Redline Obstruction & Jaw Warnings**: Highlights shots blocked by another scanned ball or approaching a side/corner pocket jaw at an unmakeable shallow angle.
- **1-Shot Shizuku Ball Scanner & Magnet Snapper**:
  - Scans the calibrated table once via `/system/bin/screencap` over Shizuku `SharedMemory` IPC.
  - Highlights every detected ball (distinguishing the cue ball) and snaps dead-center onto whichever ball you tap, with a `0.45×` hold-and-slide micro-nudge mode for pixel-level manual adjustments.
- **Interactive Table Calibration**: Unlock the table to drag the whole boundary or fine-tune any of the 8 grips (4 corners + 4 edge midpoints) to match your screen's cushion noses.
- **Customizable Floating Dock & Drawer**:
  - Three draggable circular dock buttons: **Menu (`☰`)**, **Tap/Scan Ball (`🎯`)**, and **Hide/Show (`👁`)**.
  - 7 high-contrast color themes (*Classic White*, *Neon Green*, *Cyber Cyan*, *Hot Pink*, *Solar Amber*, *Crimson*, *Violet*), plus line thickness and opacity sliders.
- **Game Auto-Hide**: Optionally uses Android Usage Access (`PACKAGE_USAGE_STATS`) to automatically hide the overlay whenever 8 Ball Pool is not in the foreground.

---

## How to Use

### 1. Grant Permissions
Open **Pooline** and configure permissions on the main dashboard:

| Permission | Requirement | Purpose |
| --- | --- | --- |
| **Display over apps** (`SYSTEM_ALERT_WINDOW`) | **Required** | Draws the touch-passthrough overlay and floating dock buttons above the game. |
| **Shizuku** (`moe.shizuku.privileged.api`) | **Recommended** | Enables 1-shot table ball scanning & magnetic ball-center snapping without `MediaProjection`. |
| **Game Auto-Hide** (`PACKAGE_USAGE_STATS`) | **Recommended** | Automatically hides the overlay when you leave 8 Ball Pool. |
| **Notifications** (`POST_NOTIFICATIONS`) | **Optional** | Displays the foreground service status notification with a quick Stop action. |

> **Shizuku Setup (optional for auto-scan):** Install and start [Shizuku](https://shizuku.rikka.app/) via Wireless Debugging (ADB) or root, then tap **Grant** next to *Shizuku (1-Shot Ball Scan)* in Pooline. Without Shizuku, Pooline still works in manual tap + micro-nudge mode.

### 2. Launch & Calibrate
1. Configure your startup switches in the **Overlay Options** card (1-Shot Shizuku scan, animated light pulses, or reset cushion alignment).
2. Tap **Launch Pooline Overlay** — Pooline starts its foreground service and automatically opens 8 Ball Pool if installed.
3. On your first game, open **`☰` → Unlock Table**, align the green table rectangle with the inner blue cushion noses using the 8 white grips, then tap **`🔒 Lock Table`** and **Save**.

### 3. Aim During Play
- **Tap `🎯`**: Runs a single Shizuku snapshot scan, highlights all balls on the table, and lets you tap any ball to lock the pocket lines dead-center onto it. Hold and slide for `0.45×` fine micro-nudging.
- **Drag the ball ring**: Fine-adjust the active marker handle directly at any time.
- **Tap `👁`**: Quickly hide or restore the overlay lines between turns.
- **Tap `☰`**: Toggle pocket lines, redline warnings, bank-shot lines, Shizuku scanning, HUD pill, animations, line thickness, opacity, and theme colors.
- **Drag `☰`, `🎯`, or `👁`**: Reposition each floating dock button anywhere on screen; positions persist across sessions.

---

## Build & Compile Yourself

### Prerequisites
- **Android Studio** (or Android SDK Command-Line Tools) with **Android SDK Platform 37** (`compileSdk = 37`, `minSdk = 35`, `targetSdk = 37`)
- **JDK 25** (configured via Gradle Daemon JVM toolchain in `gradle/gradle-daemon-jvm.properties`; Android Studio's bundled JetBrains Runtime works out of the box)
- **Gradle 9.6.0** (included via `./gradlew` wrapper)

### Clone & Build

```bash
git clone https://github.com/Jhay-EL/Pooline.git
cd Pooline
```

Set `sdk.dir` in `local.properties` (auto-generated when opened in Android Studio):

```properties
sdk.dir=/path/to/your/Android/sdk
```

#### Build Debug APK
```bash
./gradlew assembleDebug
```
Output APK: `app/build/outputs/apk/debug/app-debug.apk`

#### Build Release APK (R8 Optimized)
```bash
./gradlew assembleRelease
```
> Keep rules for Shizuku AIDL and `UserService` classes are configured in `app/src/main/keepRules/rules.keep`.

#### Run JVM Unit Tests
```bash
./gradlew testDebugUnitTest
```

#### Install Directly to a Connected Device
```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

---

## Project Structure

```text
Pooline/
├── build.gradle.kts                          # Top-level Gradle plugin configuration
├── settings.gradle.kts                       # Repositories and module declarations
├── gradle.properties                         # JVM, parallel build, and config-cache flags
├── gradle/
│   ├── libs.versions.toml                    # Version catalog (AGP, AndroidX, Material, Shizuku)
│   ├── gradle-daemon-jvm.properties          # Gradle daemon JDK toolchain configuration
│   └── wrapper/                              # Gradle 9.6.0 wrapper
└── app/
    ├── build.gradle.kts                      # App module config (API 35–37, ViewBinding, AIDL, R8)
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml           # Permissions, MainActivity, PoolOverlayService, ShizukuProvider
        │   ├── aidl/com/example/pooline/shizuku/
        │   │   └── IShizukuScreenCap.aidl    # IPC interface for 1-shot Shizuku capture
        │   ├── keepRules/
        │   │   └── rules.keep                # R8 keep rules for Shizuku service/bindings
        │   ├── java/com/example/pooline/
        │   │   ├── MainActivity.kt           # Dashboard UI, permission checks, game launcher
        │   │   ├── core/
        │   │   │   ├── PoolAimGeometry.kt    # Pure 2D billiards geometry, banks, ghost ball & redline checks
        │   │   │   ├── BallMagnetSnapper.kt  # Full-table Sobel radial-vote scanner & local magnet snapper
        │   │   │   ├── RawScreencapParser.kt # Single-pass raw `/system/bin/screencap` parser & downscaler
        │   │   │   ├── PoolAimConfig.kt      # Atomic JSON config serializer/loader with validation
        │   │   │   ├── PoolAimThemes.kt      # 7 high-contrast overlay color palettes
        │   │   │   └── ButtonPositionStore.kt# SharedPreferences persistence for floating dock buttons
        │   │   ├── shizuku/
        │   │   │   ├── ShizukuScreenCapService.kt # Privileged UserService executing 1-shot screencap -> SharedMemory
        │   │   │   └── ShizukuSnapshotClient.kt   # Async binder client with timeout and SharedMemory unpacking
        │   │   ├── overlay/
        │   │   │   ├── PoolAimOverlayView.kt      # Touch-passthrough Canvas renderer for lines, banks, HUD, toasts
        │   │   │   ├── BallPickOverlayView.kt     # Interactive scanned-ball selector & 0.45x micro-nudge view
        │   │   │   ├── TableEditOverlayView.kt    # 8-grip table calibration overlay
        │   │   │   ├── PoolAimPanelView.kt        # Glassmorphic settings drawer
        │   │   │   ├── BallHandleView.kt          # Compact draggable marker window
        │   │   │   └── FloatingMenuButtonView.kt  # Draggable circular dock button (☰ / 🎯 / 👁)
        │   │   └── service/
        │   │       └── PoolOverlayService.kt      # Foreground service coordinating windows, scan lifecycle & auto-hide
        │   └── res/                               # Layouts, Material dark themes, adaptive launcher icons
        └── test/java/com/example/pooline/core/
            ├── PoolAimGeometryTest.kt        # Geometry, bank reflection, obstruction & jaw-angle unit tests
            ├── BallMagnetSnapperTest.kt      # Synthetic table ball detection & magnet snap unit tests
            ├── RawScreencapParserTest.kt     # 12/16-byte screencap header & pixel-format parser tests
            ├── PoolAimConfigTest.kt          # Atomic save/load and malformed-input sanitization tests
            └── ButtonPositionStoreTest.kt    # Dock button bounds clamping and defaults tests
```

---

## Core Logic & Architecture

Pooline separates pure deterministic math and vision algorithms (`core/`) from Android `WindowManager` views (`overlay/`), privileged IPC (`shizuku/`), and lifecycle orchestration (`service/`). This allows the core math, parser, config, and vision modules to run directly in fast JVM unit tests with zero Android framework stubs.

### 1. 2D Billiards Geometry & Obstruction Engine (`PoolAimGeometry.kt`)
- **Inset Cushion Physics**: Reflections are computed against `tableRect.inset(ballRadius)` so the ball center bounces exactly one ball radius inside the physical cushion plane.
- **Direct & 1-Rail Bank Routing**:
  - Direct lines connect the selected ball to each pocket's calibrated entry mouth.
  - 1-rail bank lines mirror each pocket entry across its opposite cushion rail (`2 * rail - coord`) and intersect the ray with the inset rail plane.
- **Redline Obstruction & Rail-Jaw Checks**:
  - Every direct segment and both legs of every bank shot are checked against all other scanned balls using a `1.95 × ballRadius` center-to-segment clearance corridor (`findFirstBlockingBall`).
  - Side-pocket approaches shallower than `28°` from the rail and rail-frozen corner shots crossing an intermediate side-pocket jaw are flagged as `ShotBlockReason.HITS_RAIL` (`findRailBlockPoint`).
- **Ghost Ball & Deflection**: Computes the exact contact ghost-ball position (`obj - 2 * ballRadius * unit(obj, target)`), cut angle, difficulty tier, 90° post-impact tangent deflection line, and scratch risk.

### 2. 1-Shot Shizuku Capture Pipeline (`ShizukuSnapshotClient.kt` → `ShizukuScreenCapService.kt` → `RawScreencapParser.kt`)
1. When the user taps `🎯`, `PoolOverlayService` temporarily hides overlay windows (~45 ms) so Pooline's own lines never pollute the frame.
2. `ShizukuSnapshotClient` invokes `IShizukuScreenCap.captureOnce(maxEdge)` over Binder.
3. `ShizukuScreenCapService` (running as a non-daemon Shizuku `UserService`) executes `/system/bin/screencap` (raw framebuffer, avoiding slow PNG encoding; falls back to `screencap -p` if needed).
4. `RawScreencapParser` parses 16-byte (Android 10+) and 12-byte legacy headers (`RGBA_8888`, `RGBX_8888`, `RGB_888`, `RGB_565`, `BGRA_8888`) and box-filter downscales directly into an `ArgbFrame` in a single pass.
5. Pixels are returned zero-copy via read-only Android `SharedMemory` (`ashmem`), scanned on a background executor, and closed immediately after ball selection.

### 3. Table Ball Scanner & Local Magnet (`BallMagnetSnapper.kt`)
- **Felt Color Modeling**: Samples pixels across the calibrated table interior to estimate the dominant table felt RGB/hue model.
- **Max-Contrast RGB Sobel + Circular Radial Voting**: Computes per-channel RGB Sobel gradients and casts fixed-radius votes along the gradient normal to locate spherical ball edges independent of ball color (including dark 8-balls and bright cue balls).
- **Candidate Filtering & Sub-Pixel Refinement**: Applies 3×3 local-maxima detection, excludes the 6 pocket mouths (`1.35 × ballRadius`), verifies non-felt solid interior pixels, deduplicates via non-maximum suppression (`1.70 × ballRadius`), and refines each peak to sub-pixel precision.
- **Cue Ball Classification & Local Snap**: Identifies the white cue ball by low-saturation/high-brightness interior stats, and runs a fast local `±2.5 × ballRadius` magnet refinement on tap (`snapToBallCenter`).

### 4. Touch-Passthrough Window Architecture (`PoolOverlayService.kt`)
- The full-screen `PoolAimOverlayView` uses `FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE | FLAG_LAYOUT_NO_LIMITS` so gameplay gestures always reach 8 Ball Pool unobstructed.
- Interactive elements (`BallHandleView`, `FloatingMenuButtonView`, `PoolAimPanelView`, `TableEditOverlayView`, `BallPickOverlayView`) are mounted as compact or modal `TYPE_APPLICATION_OVERLAY` windows only when needed.
- A lightweight watchdog checks `UsageStatsManager` to toggle overlay visibility automatically when switching away from or returning to 8 Ball Pool.

---

## Disclaimer

Pooline is an open-source, passive visual training aid created for educational and practice purposes. It does not inject code into any game, modify game memory, or automate input. Use responsibly and in accordance with the terms of service of any game you play.
