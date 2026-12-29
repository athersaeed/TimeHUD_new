<div align="center">
  <img src="store-assets/timehud-feature-graphic-1024x500.png" alt="TimeHUD — See your time. Refocus on what matters." width="100%" />

  # TimeHUD

  **A local-only Android focus utility pairing an always-on-top screen-time HUD and goal check-ins with optional Accessibility-powered app limits and focus modes.**

  [![Android](https://img.shields.io/badge/Android-API%2024--36-3DDC84?logo=android&logoColor=white)](app/build.gradle.kts)
  [![Kotlin](https://img.shields.io/badge/Kotlin-2.2.10-7F52FF?logo=kotlin&logoColor=white)](gradle/libs.versions.toml)
  [![Jetpack Compose](https://img.shields.io/badge/UI-Jetpack%20Compose%20%2B%20WindowManager-4285F4?logo=jetpackcompose&logoColor=white)](app/build.gradle.kts)
  [![Privacy](https://img.shields.io/badge/Privacy-100%25%20Local--Only-0EA5E9)](https://timehud.athers.org/privacy)

  [Features](#-for-users) · [Permissions](#-permissions--privacy) · [Architecture & Engineering](#-for-recruiters--engineers) · [Build & Test](#-build--verify)

</div>

---

## Overview

Most screen-time tools bury your usage inside a settings menu. **TimeHUD** keeps your daily interactive screen time visible in a movable floating bubble and replaces it at configurable intervals with a full-screen goal check-in—without forcing you to switch apps. When stronger guardrails are needed, an optional on-device Accessibility service enforces daily app limits, in-app feed/section blockers, and scheduled focus modes.

Everything runs **100% locally on your device**—no backend, no accounts, no analytics, and no ads.

---

## 📱 For Users

### Core Features

- **Floating Screen-Time Bubble & Goal Check-Ins**
  - Tracks daily interactive screen time from a **3:00 AM daily boundary** via a draggable always-on-top bubble.
  - Opens a full-screen check-in on tap or automatically at configurable **1–60 minute** usage intervals (default: 5 minutes).
  - Manage separate **Short-Term** and **Long-Term** goal lists, mark goals done for the day (with undo), export/import goals as JSON, and optionally display today's **read-only Calendar agenda**.
  - Automatically suppresses periodic check-ins while driving or navigation apps (Google Maps, Waze, Android Auto, OsmAnd, etc.) are active.
  - Survives restarts and app updates without repeating already-shown check-in buckets.

- **Usage Restrictions (Focus Modes)**
  - **Restricted Mode**: Blocks unchosen launchable apps using a customizable allow-list.
  - **Brick Mode**: Stricter allow-list capped at **8 user-chosen apps** and locked while active.
  - **Sleep Mode**: Bedtime allow-list capped at **5 user-chosen apps**; takes highest priority when sessions overlap.
  - Run any mode manually, with a **1-minute to 7-day countdown timer**, or on recurring **weekly/overnight schedules**—or switch modes directly from any check-in overlay.
  - Essential apps (Phone, Messages, Clock, Settings, installed Home launchers, etc.) stay reachable automatically.

- **App Limits & Targeted In-App Section Blocking**
  - Set daily focused-use limits per launchable app, or block distracting feeds without locking yourself out of the whole app:
    - **YouTube**: Shorts, Search, Picture-in-Picture, Comments
    - **Instagram**: Stories, Reels, Explore *(with an exemption for Messages inbox & chats; optional browser blocking)*
    - **Facebook**: Home feed, Stories, Reels, Marketplace *(optional browser blocking)*
    - **Snapchat**: Spotlight, Discover posts, Stories
    - **X (Twitter)**: Explore, Video feed
  - Includes shared **3–30 minute grace periods** with an end-early countdown, a configurable **30m–12h cooldown**, and **3-minute emergency grace**.

- **App Usage Breakdown**
  - Ranked per-app usage view with app icons across **Today**, **Yesterday** (3:00 AM boundary), and **Past 7 days**, with clear separation between overlapping multi-window foreground totals and focused app-limit accounting.

<p align="center">
  <img src="TimeHUD-usage-preview.png" alt="TimeHUD App Usage Screen" width="280" />
</p>

---

## 🔒 Permissions & Privacy

TimeHUD does **not** transmit usage history, goal lists, calendar titles, or screen contents off your device. Read the full policy at [timehud.athers.org/privacy](https://timehud.athers.org/privacy).

| Permission / Capability | Required? | Purpose |
| :--- | :---: | :--- |
| **Display over other apps** (`SYSTEM_ALERT_WINDOW`) | Required for HUD | Renders the floating screen-time bubble and full-screen goal check-ins. |
| **Usage Access** (`PACKAGE_USAGE_STATS`) | Required for HUD | Computes daily interactive screen time and per-app usage summaries. |
| **Notifications** (`POST_NOTIFICATIONS`) | Required on Android 13+ | Displays the persistent foreground-service notification with a quick **Stop HUD** action. |
| **Accessibility Service** (`TimeHUD App Control`) | Optional | Enforces Focus Modes, daily app limits, and supported in-app section rules. Never logs or stores message bodies, captions, usernames, or drafts. |
| **Calendar Read Access** (`READ_CALENDAR`) | Optional | Queries today's events locally for the read-only check-in agenda. |
| **Boot / Update Restart** (`RECEIVE_BOOT_COMPLETED`) | Optional | Restores the HUD after reboot or app update only if it was active before shutdown. |

---

## 🛠 For Recruiters & Engineers

TimeHUD is a production-shipped native Android app (`com.boringutils.timehud`, `v1.8` / `versionCode 11`) built without third-party architectural bloat. It tackles non-trivial Android system programming challenges—multi-window overlay geometry, OEM display-transform compensation, accessibility tree state machines, and resilient foreground-service accounting—while keeping pure domain logic decoupled and unit-tested.

### Key Engineering Highlights

1. **Hybrid Jetpack Compose + Platform `WindowManager` Overlay Architecture**
   - Combines a single-activity Compose Material 3 control UI (`MainActivity`, `ui/*`) with a `specialUse` foreground service (`OverlayService`) and `TimeHudAccessibilityService`.
   - Manages XML-based `TYPE_APPLICATION_OVERLAY` and `TYPE_ACCESSIBILITY_OVERLAY` windows with strict single-attachment guarantees, safe teardown on permission revocation or `WindowManager` failure, and off-main-thread I/O (`Dispatchers.IO`) for usage-history and Calendar queries.

2. **Multi-Window Region Subtraction & OEM One-Handed Mode Compensation**
   - `BlockingOccluderPolicy` subtracts higher-layer system panels, dialogs, and pop-up windows from target bounds so blocking shields never cover or freeze floating pop-up apps.
   - `WindowDisplayTransform` and `OneHandedTouchOffsetPolicy` detect and invert Samsung One-Handed Mode (`com.sec.android.easyonehand`) viewport scaling/offsets and `InputDispatcher` coordinate mismatches on Android 17 / One UI 9 (`SM-S721W`), verified with pixel-level live hardware instrumentation.

3. **Privacy-Safe Accessibility Classification & Window Memory**
   - Pure Kotlin classifiers (`AppBlockModels`, `BrowserInstagramInspector`, `BrowserFacebookInspector`) identify supported app surfaces solely from package names, window bounds, fixed navigation labels, view IDs, and browser address bars—never inspecting or persisting post text, usernames, or message contents.
   - Stateful guards (`FacebookHomeMemory`, `AppWindowMemory`) handle scrolled feeds where navigation bars collapse while failing open on unrecognized surfaces.

4. **Streaming Screen-Time & Focused-Use Accounting**
   - `ScreenTimeCalculator` aggregates `UsageEvents` into interactive-screen totals anchored to a 3:00 AM daily boundary, handling duplicate screen-on/off events and intervals crossing midnight.
   - `CheckInBucketStore` persists observed usage buckets per period and interval so restarts, reboots, and updates never trigger duplicate check-in overlays.
   - `AppUsageRepository` separates overlapping multi-window foreground totals from single-window focused usage used by app-limit enforcement.

5. **Intentional Minimalism & Testability**
   - Zero third-party networking, DI, database, or analytics dependencies—only AndroidX Core/Lifecycle/Activity, Jetpack Compose Material 3, `org.json`, and JUnit/Espresso.
   - Pure policies, state machines, and JSON backup/restore logic are isolated from Android framework classes for fast JVM unit testing (`app/src/test`) alongside instrumentation and device UI tests (`app/src/androidTest`).

### Tech Stack

| Layer | Technology |
| :--- | :--- |
| **Language** | Kotlin `2.2.10` (Java 11 target) |
| **UI** | Jetpack Compose (Material 3) + Android XML / `WindowManager` Overlays |
| **Android SDK** | `minSdk 24` (Android 7.0) · `targetSdk 36` · `compileSdk 36.1` |
| **Build & Shrinking** | Gradle `9.3.1` · AGP `9.1.0` · R8 minification & resource shrinking |
| **Platform APIs** | `UsageStatsManager`, `AccessibilityService`, `WindowManager`, `CalendarContract`, `ForegroundService` (`specialUse`), `BroadcastReceiver` |
| **Persistence** | `SharedPreferences` + versioned JSON goal export/import (`GoalBackup`) |
| **Testing** | JUnit 4 (JVM unit & policy tests) · AndroidX Test / Espresso / Compose UI Test |

### Repository Structure

```text
app/src/main/java/com/boringutils/timehud/
├── MainActivity.kt                  # Single Compose control activity & special-access flows
├── OverlayService.kt                # specialUse foreground service, polling & HUD lifecycle
├── ActiveOverlayContentController.kt# Shared goal check-in, agenda, completion & mode-picker UI
├── BootReceiver.kt                  # Conditional restart on BOOT_COMPLETED / MY_PACKAGE_REPLACED
├── ScreenTimeCalculator.kt          # Streaming UsageEvents interactive-time aggregator (3 AM boundary)
├── DrivingAppSuppression.kt         # Navigation/driving-app detection & check-in bucket policy
├── CalendarAgenda.kt                # Read-only CalendarContract queries & legacy section cleanup
├── GoalSettings.kt / GoalBackup.kt  # Goal parsing, reconciliation & JSON backup/restore
├── CheckInSettings.kt / CheckInBucketStore.kt
├── blocking/
│   ├── TimeHudAccessibilityService.kt # Window observation, focused-use timer & overlay rendering
│   ├── AppBlockModels.kt              # Pure classifiers, region geometry, One-Handed transforms
│   ├── BrickMode.kt                   # Restricted, Brick (8-app cap) & Sleep (5-app cap) modes
│   ├── AppLimitGrace.kt               # Shared grace periods, cooldowns & 3 AM reset
│   └── Browser*Inspector.kt           # Supported browser Instagram/Facebook section detection
└── ui/
    ├── navigation/                    # Modal navigation drawer scaffold
    ├── usage/                         # Today / Yesterday / 7-day app usage repository & screen
    ├── brick/                         # Usage restrictions, timers & weekly schedule editor
    ├── blocking/                      # App limits, per-section rules & cooldown configuration
    └── backup/                        # Goal JSON export/import UI
```

---

## 🧪 Build & Verify

Requires **JDK 21** (configured via Gradle toolchain) and an Android SDK with API 36.

```bash
# Run JVM unit tests
./gradlew testDebugUnitTest

# Run Android Lint
./gradlew lintDebug

# Build debug app & instrumentation test APKs
./gradlew assembleDebug assembleDebugAndroidTest

# Run instrumented tests on a connected device or emulator
./gradlew connectedDebugAndroidTest

# Build unsigned release APK / AAB (with R8 minification & resource shrinking)
./gradlew assembleRelease bundleRelease
```

### Further Reading

- [PROJECT_CONTEXT.md](PROJECT_CONTEXT.md) — Detailed technical handoff, persistence schemas, and device verification logs.
- [AGENTS.md](AGENTS.md) — Repository engineering invariants and contribution guidelines.
- [release-notes.txt](release-notes.txt) — Current release changelog.
- [privacy-policy-site/](privacy-policy-site) — Hosted privacy policy source.
