# TimeHUD Project Context

Audit date: 2026-07-11

Last implementation update: 2026-09-17

This document is a source-based technical handoff for the checked-in Android project. It describes the current repository, not a proposed architecture. Generated content under `app/build/`, `.gradle/`, `.gradle-work/`, and `.kotlin/` was ignored except for verification reports and build artifacts produced during this audit.

## Sleep Mode (2026-10-24)

Usage restrictions also includes Sleep Mode with a separate persisted allow-list capped at five user-chosen apps. Protected essential apps remain available and do not count toward the cap. Sleep Mode supports the same manual switch, countdown timer, and weekly/overnight schedules. Overlap priority is Sleep Mode, then Brick Mode, then Restricted Mode. Existing lists and schedules remain unchanged; Sleep Mode starts with an empty chosen-app list. Sleep Mode allows editing its list while active, subject to the five-app cap; Brick Mode retains its existing active-session list lock.

## Overlay mode picker (2026-10-24)

The shared goal check-in and app-blocking overlay replace the Usage restrictions shortcut with a horizontally scrollable Restricted/Brick/Sleep Mode row and a Settings shortcut. Close stays outside the scroller. Tapping a mode opens an in-overlay confirmation showing the installed chosen-app count, with protected essentials explained separately. Cancel changes nothing. Turn on starts the selected manual mode using its saved list, replacing the existing manual session/timer; schedules and separate app limits continue to apply. Without Accessibility App Control, confirmation opens Usage restrictions to enable it instead of activating an unenforced mode. Active mode styling follows effective manual/scheduled state, and the popup scrolls at larger font sizes.

## 1. App overview

### Identity and purpose

- The Gradle project name, custom launcher icon, launcher label, and on-screen title are all branded **TimeHUD** (`settings.gradle.kts:25`, `app/src/main/res/drawable/ic_launcher_foreground.xml`, `app/src/main/res/values/strings.xml:2`, `app/src/main/java/com/boringutils/timehud/MainActivity.kt`).
- TimeHUD is a native Android focus/accountability utility. It measures how long the device screen has been interactive since a 3:00 AM daily boundary, displays the total in a movable always-on-top bubble, and periodically replaces it with a full-screen goal check-in (`OverlayService.kt`).
- The likely target user is someone who wants persistent awareness of screen time and repeated reminders of daily and longer-term goals. This is a reasonable inference from the default goals and UI copy, not an explicitly documented market definition (`GoalSettings.kt:28-34`, `overlay_active.xml:88-103`).
- The main problem it addresses is that ordinary screen-time information is easy to ignore. TimeHUD keeps the total available in a movable bubble over other apps and interrupts at a configurable 1–60 minute usage interval with goals and an optional calendar agenda. The default interval is five minutes.

### Primary user journey

1. Launch the single `MainActivity` from the app icon. The **Goals** destination opens first, with a hamburger drawer for **Goals**, **App usage**, **Usage restrictions**, **App limits**, and **Permissions**.
2. Open **Permissions** from the bottom of the drawer and grant special overlay access and usage access. The **Start HUD** button remains disabled until both are detected (`MainActivity.kt`). Calendar access is optional and is requested on this page.
3. On **Goals**, optionally edit short-term and long-term goals. The **Goal Backup** panel can export the current editor contents to JSON or restore a validated JSON backup after confirmation. The system document picker supplies one-time file access; no storage permission is requested (`MainActivity.kt`, `ui/backup/GoalBackupPanel.kt`).
4. Optionally grant calendar access to show today's visible events in a separate, live, read-only agenda on the Goals page and active check-in (`MainActivity.kt`, `CalendarAgenda.kt`, `ActiveOverlayContentController.kt`).
5. Save goals or press **Start HUD**, which saves the current fields and starts `OverlayService` as a foreground service (`MainActivity.kt`).
6. A circular timer bubble appears over other apps and updates every 10 seconds. It can be dragged anywhere within the screen; the last position is restored when the bubble returns (`OverlayService.kt`, `BubblePositioning.kt`, `overlay_passive.xml`).
7. Once per newly observed total-screen-time bucket at the persisted 1–60 minute interval, a touchable full-screen overlay appears. The Goals page provides a discrete slider and defaults existing users to five minutes. The overlay shows the time, up to five live calendar events, and up to eight short- or long-term goal lines. The last observed bucket is persisted per 3:00 AM usage period and interval in `CheckInBucketStore` (`timehud_check_in_bucket`), so restarting the service, rebooting, or updating the app resumes it instead of repeating a check-in; a bucket crossed while the service was stopped still opens one check-in. With no record for the current period (for example the first Start of the day), `lastTriggeredBucket` begins at `-1`, so starting after at least one configured interval of accumulated screen time can trigger this overlay immediately. If the interval changed while the service was stopped, the current bucket becomes the baseline. Changing the interval while the service runs re-baselines the current bucket rather than opening a check-in immediately.
8. Tapping the bubble opens the same full-screen check-in on demand and enables its close button immediately. Automatically triggered periodic check-ins keep the five-second close delay. Every shared check-in—including app-control blockers—offers an immediately available **Usage restrictions** shortcut that dismisses the overlay and opens the Usage restrictions destination without duplicating the activity. In the check-in, the user can switch between short- and long-term goals, tap a goal, mark it done for today, remove it, or cancel. Completion shows a brief animation (`OverlayService.kt`, `ActiveOverlayContentController.kt`, `overlay_active.xml`).
9. The persistent notification opens `MainActivity`. **Stop HUD** stops the service and clears the restart preference (`OverlayService.kt:100-125`, `MainActivity.kt:130-132`).
10. If the HUD was marked active, boot or package replacement attempts to restart it when overlay and usage permissions are still present (`BootReceiver.kt:17-35`).
11. Open **App usage** for total interactive screen time and one ranked per-app list with installed app icons and proportional bars. Today and Yesterday use Android detailed events with the 3:00 AM boundary. Past 7 days uses retained Android daily foreground and interactive-screen summaries for today and the previous six calendar days; Android may expand queries to reporting intervals. On Android 7–8, the weekly app list remains available but the interactive-screen summary is omitted because its platform API requires Android 9. Screen-off and shutdown events close detailed app intervals. Period selection uses a standard button/dropdown; the experimental FlowRow overload was removed after emulator navigation tests reproduced a NoSuchMethodError from the packaged Compose layout binary. A refresh timestamp and counting explanation distinguish overlapping foreground totals from focused app-limit enforcement. History is read locally through `UsageStatsManager`, refreshed on resume or request, and is not persisted or uploaded (`ui/usage/`).
12. Open **Usage restrictions** to configure either Restricted Mode or Brick Mode. Restricted Mode preserves the former Brick Mode behavior with an unrestricted-size allow-list. Brick Mode has a separate allow-list capped at eight user-chosen apps and locks that list while Brick Mode is active. Clock, Digital Detox, Digital Wellbeing, Google Play Store, Google Wallet, Lock My Phone, Messages, Niagara Launcher, Outlook, Phone, Settings, TimeHUD, and detected Home launchers are protected automatically when installed and do not count toward the cap. Either level can stay on until manually disabled, run for a one-minute-to-seven-day countdown, or be selected by recurring weekly schedules with local start times and durations up to 24 hours. Existing settings and legacy schedules migrate to Restricted Mode; overlapping sessions apply Brick Mode. Usage restrictions only cover visible unchosen launcher apps; they do not stop background services or system processes (`ui/brick/`, `blocking/BrickMode.kt`).
13. Open **App limits** to search by app name or package, configure the shared normal grace-period cooldown (30m to 12h in 15-minute increments, default 30m; applies to future grace periods), and configure daily focused-use limits for launchable apps. Configured and recently used apps sort first. When a daily limit or configured section is blocked, the shared blocker offers a 3, 5, 10, 15, 20, 25, or 30 minute grace period across every app-limit rule. A small countdown remains visible and can end grace early. Normal grace then cools down for the configured cooldown duration (default 30 minutes). A shared three-minute emergency grace is also available whenever normal grace is ready (deferring normal grace for 30 minutes instead of the full configured cooldown) and during cooldown, and for cooldowns longer than 30 minutes another three-minute emergency grace becomes available every 30 minutes after the previous emergency grace ends. After any emergency grace ends (naturally or early), normal grace waits at least 30 minutes (or until the rest of an already-longer cooldown finishes, whichever is later). This persisted state resets at the next 3:00 AM usage boundary and never bypasses Restricted Mode or Brick Mode. Supported per-section controls are YouTube Shorts/search/PiP/comments; Instagram Stories/Reels/Explore; Facebook Home feed/Stories/Reels/Marketplace; Snapchat Spotlight/Discover/Stories; and X Explore/video feed. Instagram can exempt both the Messages inbox and open chats so recipients remain accessible. Enabling the optional TimeHUD accessibility service applies those rules independently of whether the HUD foreground service is running. Blocked content shows the same timer, agenda, and goals check-in used by the HUD; its Close button is immediately available and sends the user to Android Home (`ActiveOverlayContentController.kt`, `ui/blocking/`, `blocking/`).
14. The accessibility service observes all interactive windows, applies the strongest active usage restriction before individual app-limit rules, classifies supported navigation state locally, and draws touch-blocking accessibility-overlay pieces over only the exposed portion of a blocked window. Higher-layer Samsung Pop-up View, split-screen, keyboard, and system-window rectangles are subtracted so they remain usable. While the screen is interactive and unlocked, opening a focused system panel retains the last app-window section state, including temporarily missing app windows. Screen-off or a locked keyguard instead clears app-control shields, grace countdown views, focused usage, and remembered window state. A service-owned receiver observes SCREEN_OFF, SCREEN_ON, and USER_PRESENT; unlock re-evaluates current windows before blocking again. Completely empty snapshots also retain that state while the screen is interactive and unlocked; unreadable section trees reuse the same window and package state. Returning to readable app content resumes classification, while Home or another app removes absent-window state. Rules, grace, and restriction deadlines are still evaluated against current settings.

### Features confirmed in the current source

- Persistent draggable screen-time bubble with tap-to-open check-in behavior and saved position.
- Foreground service and ongoing notification.
- Screen-interactive-time calculation with a 3:00 AM boundary.
- Configurable 1–60 minute bucket full-screen check-ins.
- Direct Usage restrictions shortcut from bubble-opened, automatic periodic, and app-control check-ins.
- Editable short-term and long-term goal lists.
- Hamburger navigation with Goals as the default page, App usage, Usage restrictions, and App limits as secondary pages, and Permissions anchored at the bottom of the drawer.
- Per-app foreground-time chart and descending list using the 3:00 AM daily boundary.
- Searchable, configurable daily focused-use and supported-section app limits, with shared persisted normal/emergency grace periods and a live end-early countdown.
- Searchable Restricted Mode and Brick Mode allow-lists with an eight-app cap for Brick Mode, an off-by-default manual switch, persisted automatic-stop timer/live countdown, per-mode recurring weekly schedules, legacy-to-Restricted migration, and protected essential/Home/Settings apps.
- Optional section blocking for YouTube, Instagram, Facebook, Snapchat, and X, with an inbox and open-chat exemption for Instagram.
- Multi-window-aware accessibility shields that preserve higher-layer pop-up regions.
- Manual goal-only JSON export and replacement import through Android's Storage Access Framework, including confirmation and validation.
- Daily completion state, undo by tapping a completed row, permanent goal removal, and completion animation.
- Optional live, read-only display of today's visible device-calendar events, kept separate from checkable goal text.
- Start/stop state reflected in the setup UI while the process is alive.
- Conditional restart after boot or app replacement.

### Incomplete, absent, or only implied functionality

- There is no custom backend, cloud sync, account system, or network client. The application ID is `com.boringutils.timehud`, and the manifest does not request `INTERNET`.
- There are no explicit planned-feature documents, roadmap, or application TODOs. The only TODO found is template text in `data_extraction_rules.xml:8`; it is not evidence of a planned user feature.
- Notification permission is declared but never requested at runtime.
- A production signing setup, complete store metadata, release automation, privacy documentation, analytics, and crash reporting are absent. A Play-ready 512x512 icon source is checked in under `store-assets/`.

## 2. Current technology stack

| Area | Confirmed implementation |
|---|---|
| Language | Kotlin. Resolved Kotlin standard library `2.2.10`; the Compose compiler plugin alias is also `2.2.10` (`gradle/libs.versions.toml:9`, resolved Gradle dependency report). |
| UI | Mixed: Jetpack Compose for `MainActivity`; XML layouts plus platform `View` widgets and `WindowManager` for overlays. |
| Material | Compose Material 3. Declared Compose BOM `2024.09.00`; resolved `material3` is `1.3.0`. Compose UI artifacts resolve to `1.9.2` because newer direct/transitive constraints override the BOM's `1.7.0` constraints. |
| Min SDK | 24 (`app/build.gradle.kts:16`). Usage-access checks select the API-29+ method only on Android 10 or newer and use the compatible `checkOpNoThrow()` fallback on API 24-28. |
| Target SDK | 36 (`app/build.gradle.kts:17`). |
| Compile SDK | Android API `36.1` (`app/build.gradle.kts:8-12`). |
| Gradle | Wrapper `9.3.1` with SHA-256 verification (`gradle/wrapper/gradle-wrapper.properties:2-9`). |
| Android Gradle Plugin | `9.1.0` (`gradle/libs.versions.toml:2`, `:29`). |
| Java/JVM | Java source and target compatibility 11 (`app/build.gradle.kts:34-37`). Gradle daemon toolchain 21 (`gradle/gradle-daemon-jvm.properties:12`); IDE metadata selects `jbr-21` (`.idea/misc.xml:3`). |
| Core libraries | AndroidX Core KTX `1.18.0`, Lifecycle Runtime/ViewModel Compose `2.10.0`, and Activity Compose `1.13.0` (`gradle/libs.versions.toml`, `app/build.gradle.kts`). |
| Async/reactive | `StateFlow` for service-running and app-usage UI state; Android main-thread `Handler` for service ticks and delayed overlay UI work; lifecycle-aware coroutines with `Dispatchers.IO` for backup files and app-usage history. No RxJava. |
| Navigation | One launcher activity with a state-based Material 3 navigation drawer. Goals is the default destination; App usage, Usage restrictions, App limits, and Permissions are sibling destinations. No Navigation Compose graph or route arguments are needed. |
| Dependency injection | None. Android services are acquired through `Context`; helper objects are Kotlin singletons. |
| Persistence | Android `SharedPreferences` for goals, service state, bubble position, Restricted/Brick Mode settings, app-limit rules, shared grace state, and daily focused-use totals; no Room, DataStore, files, or cache database. |
| Networking/backend | None. No Retrofit, Ktor, Volley, Firebase, Supabase, API models, base URL, or backend service. |
| Serialization | Android platform `org.json.JSONObject` for the versioned goal-backup JSON. A test-only `org.json:json:20260522` dependency supplies the same API to JVM tests and is not packaged in the app. |
| Image loading | None. Only packaged launcher resources. |
| Authentication | None. |
| Analytics/crash reporting | None. |
| Unit testing | JUnit 4 `4.13.2`. |
| Instrumented testing | AndroidX Test JUnit `1.3.0`, Espresso Core `3.7.0`, and Compose UI test dependencies resolving to `1.9.2`. `MainNavigationTest` exercises drawer navigation when run on a device/emulator. |

The project is a single application module. It uses AGP 9's built-in Kotlin support; no separate Kotlin Android plugin is declared. No dependency lockfile is present.

## 3. Project architecture

### Architectural characterization

The app is a **single-module, component-oriented Android application**, not MVVM, MVI, or Clean Architecture:

- The app does not use app-wide MVVM, MVI, Clean Architecture, use cases, or dependency injection. The App usage destination adds one focused `AndroidViewModel` and a local usage repository without changing the rest of the architecture.
- `MainActivity` owns the Compose Goals/Permissions state, drawer selection, Android permission launchers, preference helpers, calendar helpers, and service start/stop functions.
- `OverlayService` is the runtime controller. It calculates usage, inflates and mutates overlay views, coordinates background calendar loading, and reads/writes goal persistence.
- Stateless or persistence-oriented behavior is extracted into singleton objects: `CalendarAgenda`, `GoalSettings`, `GoalCompletionStore`, `StartupPreferences`, and `OverlayServiceStateStore`.
- `AppUsageRepository` performs the platform usage-event query, while `AppUsageCalculator` contains the pure interval aggregation used by JVM tests.

### UI state and data flow

```text
Android special-access/settings state
  -> MainActivity permission checks
  -> local Compose booleans
  -> Start button enabled/disabled

SharedPreferences (goal text)
  <-> GoalSettings
  -> MainActivity rememberSaveable editor state
  -> OverlayService activeGoalConfig
  -> imperative XML goal rows

UsageStatsManager events + PowerManager.isInteractive
  -> OverlayService.queryScreenTimeMs()
  -> 10-second Handler tick
  -> passive TextView and configurable periodic bucket trigger

UsageStatsManager foreground/background events
  -> AppUsageRepository on Dispatchers.IO
  -> AppUsageCalculator
  -> AppUsageViewModel StateFlow
  -> chart and descending app rows

AccessibilityWindowInfo trees + usage-restriction/app-limit SharedPreferences
  -> launchable/essential-app policy and local supported-app classifier
  -> focused-window daily accounting
  -> app-limit decision engine
  -> exposed target region minus higher-layer windows
  -> TYPE_ACCESSIBILITY_OVERLAY shield pieces

Calendar provider
  -> CalendarAgenda
  -> live read-only Goals-page and active-overlay agendas

Storage Access Framework document URI
  <-> GoalBackupStorage on Dispatchers.IO
  <-> GoalBackupFormat validation/serialization
  <-> current editor state and GoalSettings replacement

OverlayService lifecycle
  -> OverlayServiceStateStore StateFlow
  -> MainActivity.collectAsState()
  -> Start/Stop button
```

### State handling

- `MainActivity` keeps permission flags and typed agenda loading state with `remember`, drawer selection plus editor text/status with `rememberSaveable`, and observes `OverlayServiceStateStore.uiState` with `collectAsState()`.
- An `ON_RESUME` observer rechecks overlay, usage, and calendar permissions after system screens return (`MainActivity.kt:181-191`).
- `rememberSaveable` restores the selected destination, unsaved goal edits, and status across ordinary activity recreation. App-usage loading/results live in an activity-scoped `AppUsageViewModel`; other screens still have no ViewModel or saved-state schema.
- `OverlayServiceStateStore` is process-memory only. `StartupPreferences` separately persists the user's active-HUD intent for boot/restart behavior (`OverlayServiceState.kt`, `StartupPreferences.kt`).
- Overlay state (`isActiveState`, selected goal mode, current view) exists only in service fields and is lost if the service/process is recreated (`OverlayService.kt`). The selected interval is persisted in `CheckInSettings`; the last observed periodic bucket is persisted with its usage period and interval in `CheckInBucketStore`.

### Business logic, errors, and loading

- Screen-time aggregation and trigger logic live in `OverlayService` (`OverlayService.kt:519-602`).
- Per-app foreground interval aggregation lives in `AppUsageCalculator`; platform querying and label resolution live in `AppUsageRepository`; loading, permission-required, empty, success, and unavailable states live in `AppUsageViewModel`.
- Goal parsing, normalization, removal, and persistence live in `GoalSettings.kt`; completion-key and daily-date behavior live in `GoalCompletionStore.kt`.
- Calendar querying/formatting lives in `CalendarAgenda.kt`.
- Goal backup schema validation/serialization and one-time URI stream handling live in `GoalBackup.kt`; picker and confirmation state remain in `TimeHUDScreen`.
- There is no generalized app-wide loading/error model. Goal backup uses typed parse/read/write results, and calendar uses a typed available/permission-required/unavailable result plus Goals-page loading/empty states. Other older goal/service flows remain mostly synchronous and ad hoc.
- Calendar query `SecurityException`, `IllegalArgumentException`, and null-provider results become `Unavailable`, distinct from an available empty event list. The active overlay hides unavailable agenda data while the Goals page offers Refresh.
- Backup document/JSON work, per-app usage-history queries, and calendar-provider queries run on `Dispatchers.IO`. HUD screen-time queries run on `Dispatchers.IO` in a service-owned coroutine, with serial ten-second polling and cancellation on destruction. The service `Handler` drives delayed overlay UI work.

## 4. Directory and module map

```text
TimeHUD_cloud/
  settings.gradle.kts                 Repositories, Foojay resolver, project name, :app module
  build.gradle.kts                    Root plugin aliases
  gradle.properties                   Gradle JVM memory and Kotlin code-style settings
  gradle/
    libs.versions.toml                 Plugin/library version catalog
    gradle-daemon-jvm.properties       JDK 21 daemon toolchain declaration
    wrapper/                           Pinned Gradle 9.3.1 wrapper
  app/
    build.gradle.kts                   Android namespace, SDKs, variants, dependencies
    proguard-rules.pro                 Default template; no app-specific keep rules
    src/main/
      AndroidManifest.xml              Permissions and Android component declarations
      java/com/boringutils/timehud/
        MainActivity.kt                Compose setup/control UI and permission/service actions
        OverlayService.kt              Foreground service, usage aggregation, overlay UI/runtime
        BootReceiver.kt                Conditional restart after boot/package replacement
        CalendarAgenda.kt              Calendar-provider model, query, and formatting
        GoalBackup.kt                  Goal-only JSON schema, validation, and SAF stream handling
        GoalSettings.kt                Goal model, parsing, defaults, preference persistence
        GoalCompletionStore.kt         Date-scoped completion persistence
        OverlayServiceState.kt         Process-local service StateFlow
        StartupPreferences.kt          Persistent “HUD active” preference
        blocking/
          AppBlockModels.kt            Pure rules, decisions, classifiers, and rectangle subtraction
          AppBlockSettings.kt          Rule/accessibility-status/focused-use persistence helpers
          BrickMode.kt                 Allow-list persistence, launchable-app catalog, essential-app policy
          TimeHudAccessibilityService.kt
                                        Window observer, Brick Mode/app-limit enforcement, overlays
        ui/blocking/
          AppBlockingScreen.kt         App-limit destination, ViewModel, and rule editor
        ui/brick/
          BrickModeScreen.kt           Searchable allow-list destination and ViewModel
        ui/theme/
          Color.kt                     Soft Graphite semantic Compose color tokens
          Theme.kt                     Fixed Material 3 Soft Graphite dark scheme
          Type.kt                      One customized bodyLarge typography style
        ui/backup/
          GoalBackupPanel.kt           Backup controls, status, and replace confirmation dialog
        ui/navigation/
          TimeHudDrawerScaffold.kt     Drawer destinations, top bar, and secondary-page Back handling
        ui/usage/
          AppUsageModels.kt            Pure foreground-interval aggregation and compact formatting
          AppUsageRepository.kt        UsageStats query and installed-app label resolution
          AppUsageScreen.kt            App-usage ViewModel, period selection, states, and descending rows
      res/
        layout/overlay_passive.xml     Draggable screen-time bubble
        layout/overlay_active.xml      Full-screen check-in, agenda, modal, celebration layers
        values/                        App/notification strings, graphite colors, platform theme
        drawable/                      Launcher vectors and two currently unused backgrounds
        mipmap-*/                      Launcher icons
        xml/                            Backup/data-extraction template rules
    src/test/.../ExampleUnitTest.kt     Fifteen JVM unit tests
    src/test/.../GoalBackupTest.kt      Goal backup schema and calendar-exclusion JVM tests
    src/test/.../AppUsageCalculatorTest.kt
                                         App usage aggregation, boundary, and formatting tests
    src/androidTest/.../ExampleInstrumentedTest.kt
                                         Two device tests for package/component metadata
    src/androidTest/.../MainNavigationTest.kt
                                         Compose drawer-destination navigation test
  store-assets/
    timehud-play-store-icon-512.png     Play Console app icon
    timehud-adaptive-foreground-source.png
                                         Transparent source for the launcher mark
```

There is no `README`, `Application` subclass, additional module, CI directory, navigation resource, flavor source set with content, or application documentation other than this file.

## 5. Screen inventory

The overlay entries below are service-owned window layers rather than Android navigation destinations.

| Screen/layer | Route or destination | Main source | ViewModel | Purpose and entry | Important actions | Data dependencies |
|---|---|---|---|---|---|---|
| Goals page | Launcher `MAIN`/`LAUNCHER` -> `.MainActivity`; `GOALS` drawer destination | `MainActivity.kt`, Compose | None | Default in-app page; opened by launcher, notification, drawer, or Back from a secondary page | Edit/save/backup goals, inspect or refresh the live read-only agenda, remove legacy imported calendar text for review, start/stop HUD, open Permissions when required access is missing | Goal/calendar/backup helpers, `OverlayServiceStateStore` |
| App usage page | `APP_USAGE` drawer destination | `ui/usage/`, Compose | `AppUsageViewModel` | Secondary page opened from the drawer | Refresh, inspect top-five chart, scroll every app longest-first, open Permissions when usage access is missing | `UsageStatsManager`, `PackageManager`, `AppUsageRepository` |
| Usage restrictions page | `BRICK_MODE` internal destination | `ui/brick/`, Compose | `BrickModeViewModel` | Secondary page opened from the drawer | Choose Restricted Mode or Brick Mode; manage their separate allow-lists; start manual/timed sessions; add per-level schedules; open Accessibility settings | `BrickModeSettings`, `PackageManager`, Android Accessibility Settings |
| App limits page | `APP_LIMITS` drawer destination | `ui/blocking/`, Compose | `AppBlockingViewModel` | Secondary page opened from the drawer | Search installed apps by name or package; enable the app-limit accessibility service; set/remove daily limits; configure supported section rules and the Instagram open-chat exemption | Usage history, `AppBlockSettings`, Android Accessibility Settings |
| Permissions page | `PERMISSIONS` drawer destination, anchored at the bottom | `MainActivity.kt`, Compose | None | Secondary page opened from the drawer or missing-access actions | Grant overlay, usage, and optional calendar access | Android Settings/AppOps and runtime permission controller |
| Goal Backup panel | Section within setup/control screen | `ui/backup/GoalBackupPanel.kt`, `MainActivity.kt` | None | Appears immediately below goal settings | Export current editor text; open and validate a JSON backup | Activity Result APIs, `GoalBackupFormat`, `GoalBackupStorage`, current editor state |
| Replace Goals dialog | Compose `AlertDialog`; no route | `ui/backup/GoalBackupPanel.kt` | None | Appears only after a complete valid backup is read | Replace both saved/editor goal groups or cancel | Pending validated goal text and `GoalSettings` |
| Screen-time bubble | No route; `WindowManager` overlay created by `OverlayService.showPassiveOverlay()` | `OverlayService.kt`, `BubblePositioning.kt`, `overlay_passive.xml` | Saved x/y position | Appears when the service starts and whenever active check-in closes | Drag to reposition; tap to open the active check-in | `UsageStatsManager`, `PowerManager`, `SharedPreferences` |
| Active goal check-in | No route; `showActiveOverlay()` from a bubble tap or once per observed configurable periodic bucket, or window-aware accessibility-overlay pieces for blocked apps | `ActiveOverlayContentController.kt`, `OverlayService.kt`, `blocking/TimeHudAccessibilityService.kt`, `overlay_active.xml` | None | Temporarily replaces the bubble or covers only the visible blocked-app regions while leaving higher Samsung Pop-up View windows exposed; recognized system volume controls are excluded from the cutout calculation so the check-in keeps its full-screen layout while the volume panel is shown | Switch short/long goals and tap a goal; HUD closes return to the previous app, while a blocked-app close is immediately available and returns Home | Usage total, `GoalSettings`, `GoalCompletionStore`, live `CalendarAgenda`, accessibility global Home action |
| Goal completion modal | Child layer in active overlay (`layout_completion_modal`) | `OverlayService.kt:339-374`, `overlay_active.xml:162-227` | None | Opens when an incomplete goal row is tapped | Done for today, remove goal, cancel, tap scrim to dismiss | Active goal and completion/preferences stores |
| Completion celebration | Transient child layer in active overlay | `OverlayService.kt:376-489`, `overlay_active.xml:132-160` | None | Runs after marking a task complete | None | Current goal-row view |
| Overlay permission settings | External `Settings.ACTION_MANAGE_OVERLAY_PERMISSION` | `MainActivity.kt:106-113` | N/A | Opened from Overlay Permission card | User grants/denies special access | Android Settings |
| Usage access settings | External `Settings.ACTION_USAGE_ACCESS_SETTINGS` | `MainActivity.kt:115-119` | N/A | Opened from Usage Access card | User grants/denies special access | Android Settings |
| Calendar permission dialog | Android runtime permission UI | `MainActivity.kt` | N/A | Opened from the Calendar card on Permissions | Grant/deny calendar read access; a grant returns to Goals and loads the agenda | Android permission controller |

There are no splash, onboarding, authentication, profile, conventional settings, detail, or bottom-sheet screens.

## 6. Navigation flow

### Navigation model

- Start destination: exported `MainActivity`, declared with `singleTop` launch mode (`AndroidManifest.xml:24-35`).
- There is no authentication gate, nested navigation graph, bottom navigation, route parameter, or app link/deep link. A Material 3 drawer switches among five enum-backed Compose destinations without a navigation library.
- The notification `PendingIntent` uses `NEW_TASK | SINGLE_TOP | CLEAR_TOP`, bringing the existing activity to the front when possible (`OverlayService.kt:114-125`).
- Back closes an open drawer first; from App usage, Brick mode, App limits, or Permissions it returns to Goals; from Goals the default activity behavior leaves/finishes the activity. The foreground service and overlay continue until explicitly stopped or destroyed.
- Starting/stopping does not navigate. Overlay windows are attached by the service independently of the activity.
- Boot may start the service without opening an activity.
- Logout does not exist.
- The active window is created with `FLAG_NOT_FOCUSABLE`, so it does not own normal activity back handling. Closing is through its button: immediately for a bubble-opened check-in, or after five seconds for an automatic check-in.

```text
App icon or notification
  -> MainActivity -> Goals (default)
       -> hamburger -> App usage -> local 3:00 AM usage chart and descending list
       -> hamburger -> Brick mode
            -> searchable launchable-app allow-list and protected essentials
                 -> TimeHudAccessibilityService -> unchosen visible launcher app blocked
       -> hamburger -> App limits
            -> accessibility disclosure -> Android accessibility settings
            -> app rule -> daily minutes and optional supported-app section controls
                 -> TimeHudAccessibilityService
                      -> focused-use accounting and supported-section classification
                      -> exposed blocked window regions minus higher pop-up windows
       -> hamburger -> Permissions
            -> Overlay permission card -> Android overlay settings -> resume MainActivity
            -> Usage card -> Android usage-access settings -> resume MainActivity
            -> Calendar card -> runtime permission dialog -> resume MainActivity
       -> Today's agenda -> live read-only events, Refresh, or Open Permissions
       -> Export Goals -> system create-document picker -> write goal-only JSON
       -> Import Goals -> system open-document picker
            -> invalid/unreadable -> inline error; no data change
            -> valid -> Replace Goals dialog
                 -> Replace Goals -> save both groups and update editors
                 -> Cancel -> no data change
       -> Start HUD -> OverlayService
            -> draggable screen-time bubble
                 -> tap -> active full-screen check-in
            -> new configured usage bucket -> active full-screen check-in
                 -> goal tap -> completion modal -> done/remove/cancel
                 -> close after 5 seconds -> screen-time bubble
App limit/supported section detected -> shared goal check-in over visible blocked regions
                 -> close after 5 seconds -> Android Home
       -> Stop HUD -> service and overlays removed

Device boot or app replacement
  -> BootReceiver
       -> prior HUD active + overlay/usage access -> OverlayService
       -> otherwise no action
```

## 7. State management

### Important state owners

| Owner | State exposed/held | Inputs/events | Restoration and fragility |
|---|---|---|---|
| `TimeHUDScreen` composable | Permission flags; short/long editor strings; typed calendar agenda state; pending picker snapshots and validated backup import; collected service state | Permission taps, edits, agenda refresh, legacy-calendar cleanup, backup export/import/confirmation, start/stop, resume | Goal editor and pending backup state use `rememberSaveable`; file and calendar I/O use lifecycle-bound coroutines and return to main state. A confirmed restore writes and updates both editor fields together. The older service-side goal-removal divergence remains outside this flow. |
| `AppUsageViewModel` | Loading, ready/empty, permission-required, and unavailable states plus sorted app entries | Page composition/resume and manual Refresh | Activity-scoped ViewModel cancels a previous refresh before starting a new `Dispatchers.IO` query. Results are not persisted. |
| `BrickModeViewModel` | Loading state, enabled state, installed launchable-app list, protected essentials, and chosen apps | Page composition/resume, master switch, and per-app switches | Activity-scoped ViewModel loads the package catalog on `Dispatchers.IO`; enabled state and chosen package names persist in `BrickModeSettings`. Search is local UI state. |
| `AppBlockingViewModel` | Loading, usage-permission-required, launchable app list, current daily usage, and configured rules | Page composition/resume and rule save/removal | Activity-scoped ViewModel loads package/usage state on `Dispatchers.IO`; rules persist separately in `AppBlockSettings`. The App limits composable keeps its local search query across ordinary recreation and filters the already-loaded list without another provider query. |
| `TimeHudAccessibilityService` | Current focused configured package, focus interval, visible window classifications, blocking targets, and attached overlay pieces | Accessibility window/content events, scheduled daily-limit boundary checks, and the blocked-overlay Home action | System-owned optional service. Rules and accumulated daily usage persist; live nodes and overlays do not. Destruction/interruption flushes focus time and removes overlays. |
| `OverlayServiceStateStore` | `StateFlow<OverlayServiceUiState>` with `isRunning` and derived `primaryAction` | `markRunning()`, `markStopped()` from service lifecycle | Process-local only. It is sufficient for the current same-process activity/service but is not an authoritative cross-process/persistent service monitor. |
| `StartupPreferences` | Persistent `hud_active` boolean | Service `onStartCommand` marks true; explicit activity stop marks false | Used for boot restart intent. `OverlayService.onDestroy()` intentionally does not clear it, so system destruction still leaves restart intent set. |
| `OverlayService` / `ActiveOverlayContentController` | Current overlay views, active/passive flag, last bucket, goal snapshot, and goal mode | 10-second tick; switch, close, and goal-row clicks; the accessibility service reuses the content controller for blocked-app check-ins | Plain fields; not restored after service/process recreation, except the last bucket, which `CheckInBucketStore` restores for the same usage period. |
| `GoalSettings` | Short/long raw strings | Load, save, remove | `SharedPreferences`; editor displays raw strings, overlay displays normalized nonblank lines capped at eight. |
| `GoalBackupFormat` / `GoalBackupStorage` | Versioned goal-only JSON and typed read/write results | Serialize current editor snapshot; validate selected document | Parsing produces no goal object until every required field is valid. Unknown fields are ignored. URI access is one-time and streams are always closed. |
| `GoalCompletionStore` | Set of normalized goal keys plus stored date | Complete/uncomplete goal | Daily by local `yyyy-MM-dd`; old stored keys remain on disk but are ignored after the date changes until a new completion is saved. |

There is no LiveData, Redux/MVI intent model, one-time event channel, snackbar system, or app-wide error state. App usage and the Goals-page agenda have focused loading/empty/permission/error states; backup status is rendered inline. Empty goals produce `- No goals saved yet`; an empty calendar hides the overlay agenda and shows a specific empty state on Goals.

## 8. Data layer

### Local persistence

All persistence is private `SharedPreferences`:

| Preference file | Keys | Owner | Content |
|---|---|---|---|
| `timehud_goals` | `short_term_goals`, `long_term_goals` | `GoalSettings.kt` | Multiline goal strings. Normal Save/Start trims outer whitespace; confirmed backup replacement preserves validated strings exactly. Default hardcoded seed goals are used until values are saved. |
| `timehud_goal_completion` | `completed_date`, `completed_keys` | `GoalCompletionStore.kt:16-56` | Local-date key and a string set such as `short:finish report`. |
| `timehud_startup` | `hud_active` | `StartupPreferences.kt:5-25` | Whether the HUD should restart after boot/update. |
| `timehud_brick_mode` | `enabled`, `mode`, `allowed_packages`, `brick_allowed_packages`, `ends_at_epoch_ms`, `schedules` | `BrickModeSettings` | Off-by-default selected restriction level, separate Restricted/Brick allow-lists, timed deadline, and typed weekly schedules. The legacy `allowed_packages` key remains the Restricted Mode list, and legacy schedules without a mode decode as Restricted Mode. Protected essentials are derived rather than persisted. |
| `timehud_app_blocking` | Configured package set plus per-package limit/blocked-surface/Messages keys | `AppBlockSettings.kt` | Local app-limit rules. Legacy Instagram Reels/Stories booleans migrate when loaded; saving writes the generalized surface set. Removing a rule removes its configuration keys. |
| `timehud_app_limit_grace` | Usage-period start, normal grace/cooldown deadlines, emergency grace deadline, emergency-used flag, and emergency cooldown deadline | `AppLimitGraceStore` | One grace state shared by all daily-limited apps. It survives service/process recreation and resets when the 3:00 AM usage period changes. |
| `timehud_app_limit_grace_settings` | `cooldown_minutes` | `AppLimitGraceSettings` | Configured normal-grace cooldown in minutes (30–720 in 15-minute increments, default 30). Kept separate so the 3:00 AM grace-state reset preserves the user's cooldown preference. |
| `timehud_focused_app_usage` | 3:00 AM period start plus per-package seeded/usage keys | `FocusedAppUsageStore` | UsageStats-seeded daily totals plus focused accessibility-window time used for enforcement. Resets when the period start changes. |

- Writes use asynchronous `SharedPreferences.Editor.apply()`.
- Goal display trims bullet prefixes, drops blank lines, and silently shows only the first eight entries (`GoalSettings.kt`).
- Completion identity lowercases, removes diacritics, and reduces non-alphanumeric runs to spaces. Distinct display strings can therefore collide.
- `GoalSettings.removeGoal()` removes only the first normalized matching line and saves immediately.
- Android OS backup is disabled (`AndroidManifest.xml:15-18`). Users can manually export goal text, but there is no automatic backup, sync, migration, or recovery for completion/startup state; uninstall/clear-data still loses anything not manually exported.

### Calendar provider

- `CalendarAgenda.loadTodayVisibleInstances()` queries `CalendarContract.Instances` from local midnight through next local midnight, filters to visible and not-deleted instances, and sorts by begin/end (`CalendarAgenda.kt:56-89`).
- The response model is `TodayCalendarItem` with event/calendar IDs, title, start/end, all-day flag, calendar name, and optional color (`CalendarAgenda.kt:14-23`). Name/color/IDs are currently not shown or persisted as structured data.
- All-day events render as `All day <title>`; timed events use locale-default `HH:mm-HH:mm` (`CalendarAgenda.kt:107-115`).
- Calendar events are not copied into goal text. The Goals page loads them on entry/resume and on explicit Refresh, while each active overlay loads a fresh agenda when it opens.
- `CalendarAgendaLoadResult` distinguishes available data, missing permission, and provider failure. The Goals page presents loading, empty, permission-required, ready, and unavailable states.
- The shared `CalendarGoalSection` helper remains only for backward compatibility with older saved/backup text. Legacy sections are excluded from checklist parsing, and the Goals page offers an explicit removal action that updates the editor for review before Save.

### Manual goal backup

- `GoalBackup.kt` defines JSON identifier `timehud-goals`, schema version `1`, export timestamp, and raw short-/long-term multiline strings. Unknown fields are ignored; required fields, types, identifier, and schema are validated before a `GoalBackup` is returned.
- Export snapshots the visible editor fields, including unsaved edits, then removes the reserved `Calendar Today` section from short-term text through `CalendarGoalSection.removeFrom()`. The generated header and every line after it are therefore excluded.
- Import also removes a recognized generated calendar section, then waits for explicit **Replace Goals** confirmation. Replacement writes both preference keys in one editor transaction and immediately updates both Compose editor values. Empty strings are valid and clear that group.
- Only goal text/order and `exportedAtEpochMs` metadata are in the file. Completion keys, calendar/provider data, usage totals/history, service/startup state, permissions, and unrelated configuration are never serialized.
- File access uses `CreateDocument(application/json)` / `OpenDocument`, suggested name `timehud-goals-backup.json`, one-time document URIs, `openOutputStream()` / `openInputStream()`, UTF-8, and `use` blocks. Reading, parsing, serialization, and writing run on `Dispatchers.IO`. No URI permission is retained.

Schema:

```json
{
  "format": "timehud-goals",
  "schemaVersion": 1,
  "exportedAtEpochMs": 0,
  "shortTermGoalText": "First goal\nSecond goal",
  "longTermGoalText": "Long-term goal"
}
```

### Usage data

- `ScreenTimeDisplay.queryMs()` reads usage events from the shared 3:00 AM boundary on a worker dispatcher. `ScreenTimeCalculator` streams screen-interactive/non-interactive transitions, preserves open intervals across duplicate events, and uses current power state only when no screen transitions were returned.
- The HUD polls serially every ten seconds after each query completes and caches the latest formatted reading for taps and window attachment. A provider failure preserves the previous reading and retries on the next poll; before the first successful result it shows an ellipsis. Service destruction cancels the polling job.
- Blocked-app check-ins load screen time asynchronously through their content controller and cancel delivery when disposed. App usage continues to query on its existing worker dispatcher.
- Eight JVM regressions cover duplicate transitions, open intervals, empty history, daily range filtering, repeated reads, and invalid ranges. Missing platform history and OEM event behavior still require device validation.
- The App usage page separately reads per-package foreground/background events from the most recent 3:00 AM boundary on `Dispatchers.IO`. Its headline uses the same interactive-screen-time query as the HUD bubble so overlapping package intervals cannot inflate the displayed total. The per-app chart and rows still total intervals per package, resolve an application label when Android permits it, sort by duration descending, and fall back to the package name when a label is unavailable.
- Per-app results are refreshed on page entry/resume or by the Refresh button and are not persisted. The screen models permission-required, loading, empty, unavailable, and success states; pure aggregation/boundary/formatting behavior has JVM tests.

### Network/API/database status

There are no API clients, base URLs, endpoints, network DTOs, repositories, Room entities/DAOs, DataStore, caches, offline queues, or synchronization jobs. The only serialization is the user-initiated local goal-backup JSON. The app remains entirely device-local and functional without network access.

## 9. Backend and external integrations

| Integration | Purpose | Configuration and interacting files | Secrets/config keys | Status |
|---|---|---|---|---|
| Android Usage Access/AppOps | Permission gate, screen-interactive events, and per-app foreground history | Manifest `PACKAGE_USAGE_STATS`; `MainActivity.kt`; `BootReceiver.kt`; `OverlayService.kt`; `ui/usage/` | None | Implemented with API 24-28 permission-check fallback; lower-API and real-device app-history behavior still need manual coverage. |
| Android `WindowManager` overlays | Passive and active HUD over other apps | Manifest `SYSTEM_ALERT_WINDOW`; permission intent in `MainActivity`; overlay creation in `OverlayService.kt:128-212` | None | Implemented; permission-revocation failures are not caught. |
| Android Calendar Provider | Optional live, read-only agenda | Manifest `READ_CALENDAR`; `MainActivity.kt`; `CalendarAgenda.kt`; `ActiveOverlayContentController.kt` | None | Implemented read-only. Goals distinguishes missing permission, empty results, and provider failure; overlays fail closed by hiding an unavailable agenda. Queries run on `Dispatchers.IO`. |
| Android foreground-service notification | Keeps service foreground and returns to app | Manifest foreground-service permissions/type; `OverlayService.kt:55-125`; strings resources | None | Implemented. On Android 13+, the first HUD Start asks once for `POST_NOTIFICATIONS`; the Permissions page shows an optional Notifications card that requests it, or opens app notification settings once Android stops prompting or before Android 13. The HUD runs either way; granting while it runs re-posts the notification. |
| Android boot/package broadcasts | Restart previously active HUD | Manifest receiver; `BootReceiver.kt`; `StartupPreferences.kt` | None | Implemented with overlay/usage gates. |
| Android Storage Access Framework | One-time manual creation/opening of goal backup JSON documents | `MainActivity.kt`, `GoalBackup.kt`, `ui/backup/GoalBackupPanel.kt` | None; no retained URI grant | Implemented for goal-only export and confirmed replacement import. |

No Firebase/Supabase/custom backend, Google Play Services API, Maps, payments, push messaging, ads, cloud storage, social login, third-party API, analytics, or crash reporting is configured. No environment variable or secret is required by current application code.

## 10. Authentication and user session

Authentication does not exist. There is no login, registration, user model, token/session storage, refresh, protected route, role, password reset, logout, account deletion, or social provider.

The `hud_active` startup preference is only a local service-restart preference; it is not a user session. No credentials, API keys, signing passwords, or tokens were found in source/configuration. `local.properties` contains only an `sdk.dir` key and its value is intentionally not reproduced here.

## 11. Permissions and Android platform features

| Manifest permission | Why/where used | Request/handling | Refusal behavior |
|---|---|---|---|
| `SYSTEM_ALERT_WINDOW` | Add HUD windows through `WindowManager` | Special-access intent from `requestOverlayPermission()`; checked with `Settings.canDrawOverlays()` | Start button stays disabled. If revoked while running, overlay calls are not guarded and may fail. |
| `PACKAGE_USAGE_STATS` | Read usage events for screen time | Usage-access Settings intent; checked through `AppOpsManager` with an API-level-compatible fallback | Start button stays disabled; boot restart is skipped. |
| `READ_CALENDAR` | Query today's visible calendar instances | Optional runtime request on the Permissions page; a grant returns to Goals and loads the agenda | Goals shows a permission-required state; the HUD and goal checklist remain usable. |
| `FOREGROUND_SERVICE` | Run `OverlayService` persistently | Normal install permission; no prompt | No custom refusal path. |
| `FOREGROUND_SERVICE_SPECIAL_USE` | Target-36 special-use foreground-service type | Declared with `foregroundServiceType="specialUse"` and explanatory property (`AndroidManifest.xml:47-54`) | No runtime UI; release policy/declaration requirements are outside this repo. |
| `POST_NOTIFICATIONS` | Permit foreground notification visibility on Android 13+ | `NotificationAccess.kt`, `MainActivity.kt` Permissions page and Start action | Optional. Denial leaves the HUD running without a visible notification; the card shows the state and links to settings. |
| `RECEIVE_BOOT_COMPLETED` | Receive boot and package-replaced broadcasts | Normal install permission; receiver is exported and sender-protected (`AndroidManifest.xml:37-45`) | No restart if broadcast is unavailable or app is in a stopped state. |

Other platform usage:

- Foreground service: yes, `START_STICKY`, notification channel importance low.
- Broadcast receiver: yes, `BootReceiver` for boot and package replacement.
- Notifications: foreground-service notification only; no action buttons or push notifications.
- Content provider: system calendar read through `ContentResolver`; no app-owned provider.
- Documents: Storage Access Framework create/open contracts for manual goal backup; no broad storage/media permission and no permanent URI grant.
- Background scheduler: none; no WorkManager, AlarmManager, JobScheduler, or worker.
- Deep/app links: none.
- Camera, location, microphone, storage/media, Bluetooth, biometrics, NFC: not declared or used.

## 12. Design system and UI conventions

### Compose activity

- `TimeHUDTheme` uses one fixed Material 3 Soft Graphite dark scheme. Dynamic wallpaper color and the old template purple schemes are disabled so the grayscale palette remains consistent across supported Android versions (`ui/theme/Color.kt`, `ui/theme/Theme.kt`).
- Compose screens share semantic `TimeHudColors` tokens for backgrounds, surfaces, borders, text, actions, disabled states, and status roles. The palette uses equal red, green, and blue channels so it remains true grayscale (`ui/theme/Color.kt`, `MainActivity.kt`, `ui/`).
- Typography only customizes `bodyLarge`; most screen text declares explicit `sp`, weights, and colors (`ui/theme/Type.kt`).
- Reusable Compose pieces are `PermissionCard`, `GoalSettingsPanel`, `GoalBackupPanel`, `GoalImportConfirmationDialog`, and `timeHudTextFieldColors()`.
- Setup layout is vertically scrollable and applies status/navigation-bar padding, which supports smaller screens better than the overlay.

### Overlay UI

- Overlays use platform XML `LinearLayout`, `FrameLayout`, `ScrollView`, `Button`, `Switch`, `CheckBox`, and programmatically created goal rows.
- The application XML theme uses `android:Theme.Material.NoActionBar`, matching the dark Compose surface (`values/themes.xml`).
- Platform overlay colors use named Soft Graphite resources from `values/colors.xml`; programmatic overlay rows and animation dots resolve the same resource roles. Spacing, strings, and text sizes remain mostly hardcoded across Kotlin/XML.
- The 64dp bubble uses compact white monospace text with a graphite fill and light-gray border; the active timer uses 74sp. The goals list scrolls, but the full active layout has fixed top content and no system-inset handling.

### Accessibility, localization, and states

- There is only a default English resource set; most visible Compose/XML/Kotlin copy is hardcoded and cannot be localized. Lint reports 15 hardcoded/set-text localization warnings.
- Lint reports the clickable completion-modal scrim as not focusable (`overlay_active.xml:167`).
- Dynamic goal rows are clickable and focusable and contain visible text/checkbox, but no semantic role/content description is set programmatically.
- `FLAG_NOT_FOCUSABLE` on the active overlay and fixed sizing create keyboard, switch-access, and large-font concerns. These flows have no accessibility tests.
- RTL support is declared, but `overlay_active.xml` uses `paddingLeft`/`paddingRight` and `layout_marginLeft`/`layout_marginRight` rather than start/end.
- There are no loading indicators. Empty goals and calendar are handled; broader service/permission/query errors are mostly absent or collapsed into empty states.
- Goal fields have no validation, length limit, or warning that only eight nonblank lines are displayed.

## 13. Build and environment setup

### Prerequisites

- Android Studio: exact version is not pinned or identifiable from the repo. Use a release that supports AGP `9.1.0`, Gradle `9.3.1`, and Android SDK `36.1`.
- JDK 21 is the repository-declared Gradle daemon toolchain and IDE JDK. Java source compatibility is 11.
- Install Android SDK Platform `android-36.1` and normal build/platform tools through Android Studio.
- `local.properties` must define `sdk.dir=<local Android SDK path>`. Do not commit machine-specific paths.
- Network access is needed on the first build to download the pinned Gradle distribution and declared Maven dependencies. No application runtime secret or backend config file is needed.

### Open and run

1. Open the repository root in Android Studio and allow Gradle sync.
2. Select the `app` configuration and an API 24+ emulator/device.
3. Run the debug app.
4. For a meaningful manual test, use a physical device or emulator image that supports Usage Access and overlay special-access screens. Calendar testing requires at least one local calendar/event.
5. Grant overlay and usage access in the app. Calendar permission is optional.

### Commands

```bash
# Debug APK
./gradlew assembleDebug

# JVM unit tests
./gradlew testDebugUnitTest

# Android lint
./gradlew lintDebug

# Compile the instrumented-test APK without running it
./gradlew assembleDebugAndroidTest

# Run device tests with an attached emulator/device
./gradlew connectedDebugAndroidTest

# Minified, resource-shrunk unsigned release APK
./gradlew assembleRelease

# Release Android App Bundle; signing still needs a production configuration
./gradlew bundleRelease
```

No ktlint, detekt, Spotless, or other formatting task is configured. In a restricted environment where the home Gradle cache is not writable, the audit successfully used `./gradlew --gradle-user-home .gradle-work <tasks>`; normal developer machines should use the default Gradle user home.

### Automatic debug-update APK hook

The repository includes a version-controlled `post-commit` hook that produces a fresh, locally installable debug update after every successful commit. Enable it once in this checkout with:

```bash
git config core.hooksPath .githooks
```

Every successful commit runs `scripts/build-debug-update.sh`, regardless of its commit message. The script runs the JVM unit tests, forces a fresh `assembleDebug`, reads `versionName` from `app/build.gradle.kts`, and copies the result to `app/release/TimeHUD-v<version>-debug-update.apk`. It then transfers that version-derived filename over SCP port `8022` to `u0_a320@100.124.117.126:storage/downloads/`, and verifies that the phone and local SHA-256 values match. APK files remain ignored by Git.

The debug APK uses the local Android debug certificate and is intended only for direct testing updates on devices that already have a matching debug-signed build. It is not a Play Store release artifact. A failing build, SCP transfer, or hash check does not undo the commit that triggered it; fix the reported error and run `scripts/build-debug-update.sh` directly to retry. The Android device must be reachable at the configured address with its SSH server listening on port `8022` and passwordless key authentication available.

For unattended post-commit transfers, install this PC's existing default SSH public key on the Termux SSH server once with `ssh-copy-id -p 8022 u0_a320@100.124.117.126`. That one-time command prompts for the phone's SSH password; subsequent hook-driven `scp` commands should authenticate with the key instead of waiting for a password.

The Permissions screen includes a Privacy policy button above its permission cards. It opens the hosted policy in an external browser; the app does not embed a webview or add network access. The public policy URL must be accessible before a Play release is submitted.

## 14. Build variants and release process

- Modules: only `:app` (`settings.gradle.kts:26`).
- Namespace: `com.boringutils.timehud` (`app/build.gradle.kts:7`).
- Application ID for all variants: `com.boringutils.timehud` (`app/build.gradle.kts:15`).
- Identity migration: this replaces the former `com.example.timehud.cloud` application ID. Android treats the new ID as a different installed application, so preferences, goal data, granted special/runtime permissions, and HUD startup state from an older installation do not transfer automatically. The old and new packages can coexist until the old app is uninstalled.
- Version: code `11`, name `1.8`, prepared locally for the next Play update. Play Console version-code availability and the destination track still require verification before upload.
- Variants: default `debug` and `release`; no product flavors or environment-specific source/config values.
- Release enables R8 code minification and resource shrinking and uses optimized default ProGuard rules plus an unchanged template `proguard-rules.pro` (`app/build.gradle.kts:24-32`).
- No signing configuration exists. `assembleRelease` produces `app/build/outputs/apk/release/app-release-unsigned.apk`.
- `bundleRelease` produces `app/build/outputs/bundle/release/app-release.aab`; the generated bundle is unsigned until a production keystore is supplied through Android Studio or a secure release-signing configuration.
- `release-notes.txt` contains the current English release notes; `release-source.json` records source provenance and local preparation status. There is no Play publishing plugin or CI/CD deployment configuration. The app icon asset is available under `store-assets/`. The app links to an externally hosted privacy policy; its availability and the current Play declarations must be verified before submission.
- No environment-specific backend URL exists because there is no backend.

Production blockers/concerns:

1. Release signing and a secure secret-management process are absent.
2. Runtime notification permission is requested on Android 13+; denial and upgrade behavior still require release-device verification.
3. Special-use foreground service, overlay, usage access, and calendar access need Play-policy/privacy review and clear user disclosure.
4. There is no automated CI gate or reproducible release checklist.
5. The declared old Compose BOM is not actually controlling all resolved Compose versions; UI resolves to `1.9.2` while Material 3 remains `1.3.0`.

## 15. Testing status

### Existing tests

`app/src/test/java/com/boringutils/timehud/ExampleUnitTest.kt` contains 15 passing JVM tests:

- Start/stop primary-action derivation.
- Live-agenda formatting plus legacy calendar-section removal and checklist exclusion.
- Bubble and blocked-check-in trigger behavior.
- Destination parsing and screen-time formatting.
- Goal-completion key normalization.
- Stored completion-date comparison.
- First-matching goal-line removal.

`app/src/test/java/com/boringutils/timehud/GoalBackupTest.kt` contains 14 passing JVM tests covering multiline and empty round trips; quotes, backslashes, Unicode, punctuation, and newlines; calendar-section exclusion and manual ordering; empty/invalid JSON; wrong identifiers; unsupported versions; missing/type-invalid fields; ignored unknown fields; and all-or-nothing parse failure.

`app/src/test/java/com/boringutils/timehud/AppUsageCalculatorTest.kt` contains six passing JVM tests covering repeated foreground intervals, an app already active at the period boundary, an app still active at refresh time, duplicate background events, compact duration formatting, and the pre-3:00 AM previous-day boundary.

`app/src/test/java/com/boringutils/timehud/blocking/AppBlockingTest.kt` covers open-chat versus inbox behavior, stale Messages-container transitions into Reels, generalized surface rules, all screenshot-requested option sets and classifiers, daily-limit boundaries, central and edge pop-up subtraction, and full-screen occlusion.

`app/src/test/java/com/boringutils/timehud/ui/blocking/AppBlockingScreenTest.kt` contains four pure search-filter tests covering blank-query ordering, case-insensitive app-name and package-name matching, and no-result behavior.

`app/src/androidTest/java/com/boringutils/timehud/ExampleInstrumentedTest.kt` contains three device tests:

- Application package name.
- Manifest registration/export/permission/metadata status for `BootReceiver`, `OverlayService`, and `TimeHudAccessibilityService`.
- Passive overlay bubble interaction metadata.

`MainNavigationTest.kt` adds one Compose UI test that opens App usage, App limits, and Permissions through the drawer. It compiles into the Android-test APK but still requires a connected device/emulator to execute. There are no service-lifecycle, permission-grant/revoke, ViewModel, repository-platform, screenshot, or end-to-end tests.

### Verification performed on 2026-07-11

| Command | Result | Notes |
|---|---|---|
| `env GRADLE_USER_HOME=.gradle-work ./gradlew --version` | Passed after network approval | Downloaded and verified the pinned Gradle `9.3.1`; daemon toolchain is Java 21. The first attempts failed only because the default cache was read-only and sandbox networking was blocked. |
| `./gradlew --gradle-user-home .gradle-work testDebugUnitTest lintDebug assembleDebug assembleRelease` | Overall failed at `lintDebug` | `testDebugUnitTest` passed all 8 tests and `assembleDebug` passed. Lint found 2 errors and 43 warnings. The combined invocation stopped before final release packaging. Kotlin emitted deprecation warnings for `unsafeCheckOpNoThrow`; native library stripping also emitted a non-fatal packaging warning. |
| `./gradlew --gradle-user-home .gradle-work assembleRelease assembleDebugAndroidTest` | Passed | Produced a minified/resource-shrunk unsigned release APK and compiled/packaged the instrumented-test APK. `lintVitalRelease` passed. |
| `./gradlew --gradle-user-home .gradle-work :app:dependencies --configuration debugRuntimeClasspath` | Passed | Used to record resolved dependency versions. |
| `adb devices` | No attached devices | ADB started successfully outside the sandbox, but listed no emulator/device. `connectedDebugAndroidTest` therefore was not run. |
| `./gradlew --gradle-user-home .gradle-work testDebugUnitTest assembleDebug assembleDebugAndroidTest assembleRelease` | Passed after goal-backup implementation | The run passed with 21 JVM tests at that point; debug APK, instrumented-test APK, and minified unsigned release APK assembled successfully. `lintVitalRelease` passed. A final focused run then passed all 22 tests after adding the empty-file case. |
| `./gradlew --gradle-user-home .gradle-work lintDebug` | Failed on unchanged baseline | Still reports exactly 2 errors and 43 warnings. The errors remain the API-29 `unsafeCheckOpNoThrow()` calls in `BootReceiver.kt:44` and `MainActivity.kt:98`; no goal-backup lint finding was reported. |
| `./gradlew --gradle-user-home .gradle-work testDebugUnitTest assembleDebug assembleDebugAndroidTest assembleRelease` | Passed after package rename | All 22 JVM tests passed under `com.boringutils.timehud`; debug, instrumented-test, and minified unsigned release APKs assembled. Output metadata confirms app ID `com.boringutils.timehud` and test app ID `com.boringutils.timehud.test`. |
| `./gradlew --gradle-user-home .gradle-work lintDebug` | Failed on unchanged baseline after package rename | Still exactly 2 errors and 43 warnings, now referencing the moved `com/boringutils/timehud` sources. |

The two API compatibility errors recorded in the 2026-07-11 runs were later fixed by guarding `unsafeCheckOpNoThrow()` and using `checkOpNoThrow()` on API 24-28. Other warning groups included hardcoded/non-localizable text, one keyboard-inaccessible clickable view, unused resources, null-root layout inflation, redundant SDK checks, dependency-version notices, and KTX suggestions. Generated report: `app/build/intermediates/lint_intermediate_text_report/debug/lintReportDebug/lint-results-debug.txt`.

### Verification performed on 2026-08-24

| Command/check | Result | Notes |
|---|---|---|
| `./gradlew --gradle-user-home .gradle-work lintDebug` | Passed | The guarded API-29 call and API 24-28 fallback clear the prior two lint errors. |
| `./gradlew --gradle-user-home .gradle-work testDebugUnitTest assembleDebug assembleDebugAndroidTest bundleRelease` | Passed | JVM tests passed; debug APK and instrumented-test APK compiled; minified release AAB built with release lint-vital checks. |
| Release manifest metadata | Passed | Confirms application ID `com.boringutils.timehud`, version code `4`, and version name `1.3`. |
| `jarsigner -verify -verbose -certs app/build/outputs/bundle/release/app-release.aab` | Unsigned as expected | A production keystore is not configured; the bundle must be signed before Play Console upload. |

### Verification performed on 2026-09-01

| Command/check | Result | Notes |
|---|---|---|
| `./gradlew --gradle-user-home .gradle-work testDebugUnitTest` | Passed | All 32 JVM tests passed, including the six new per-app usage aggregation/boundary/formatting tests. |
| `./gradlew --gradle-user-home .gradle-work lintDebug assembleDebug assembleDebugAndroidTest` | Passed | Lint completed with zero errors and 41 warnings; the debug APK and Android-test APK compiled. The Compose drawer test was compiled but not run because no connected device/emulator was used. |
| `./gradlew --gradle-user-home .gradle-work assembleRelease` | Passed | The minified and resource-shrunk unsigned release APK compiled with the new lifecycle dependency. Android's native-library stripping task emitted its existing non-fatal `libandroidx.graphics.path.so` packaging note. |
| `adb devices` | No attached devices | The drawer test and real Usage Access/provider behavior could not be executed in this workspace. |
| `git diff --check` | Passed | No whitespace errors were introduced. |

### Verification performed on 2026-09-01 for app limits

| Command/check | Result | Notes |
|---|---|---|
| `./gradlew --gradle-user-home .gradle-work testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest assembleRelease` | Passed | All 39 JVM tests passed. Lint completed with zero errors and 41 non-fatal warnings. Debug, Android-test, and minified/resource-shrunk unsigned release APKs assembled. |
| `adb devices` | No attached devices | Accessibility enablement, real supported-app view identifiers, Samsung Pop-up View layering, split-screen, rule enforcement, and the compiled device tests were not run. |
| `git diff --check` | Passed | No whitespace errors were introduced. |

### Verification performed on 2026-09-03 for App limits search

| Command/check | Result | Notes |
|---|---|---|
| `./gradlew --gradle-user-home .gradle-work testDebugUnitTest` | Passed | All 50 JVM tests passed, including four App limits search-filter tests. |
| `./gradlew --gradle-user-home .gradle-work lintDebug assembleDebug assembleDebugAndroidTest` | Passed | Lint, the debug APK, and Android-test APK compilation completed successfully. |
| `adb devices` | No attached devices | The search field, keyboard action, recreation behavior, and no-results card were not exercised on a device or emulator. |
| `git diff --check` | Passed | No whitespace errors were introduced. |

### Verification performed on 2026-09-03 for Brick Mode

| Command/check | Result | Notes |
|---|---|---|
| `./gradlew --gradle-user-home .gradle-work testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest` | Passed | All 63 JVM tests passed. Lint completed with zero errors and 41 pre-existing non-fatal warnings; the debug APK and Android-test APK compiled. |
| `adb devices` | No attached devices | Real accessibility enforcement, installed-app discovery, protected vendor apps, search/switch UI, and the compiled drawer test were not run on a device or emulator. |
| `git diff --check` | Passed | No whitespace errors were introduced. |

### Coverage gaps

The most important untested behavior is also the most failure-prone: total screen-time aggregation and boundary cases; configurable periodic triggering; foreground-service lifecycle/restart; overlay add/remove behavior; permission grant/revoke; real-device/vendor `UsageStatsManager` event completeness and label visibility; real YouTube/Instagram/Facebook/Snapchat/X accessibility-tree signals; Samsung Pop-up View and split-screen layer/bounds behavior; accessibility-service revocation; notification behavior; boot receiver decision logic; real SharedPreferences date rollover; calendar-provider failures; active modal/accessibility behavior; state synchronization between the activity and service; and actual system-picker/`ContentResolver` backup UI flows. App-time aggregation, blocking decisions/geometry, and backup schema/text behavior are unit-tested, but platform providers and compiled device tests still need device coverage.

## 16. Current implementation status

### Fully implemented in source

- Single activity with a hamburger drawer, Goals default page, App usage, Brick mode, and App limits secondary pages, Permissions bottom destination, and permission status refresh.
- Local per-app foreground-time graph and longest-first rows using the 3:00 AM boundary, explicit loading/empty/error states, and manual refresh.
- Local daily app-limit rules for launchable apps, focused-window accounting, supported YouTube/Instagram/Facebook/Snapchat/X section recognition, Instagram open-chat exemption, and higher-window region subtraction for blocking shields.
- Local Brick Mode with a searchable launchable-app allow-list, persisted optional deadline/live countdown, multiple enabled/disabled weekly schedules, protected reference apps/Home/Settings, and fail-open handling for background-only packages.
- Foreground overlay service, draggable bubble, active check-in, notification, explicit stop.
- Local goal editing, defaults, persistence, daily completion, undo/removal, and celebration UI.
- Manual goal-only JSON export and validated, confirmed replacement import through the system document picker.
- Optional calendar permission and live, read-only agenda rendering on Goals and active check-ins.
- Prior-active conditional restart after boot/package replacement.
- Debug/release compilation and basic project-specific unit/manifest tests.

“Fully implemented” here means a complete code path exists; it does not mean production-hardened or comprehensively tested.

### Partial/fragile functionality

- API 24-28 usage-access behavior has a compatible code path but has not been exercised on physical devices or emulators in this workspace.
- Calendar Provider behavior still requires physical-device coverage across vendors and permission revocation while an overlay is open.
- Service state is split between an in-memory StateFlow and persistent desired-start preference, with no OS-level service query.
- Release assembly works but produces an unsigned APK.

### Placeholders, hardcoded data, and disabled code

- Hardcoded default goals are user-visible seed data (`GoalSettings.kt:28-34`), not remote/mock API data.
- Much of the UI copy and spacing remains hardcoded in `MainActivity.kt` and the two overlay layouts; colors now use shared semantic Compose tokens or named XML resources.
- `backup_rules.xml`, `data_extraction_rules.xml`, `proguard-rules.pro`, and typography retain Android Studio template content. Android OS automatic backup remains disabled; this is separate from manual goal export.
- `bg_active.xml` and `bg_passive.xml` remain legacy drawable resources; the active/passive overlay layouts use the Soft Graphite palette directly through named color resources and `bg_overlay_bubble.xml`.
- Empty `app/src/debug/res/values/` exists but defines no debug override.
- No meaningful application code is commented out or disabled. No app-feature TODO/FIXME/HACK markers were found.

### Known behavioral issues supported by code

- Save/Start reconciles each goal draft against its saved baseline and the current preferences. Overlay deletions are applied without discarding unrelated draft additions or rewritten lines; duplicate removals are count-aware. The baseline survives activity recreation and resets after save/import. The editor can still show the old line until Save/Start.
- Older saved text can still contain a reserved `Calendar Today` section. It is no longer parsed into checklist rows; the Goals page exposes an explicit cleanup action because automatically deleting everything after that legacy marker could discard later manual edits.
- The first HUD Start of a usage day after at least one configured interval of usage still opens a check-in immediately; restarts within the same period resume the persisted bucket.
- Goal normalization can make visually different goals share one completion key.

## 17. Important files

| File | Responsibility | Why it matters | Interacts with |
|---|---|---|---|
| `settings.gradle.kts` | Project/module/repository configuration | Confirms one-module structure and project name | Root build, `:app`, version catalog |
| `gradle/libs.versions.toml` | Central dependency/plugin versions | Source of declared stack versions | Root/app Gradle files |
| `app/build.gradle.kts` | Android SDKs, IDs, variants, R8, dependencies | Governs compatibility and release output | Manifest, source sets, ProGuard |
| `app/src/main/AndroidManifest.xml` | Permissions/components/FGS type | Defines every platform capability and entry point | `MainActivity`, `OverlayService`, `BootReceiver` |
| `MainActivity.kt` | Compose setup UI and permission/service actions | Only activity and user configuration surface | Goal/calendar helpers, service/state store, Android Settings |
| `OverlayService.kt` | Foreground runtime and all HUD behavior | Core of the product; highest regression surface | XML overlays, usage/power services, goals, calendar, notification, activity |
| `CalendarAgenda.kt` | Calendar query/model/format and typed load result | Owns calendar query boundaries, formatting, and provider failure classification | Goals-page agenda, active agenda, calendar provider |
| `GoalBackup.kt` | Goal backup model, schema validation, JSON codec, and SAF stream handling | Enforces goal-only, all-or-nothing, versioned import/export | Main activity, calendar-section helper, `ContentResolver` |
| `GoalSettings.kt` | Goal defaults/model/parsing/storage/removal | Defines what counts as a displayed goal and identity normalization | Activity editor, overlay rows, completion store |
| `GoalCompletionStore.kt` | Date-scoped completion persistence | Controls daily done/undo behavior | Overlay goal interactions, `GoalMode`/normalization |
| `OverlayServiceState.kt` | In-process running state | Drives Start/Stop button | Activity and service lifecycle |
| `StartupPreferences.kt` | Persistent desired restart state | Controls boot behavior and explicit stop semantics | Activity, service, receiver |
| `BootReceiver.kt` | Boot/update restart gate | Background entry point with API compatibility issue | Startup preferences, permission checks, service |
| `res/layout/overlay_active.xml` | Full-screen overlay/modal/celebration structure | Most complex UI and accessibility surface | `OverlayService` view IDs/mutations |
| `res/layout/overlay_passive.xml` | Passive timer structure | Always-visible runtime UI | `OverlayService` |
| `ui/theme/Theme.kt` | Fixed Compose Material Soft Graphite scheme | Defines grayscale defaults used across Compose controls | `MainActivity`, color/type files |
| `ui/backup/GoalBackupPanel.kt` | Backup controls, status messages, and confirmation dialog | Owns the user-facing backup surface | `MainActivity`, string resources |
| `ui/navigation/TimeHudDrawerScaffold.kt` | Drawer and enum-backed page switching | Separates setup, usage, and permission concerns without a route dependency | `MainActivity`, Back handling |
| `ui/usage/` | Per-app usage aggregation, platform query, ViewModel, and Compose presentation | Owns the new chart/list feature and keeps provider work off the main thread | `UsageStatsManager`, `PackageManager`, Lifecycle ViewModel |
| `blocking/` | Brick Mode and app-limit rules, persistence, focus tracking, supported-app classification, accessibility service, and overlay geometry | Owns local enforcement and multi-window-aware blocking | Accessibility APIs, PackageManager, UsageStats seed, SharedPreferences, WindowManager |
| `ui/brick/` | Brick Mode switch, protected-app display, searchable allow-list, and Accessibility settings entry | Owns user configuration for whole-app allow-list enforcement | `BrickModeSettings`, `PackageManager`, Android Accessibility Settings |
| `ui/blocking/` | App-limit list, accessibility disclosure/status, and rule dialog | Owns user configuration for daily and supported section rules | `AppBlockSettings`, `AppUsageRepository`, Android Accessibility Settings |
| `ExampleUnitTest.kt` | Fifteen pure behavior tests | Covers live-agenda formatting, legacy calendar-text exclusion, goals, completion keys, bubble positioning, triggers, and service UI state | Calendar, goals, completion keys, overlay helpers, service UI state |
| `GoalBackupTest.kt` | Fourteen backup codec/text tests | Protects schema compatibility, special characters, exclusion, and error atomicity | `GoalBackup`, `CalendarGoalSection`, test-only `org.json` runtime |
| `AppUsageCalculatorTest.kt` | Six per-app usage tests | Protects interval aggregation, reset boundary, duplicate handling, and display formatting | `AppUsageCalculator`, duration helpers |
| `AppBlockingTest.kt` | Twelve pure app-blocking tests | Protects decision priority, all supported option/classifier mappings, limits, and pop-up region subtraction | `AppBlockDecisionEngine`, `AppSurfaceClassifier`, `VisibleRegionCalculator` |
| `AppBlockingScreenTest.kt` | Four pure App limits search tests | Protects blank-query ordering, app-name/package matching, and no-result filtering | `BlockableAppUi`, `filterBlockableApps` |
| `BrickModeTest.kt` / `BrickModeScreenTest.kt` | Brick Mode policy, timer, schedule, and search tests | Protects timed expiry, recurring/cross-midnight schedule windows, schedule codec/boundaries, duration/time validation, essential/chosen/background decisions, screenshot-name coverage, and name/package filtering | `BrickModeDecisionEngine`, `BrickModeTimer`, `BrickModeSchedulePolicy`, `BrickModeScheduleCodec`, `EssentialAppPolicy`, `filterBrickModeApps` |
| `ExampleInstrumentedTest.kt` | Package/manifest/bubble device tests | Basic Android component and overlay metadata coverage | Built manifest, Android package manager, overlay XML |
| `MainNavigationTest.kt` | Drawer Compose UI test | Checks that App usage, Brick mode, App limits, and Permissions are reachable | `MainActivity`, Compose test runtime |

Future work on screen-time behavior should read `OverlayService.kt`, `AndroidManifest.xml`, `MainActivity.kt`, and the overlay layouts together. Goal/calendar changes should also read all three preference/helper files because normalized strings are shared identifiers.

## 18. Risks and fragile areas

| Severity | Risk | Evidence and impact |
|---|---|---|
| **Medium** | API 24-28 permission fallback lacks device coverage | Both permission checks use the compatible `checkOpNoThrow()` path below API 29, but this branch has only static/lint verification in this workspace. |
| **High** | Selective app recognition and Samsung window layering need device validation | YouTube, Instagram, Facebook, Snapchat, and X view identifiers/content descriptions plus Samsung AccessibilityWindowInfo layers can change by app, language, One UI, and Android version. Facebook Reels also uses the viewer's comment prompt with an audio or Follow label when the Reels tab is absent. Pure classification and geometry tests cannot prove live section recognition or pop-up z-order. |
| **High** | No production signing/release process | Release APK is unsigned; no keystore indirection, CI, store configuration, or release checklist exists. Production delivery is not reproducible. |
| **Low** | Period-wide usage query cost | Queries still scan the day, but run off the UI thread with serial polling. Very large histories can delay the next timer refresh. |
| **High** | Sensitive platform capabilities lack production/privacy hardening | Always-on-top UI, usage history, calendar data, boot restart, and special-use foreground service have no onboarding rationale, privacy policy/store declaration, or denial/revocation recovery in repo. This is a policy and trust risk. |
| **Medium** | Platform startup still needs device validation | HUD window attach/update failures now dispose overlays, clear active state and stop the service. Android foreground-service startup restrictions and vendor behavior still need device validation. |
| **Medium** | Platform screen-history completeness | Pure aggregation has regression coverage, but period-start state remains inferred from available events and empty-history power state. OEM history omissions cannot be reconstructed reliably. |
| **Low** | Goal editor refresh is deferred | Save/Start now reconciles overlay removals with draft edits. The editor does not live-refresh when an overlay removes a goal. |
| **Medium** | Non-goal local data can be lost | Manual JSON backup now protects goal text when the user exports it, but `allowBackup=false` and no automatic backup/sync mean completion/startup state and unexported changes are still lost on uninstall/clear-data by design. |
| **Medium** | Compose dependency alignment is surprising | BOM `2024.09.00` constrains UI `1.7.0`, but resolved UI is `1.9.2` while Material 3 is `1.3.0`. Builds pass, but future dependency changes can expose binary/UI incompatibility. |
| **Medium** | Active overlay accessibility/responsiveness | Non-focusable full-screen window, fixed 74sp timer/top content, untranslated hardcoded strings, left/right layout attributes, and lint keyboard warning can break large-font, keyboard/switch, RTL, or small-screen use. |
| **Medium** | Automatic full-screen interruption has weak escape behavior | It covers all apps and intercepts touches, while close is disabled for five seconds and normal Back is not owned by the overlay window. Bubble-opened check-ins can close immediately, but an automatic-flow UI regression can still trap input until the service is stopped externally. |
| **Low** | Legacy calendar-text cleanup is intentionally manual | Old versions may have persisted a `Calendar Today` section. It is hidden from checklist parsing, but removing it from the editable text requires an explicit action and Save so possible later manual text is not deleted silently. |
| **Low** | Goal identity collisions | Normalization strips punctuation/diacritics and truncates display to eight rows, so distinct goals can share completion state or disappear from overlay without warning. |
| **Low** | Theme definitions can drift | Compose and platform overlays share the Soft Graphite roles but define their values in Kotlin and XML separately; future palette changes must keep both definitions aligned. |
| **Low** | No crash/analytics diagnostics | Runtime failures are mostly invisible beyond a `TimeHUD` debug log message; production diagnosis would be difficult. |

No exposed credential was found. The main security concern is privileged local capability and data handling, not leaked secrets.

## 19. Rules for future changes

These rules reflect the existing small architecture while addressing its actual boundaries:

1. Do not describe the current app as MVVM/Clean Architecture. Preserve the simple single-module structure for small changes; introduce layers only when a real second data source/screen warrants them.
2. Keep platform-heavy overlay/usage logic out of composables. `MainActivity` should coordinate UI; `OverlayService` and focused helpers should own platform calls.
3. Treat `OverlayService` as a high-risk runtime component. Preserve foreground startup timing, passive/active view cleanup, `START_STICKY` intent, boot preference semantics, and configurable periodic bucket behavior unless a change explicitly redesigns them.
4. Fix and test API-level branching whenever adding platform APIs. Every call must be valid from min SDK 24 or the min SDK must be deliberately changed in a separate approved change.
5. For new Compose screens, create a `ui/<feature>/` package instead of making `MainActivity.kt` larger. There is currently no router; add a navigation dependency/graph only when a second true in-app destination exists, centralize route names/arguments, and test launch/back behavior.
6. There are no ViewModels today. For new screen state that must survive recreation or perform async work, use an AndroidX `ViewModel` with an immutable state data class and `StateFlow`; do not add more process-global mutable UI singletons.
7. Keep one authoritative source for editable goal state. Preference changes made from the service must be observable or explicitly reloaded before the activity saves.
8. Keep pure transformations (`GoalText`, calendar formatting, time aggregation) separated and unit-testable. Move screen-time aggregation out of the service before materially changing it.
9. Do not perform provider/history queries on the main thread. Use lifecycle-aware coroutines or a dedicated worker context and return explicit loading/success/error state where UI waits.
10. Do not silently turn provider errors into “empty” unless that distinction is intentionally unimportant. Show actionable permission/service errors in the setup UI and keep logs free of private calendar/goal text.
11. There is no DI framework. Prefer constructor/function parameters and small interfaces for new helpers. Do not add a DI framework solely for one dependency; if the dependency graph grows, adopt one in an explicit architectural change.
12. There are no repositories today. If adding an API or database, put it behind a repository interface rather than calling it from Compose or `OverlayService`.
13. Add new API calls through a single configured client, map transport DTOs to app models, model failures, and add repository tests. Put non-secret URLs in variant-aware Gradle/BuildConfig configuration and secrets in uncommitted local/CI secret stores. Never put credentials in Kotlin, XML resources, `gradle.properties`, `local.properties`, or signing blocks.
14. Centralize user-visible strings, colors, spacing, and accessibility semantics. Test large font, TalkBack/keyboard, RTL, small screens, light/dark mode, and overlay insets.
15. Add every new permission to a documented grant/deny/revoke flow; manifest declaration alone is insufficient.
16. Add unit tests for new pure logic, device/UI tests for manifest/permission/navigation/overlay behavior, and regression tests for screen-time boundaries and persistence migration.
17. Before committing, run at minimum `testDebugUnitTest`, `lintDebug`, `assembleDebug`, `bundleRelease`, and `assembleDebugAndroidTest`; run `connectedDebugAndroidTest` on attached API 24/28/29+ devices where available.
18. Keep release signing values outside source control and document the secure CI/release path before store distribution.
19. Preserve goal-backup identifier `timehud-goals` and schema version `1`. Add a new schema version and backward-compatible parser deliberately; never add completion, calendar, service, permission, usage, device, or unrelated configuration data to this goal-only format.

## 20. Recommended next steps

Do not treat this list as work already completed.

### Critical fixes

1. Exercise the guarded usage-access check on API 24/28/29+ devices and add regression coverage for both platform branches.
2. Device-test the worker-based screen-time queries, including 3:00 AM, missing history, restart and bucket boundaries. Pure transition aggregation is covered by JVM regressions.
3. Catch overlay/service permission failures and provide a recovery path when special access is revoked while running.
4. Define a production signing and secret-management process; do not distribute unsigned release artifacts.

### Important improvements

1. Establish one observable goal source so service removals and activity edits cannot overwrite each other.
2. Add device/Compose coverage for the separated calendar agenda states, including grant, denial, revocation, empty calendars, provider failure, Refresh, and legacy-text cleanup.
3. Align the Compose BOM/direct dependencies intentionally and document why versions differ.
4. Add clear first-run disclosure/privacy documentation for usage, overlay, calendar, boot, and foreground-service behavior.

### Testing improvements

1. Unit-test extracted screen-time aggregation and trigger logic.
2. Add SharedPreferences tests for save/remove, date rollover, duplicate normalized goals, and startup intent.
3. Add instrumented tests for grant/deny/revoke, boot receiver gating, notification channel, and service lifecycle.
4. Add Compose UI tests for enablement, save/import status, recreation, and Start/Stop state.
5. Add overlay UI/accessibility tests across API levels, font scales, screen sizes, and RTL.
6. Add CI that runs unit tests, lint, debug/release assembly, and instrumented tests where an emulator is available.

### User-experience improvements

1. Explain the 3:00 AM reset and configurable interruption behavior in-app.
2. Let users configure the reset boundary or temporarily pause the HUD, if product intent supports it.
3. Provide explicit save/validation feedback and warn when more than eight goals will be hidden.
4. Make the active overlay safely dismissible through accessible Back/keyboard/switch controls while preserving the intended check-in.
5. Extract/localize remaining strings and dimensions, then add screenshot coverage for the fixed Soft Graphite theme across representative screens and font scales.

### Production-readiness tasks

1. Add signed AAB generation, secure CI variables, versioning, release notes, and rollback/checklist documentation.
2. Review Play policy eligibility for overlay, usage access, calendar, boot restart, notification, and `specialUse` foreground-service declarations.
3. Add a privacy policy/data-retention explanation, even though data is local-only.
4. Add opt-in diagnostics or privacy-preserving crash reporting if appropriate.
5. Test target SDK 36 behavior on real devices from multiple vendors, including boot, battery restrictions, force-stop, permission revocation, and long-running service behavior.

### Optional future enhancements

1. Structured goals with stable IDs instead of normalized text keys.
2. Automatic midnight refresh while the Goals activity remains continuously open; current data refreshes on resume, manual Refresh, and each overlay opening.
3. Optional encryption or broader settings backup only if separately designed; the current manual format intentionally contains goals only.
4. Configurable overlay position, size, colors, quiet periods, and reminder interval.
5. Cloud sync/accounts only if explicitly designed later; none exists now, and adding it would require a new security, privacy, auth, offline, and migration architecture.


### App usage runtime verification (2026-10-11)

The restored period selector initially crashed on entry with `NoSuchMethodError` for `FlowLayoutKt.FlowRow`; this was reproduced by both navigation instrumentation tests on a temporary Android 16 emulator. A standard button/dropdown replaced the experimental wrapping layout without changing dependency versions. `AppUsageDataTest` grants Usage Access only in the test device and covers successful history loading, refresh, period selection, and activity recreation. Navigation tests use unique page descriptions where the toolbar shares the page title. The existing active-overlay test now inflates its views on the main thread, matching service execution, to avoid an animator Looper-thread failure in the test harness.

Verification: `testDebugUnitTest` (126 tests), `lintDebug`, `assembleDebug`, `assembleDebugAndroidTest`, and `connectedDebugAndroidTest` (7 tests) passed. No physical Samsung run was available; Android-provider completeness, Samsung app icons, multi-window totals, and Android 7–8 weekly-summary fallback still require device checks.

### X video-feed blocking (2026-10-13)

- X now offers separate Explore and **Block video feed** controls in App limits. The video-feed rule is off by default and persists as `VIDEO_FEED` in the existing blocked-surface string set; older Explore-only rules stay unchanged.
- Classification requires the exact normalized `VideoTab` view identifier (bare Compose tag or X-qualified resource ID) inside `com.twitter.android`, with priority over underlying Explore signals. Like/Share/Follow labels and generic video-tab buttons do not qualify. The existing accessibility inspector already normalizes and reads view identifiers.
- The observed X 12.33.1 Samsung flow enters this swipeable player when a timeline video is opened full screen, retains the marker across a swipe, and removes it on Back. The UI explains that full-screen entry is blocked while inline timeline playback remains available. Other X versions/entry points depend on exposing the same marker; unknown screens fail open. No new permissions, content logging, or persistence files are added.
- Verification: `./gradlew --gradle-user-home .gradle-work testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest` passed (136 JVM tests, zero failures). The complete instrumentation suite passed explicitly on the Android 16 emulator using `adb -s emulator-5554 shell am instrument -w com.boringutils.timehud.test/androidx.test.runner.AndroidJUnitRunner` (9 tests, including two new X dialog/persistence tests). X itself could not run in that emulator because its ARM64 library loader searched x86_64 APK paths for `libyoga.so`; this did not prevent testing TimeHUD's UI.
- Physical Samsung SM-S721W with X 12.33.1: existing Explore setting remained selected and video-feed blocking initially remained off. After enabling the new rule, profile inline playback stayed available; opening the video full screen displayed the real accessibility-service blocker. Back removed the blocker and returned to the profile; reopening restored it; immediate Close returned to Home. A full-screen profile photo remained available. These are observed device checks, not merely APK-delivery evidence. No claim is made for untested live streams or all future X interfaces.

### X Explore selected-tab fix (2026-10-13)

- Live inspection of X 12.33.1 on Samsung found that Explore exposes selection on an unlabeled, focusable Compose parent and the navigation description on an unselected child. The previous inspector therefore missed Explore despite the rule being enabled.
- For X only, the inspector now adds the exact `Explore`/`Search and explore` content description to selected navigation signals when a selected, unlabeled, non-editable, non-scrollable focusable ancestor exists within two parent levels. It does not propagate arbitrary descendant text or alter the other app inspectors. VideoTab retains classification priority for the immersive video feed.
- `AppWindowInspectorTest` exercises real Android accessibility trees for selected and unselected navigation groups, ordinary post text, and package scoping. Required unit/lint/debug/instrumentation-build checks passed; 136 JVM tests and the complete 12-test Android 16 instrumentation suite passed using the commands recorded above.
- The updated debug APK was installed over the Samsung debug app without clearing data. A fresh Home-to-Explore transition displayed the full accessibility-rule blocker with grace controls; X Home remained available, and Back from Explore cleared the blocker and returned to X Home. App-limit preferences were unchanged by this update. Other X versions remain dependent on the navigation signals they expose.

### Snapchat section controls

Snapchat exposes independent Spotlight, Discover, and Stories switches under App limits. Selected English navigation labels take precedence over stale content containers. Unselected tab identifiers and ordinary text alone do not identify an active section. Discover uses its own `DISCOVER` surface and block reason. On first load, existing Snapchat Stories rules retain their previous Discover coverage by adding Discover and persisting the `snapchat_discover_separated` marker in `timehud_app_blocking`; subsequent saves keep all switches independent. New Snapchat rules start with each section off. No new permissions are required. Live recognition remains dependent on Snapchat exposing supported accessibility signals; other Snapchat versions need separate validation.

The Stories/Discover browsing page remains fully available. Discover blocking now starts only when a Discover post opens: a specific Discover viewer identifier, or the generic `opera_viewer` plus its publisher control, identifies an open post. On the tested Snapchat version, Friends-row recommendations expose a `from Quick Add` marker in the fixed `chrome_subtitle` navigation control; that marker, a story-reply view identifier, or an editable reply control takes priority and classifies the viewer as Stories instead of Discover. Snapchat inspection ignores invisible and off-screen nodes so closed viewers and stale Friends subtitles cannot classify the current page. Only the marker boolean is retained; no surrounding identity is stored or logged. Generic `opera_viewer` alone fails open. Spotlight still uses its independent viewer/container signals.

The previous Discover-region shield has been removed. Blocked Discover posts use the existing full-window check-in. Closing/backing out of the viewer restores the unobstructed browsing page. Navigation markers are English and app-version-dependent; unknown story variants require separate verification.

Device verification on November 18, 2026 confirmed the new post-only behavior on Samsung SM-S721W: the Stories/Discover page had no app-control shield, an opened Discover post received the full shield, Back removed it, a Friends-row story remained available, and Spotlight retained its independent block. Close returned to the device's configured Home launcher. 144 JVM tests, lint, debug/test-APK builds passed; eight relevant ADB-run UI/accessibility/manifest tests also passed. The normal HUD was paused only for the direct checks to prevent its periodic check-in from intercepting test taps, then restarted. Both requested Snapchat rules remain enabled, Stories remains off, and the original two-minute screen timeout was restored. Device evidence is kept outside Git in the workspace verification/snapchat-post-blocking directory.

### App-control overlays and screen locking

The accessibility service removes blocking overlays and the grace countdown immediately on SCREEN_OFF. Every window evaluation checks both PowerManager.isInteractive and KeyguardManager.isKeyguardLocked before inspecting windows and again before rendering, so keyguard/system-panel events cannot resurrect a remembered blocker on the lock screen. Screen suspension flushes focused usage and clears remembered windows, without altering rules, grace deadlines, or restriction schedules. SCREEN_ON and USER_PRESENT trigger fresh evaluation; a still-blocked app or section is blocked again after unlock. The receiver is registered once per service connection and unregistered on destruction using the existing AndroidX compatibility API, with no manifest or permission changes.

Lock-screen regression verification on November 18, 2026: before the fix, the connected Samsung retained the accessibility blocker while Dozing and after waking to a showing, input-restricted keyguard. With the fix installed, the blocker was removed on SCREEN_OFF, stayed absent while off and on locked wake (including delayed evaluations), and resumed on the still-open Snapchat section after authenticated unlock. Reconnecting the service while locked also left the lock screen clear. 145 JVM tests, lint, debug/test-APK assembly, and four device manifest/overlay tests passed. The user's HUD, original accessibility-service list, and timeout were restored/preserved; no app-limit rules changed. Device evidence is local under verification/lock-screen-blocking.

### Instagram inbox and Stories correction (November 18, 2026)

The existing Allow Messages preference now exempts both Instagram’s inbox and open chats from app-limit section/daily-limit decisions, allowing recipient selection. Turning it off retains daily-limit enforcement. Usage restrictions still apply first. The setting label and summary explicitly mention inbox and chats.

Live inspection on Samsung found that Instagram Stories use `reel_viewer_root` and expose `message_composer_container` for story replies. The former classifier missed that viewer and treated the reply composer as an exempt chat. Stories now recognize that root (plus the existing story viewer identifiers) before Messages/tab/composer signals. The story tray itself remains available; opened Stories receive the configured Stories block. Unselected `search_tab`/`explore_tab` buttons no longer classify Home or the inbox as Explore; selected Explore navigation and active grids/feeds still qualify. No new permissions or persistence keys. Instagram versions exposing different viewer markers still need validation.

Verification: `./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest` passed (148 JVM tests, zero failures). `adb shell am instrument -w -e class com.boringutils.timehud.blocking.AppWindowInspectorTest com.boringutils.timehud.test/androidx.test.runner.AndroidJUnitRunner` passed all three inspector tests on the connected Samsung. The updated debug APK was installed without clearing data. With grace ended temporarily and the regular HUD paused, a fresh story entry produced a full-window accessibility shield; after exiting, the settled Home screen cleared it, and the Messages inbox exposed its inbox marker with no accessibility shield. Short viewer transitions required waiting for settled state. The original accessibility-service list and exact saved grace state were restored, and the normal HUD was confirmed foreground again. App-limit rules were checked unchanged. No messages were sent. No claim is made for all Instagram story variants or future versions.

Follow-up: the user reproduced an inbox shield after the first correction. The visible inbox used singular `Message` for its selected direct tab. Instagram inspection now applies the existing Snapchat visible/on-screen-node filter so retained hidden viewers or selected tabs cannot classify the current inbox, and recognizes the singular navigation label. A device regression constructs an inbox with hidden story navigation and verifies both inbox classification and the Messages exemption. Initial live success above was insufficient to establish reliability after later navigation; this follow-up supersedes that conclusion.

Follow-up verification: all 148 JVM tests, lint, debug APK and test APK assembly passed again with the same Gradle command. All four `AppWindowInspectorTest` device tests passed, including the new hidden-story case. After reconnecting the service, direct window inspection (without UI automation dumping) showed no shield on the inbox, a full shield after fresh story entry, no shield after Back, and no shield after reopening Messages. The normal HUD was restarted under the app identity; grace and rule preferences were not modified in this follow-up.


### Experimental Instagram browser blocking (November 18, 2026)

Instagram's App limits dialog has an off-by-default **Test Instagram blocking in browsers** switch. It persists as `instagram_browser_test` in the existing `timehud_app_blocking` preferences; a browser-only rule counts as configured, and removing the Instagram rule removes the switch. Existing native app settings remain independent. The prototype supports only Chrome (`com.android.chrome`), Brave (`com.brave.browser`), and Firefox (`org.mozilla.firefox`). It blocks recognized Instagram Home feed, Reels, Explore, and Stories while allowing inbox and individual conversations. Other Instagram routes and unrecognized screens fail open; this is not a comprehensive website blocker.

`BrowserInstagramInspector` scans visible on-screen nodes within a bounded traversal, parses only each supported browser's address field, and retains only section categories, fixed interface labels, composer presence, and webpage bounds. It does not retain URLs, account/thread identifiers, message bodies, drafts, captions, or arbitrary post text. Address editing stays available. A clearly unrelated address takes priority over Instagram-like page controls. `BrowserInstagramClassifier` recognizes route boundaries and combines fixed controls for page recognition; a story viewer takes priority over an underlying conversation and its reply composer. Address-less detection is limited: a branded feed with sufficient visible controls can qualify, but missing controls/URLs may allow a screen. It does not reuse a previous site's URL to guess the current site.

Browser shields cover the exposed webpage rectangle instead of the whole browser, preserving its address bar. Existing whole-browser daily limits and usage restrictions retain priority; shared grace applies normally. No permissions, components, SDKs, dependencies, signing, or release versions changed. Native Instagram classifier corrections already present in the working tree were preserved.

Manual Samsung SM-S721W checks showed the real service's accessibility shield on feed, Reels, and a previously inspected story URL in all three browsers, no shield on each inbox and an opened conversation, and no shield on an unrelated Chrome page. Chrome address-bar navigation from a blocked feed to inbox cleared the shield. Firefox story blocking used its route despite missing webpage controls. Explore has classifier coverage but was not separately verified live. This does not establish all future Instagram variants, hidden-toolbar behavior, embedded WebViews, desktop mode, other browser packages, rapid transitions, or zero-delay enforcement. See `../../verification/instagram-browser-test/VERIFICATION.md` for checks and commands.


### Native Instagram Home feed blocking (November 18, 2026)

Instagram's App limits dialog now has a separate **Block Home feed** switch. It defaults off and persists as `HOME_FEED` in the existing `blocked_surfaces:com.instagram.android` set. No existing settings are migrated or enabled automatically. Stories, Reels, Explore, Allow Messages, browser testing, daily limits, usage restrictions, and shared grace remain independent.

Live inspection of the connected Samsung SM-S721W found that Home's `feed_tab` container is unselected while its child `tab_icon` is selected. The icon remains selected after scrolling. `AppWindowInspector` maps selection only from fixed Instagram navigation IDs, including selected icon children, and continues filtering invisible/off-screen nodes. The native classifier requires selected Home navigation plus visible feed markers (`main_feed_action_bar`, `reels_tray_container`, or `sticky_header_list` together with `row_feed_` content). A tab button alone is insufficient. Stories and actively selected Reels, Explore, and Messages retain priority; Home beats stale viewer/inbox IDs when its feed is current. Home navigation without feed content remains unclassified, avoiding a blanket block of profiles/posts retaining that navigation.

For native Instagram Home feed and Reels section blocks, the shield stops at the visible `tab_bar` top (clamped to the app window), keeping bottom navigation usable. Reels opened from a post without visible navigation use the full app-window shield. Usage restrictions and daily limits retain their existing whole-window behavior. Browser behavior is unchanged. No new permissions, components, dependencies, signing, SDK, or release-version changes.

A live video feed exposed evaluation starvation: the previous trailing debounce repeatedly moved the pending callback later for each content event. `WindowEvaluationSchedule` now keeps the earliest pending deadline, allows urgent boundaries to advance it, and clears it on evaluation or screen suspension. This applies to the existing accessibility evaluation loop; it prevents continuous feed updates from indefinitely postponing enforcement. Three pure scheduler regressions cover event floods, urgent deadlines, and suspension.

Verification: 165 JVM tests, lint, debug APK and test APK assembly passed using `./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest --offline`. Ten device tests passed across `AppWindowInspectorTest`, `InstagramHomeFeedRuleTest`, and `BrowserInstagramDeviceTest`. The explicit manual `InstagramHomeFeedLiveTest` passed on the real Home screen and reported only fixed markers and geometry. The first version of a new fixture incorrectly used resource-ID lookup for a synthetic delegate ID; the fixture was corrected to measure its actual view, and the final tests passed.

The final debug build was installed without clearing data. Repeated real-service checks showed a shield over Home, no shield on settled Messages inboxes or Profile, and existing shields on Explore and Reels. Home's shield ended above bottom navigation. Short transitions can temporarily retain the previous shield; checks used settled screens and do not establish zero-delay enforcement. The Home option was enabled for the requested use on this phone. Preference readback confirmed the only app-rule change was adding `HOME_FEED`; grace and the full enabled-service list matched their snapshots. The normal HUD and original two-minute screen timeout were restored. UI Automator/instrumentation can disrupt the app's service binding, so final enforcement checks used the rebound real service, direct window records, and temporary screenshots, without UI Automator running. No messages, likes, or reactions were sent. See `../../verification/instagram-home-feed/VERIFICATION.md` for evidence and limitations.

### YouTube comments panel recognition (November 19, 2026)

Live inspection on Samsung SM-S721W found that the installed YouTube comments sheet uses the generic `modern_title` within `panel_header`, rather than the older comments-specific identifiers. The inspector now sets a fixed boolean when a visible on-screen `modern_title` says exactly Comments or Replies and has a visible `panel_header` ancestor within eight parents. The classifier uses this signal for the existing COMMENTS rule. Ordinary preview cards, unrelated panel titles, and video titles alone cannot supply this signal. YouTube inspection now ignores invisible/off-screen nodes so retained closed-panel markers do not block playback. Existing PiP priority and Shorts/search rules remain in place. No settings migration or new permissions are needed. Recognition depends on the supported English accessibility markers and requires validation after YouTube UI changes.

Verification: 166 JVM tests, lint (no errors), debug/test APK assembly, and all ten AppWindowInspectorTest device tests passed. Installed with data retained. Real-service checks confirmed Comments on/off independence, repeat blocking, Back clearing the shield, Close returning Home, normal playback/Home availability, and continued Shorts/search/PiP blocking. Original rules, grace/startup state, service list, timeout, and foreground HUD were restored. See `../../verification/youtube-comments-fix/VERIFICATION.md`. Facebook failures from the preceding audit remain outside this change.

### Facebook native section recognition (November 19, 2026)

Facebook's inspected Android UI hides resource names and exposes selected navigation as `android.app.ActionBar$Tab` with descriptions such as `Reels, tab 2 of 6` and `Marketplace, tab 4 of 6`. The inspector maps only selected, clickable native tabs to the existing canonical section labels. Unselected tabs and selected ordinary post text do not qualify. Facebook/Facebook Lite inspection now excludes invisible/off-screen nodes, matching the existing YouTube/Instagram/Snapchat visibility filtering.

An open Facebook Story is recognized from a visible clickable Button with the fixed `Send message, reply to …'s story` description template. Some inspected viewers omit Share Story, so that control is not required. Only a marker boolean is used; the recipient-bearing description is excluded from returned labels. A story card, a share control alone, ordinary text, or a hidden reply cannot supply the new viewer signal. Stories keep priority over retained navigation and continue using their independent existing rule. No new permissions, preference migrations, or dependencies are introduced. Detection remains dependent on supported English accessibility controls; Facebook Lite requires separate live verification.

Verification: 167 JVM tests, lint (no errors), debug/test APK builds, and 14 device inspector tests passed. On Samsung SM-S721W/Android 17 with Facebook 587.0.0.39.55, the real service blocked Reels, Marketplace, and fresh Stories; Back cleared Story blocking, Home previews stayed available, Stories worked independently while Reels/Marketplace were off, and Close returned Home. The updated APK was installed without clearing data. Original app rules, grace/startup state, service list, timeout, and foreground HUD were restored and checked. See `../../verification/facebook-sections-fix/VERIFICATION.md`. This does not establish every entry path or Story variant; variants without the supported reply control can fail open. Facebook Lite is not installed and remains unverified live.

### Navigation apps always available in usage restrictions

The 14 explicit navigation packages in DrivingAppPolicy.knownNavigationPackages are protected by EssentialAppPolicy. Restricted Mode and Brick Mode, including scheduled sessions, always allow these installed apps without consuming chosen-app slots. The same package set is shared with periodic check-in suppression. Separately configured App limits continue to apply.

### Facebook browser blocking toggle (November 23, 2026)

Facebook's App limits dialog has one **Block Facebook in browsers** toggle. When enabled, Chrome, Brave, and Firefox use the same `blockedSurfaces` selection as native Facebook (Home feed, Stories, Reels, and Marketplace), with no duplicate browser section switches. It persists as `facebook_browser_enabled` in `timehud_app_blocking`; absent settings default off. The earlier `facebook_browser_surfaces` set is accepted as an enabled toggle when nonempty, without changing native choices; saving the rule writes the boolean and removes that legacy set. An explicitly saved off toggle wins over legacy data. Removing the Facebook rule removes both keys. The toggle is configured under the main Facebook package, not Facebook Lite. Instagram's existing browser prototype and native section options were not changed. This supersedes the separate browser section editor initially implemented earlier on November 23.

`BrowserFacebookInspector` parses the supported browsers' current address field into a section category, retaining no URL, object/account identifier, draft, post, comment, or caption. It collects only fixed navigation/control markers and fixed Facebook/Marketplace/Comments page titles within a bounded tree traversal. Chrome/Brave expose selected navigation descriptions such as `reels, 4 of 6`; changing notification counts are normalized, and unselected previews do not select a section. Retained zero-height selected navigation can supply a category, but does not establish site identity on its own. Firefox's sparse web trees use the current address description and fixed page title. Address editing and explicitly unrelated addresses take priority and remain available. Explicit other Facebook routes, such as profiles, photos, search, and messages, beat stale section navigation.

The classifier recognizes `/reel/[id]`, `/reels`, `/marketplace` and descendants, and actual `/stories/[...]` viewer routes. The base Facebook address requires selected navigation or a fixed Facebook page title to identify Home feed. Generic Comments views are allowed rather than treated as Feed or guessed to belong to a previous Reel. Story viewer controls take priority over underlying feed navigation. Unknown pages fail open. No previous URL or site is cached: with a hidden address bar and insufficient current site markers, detection can be unavailable. This avoids applying a stale Facebook rule to another tab/site. Other browser packages, languages, desktop layouts, and future Facebook versions require separate validation.

Browser section decisions run below whole-browser daily limits and Restricted/Brick Mode, through the existing shared grace policy and multi-window overlay geometry. Browser shields cover only the webpage area; current visible Facebook top navigation is excluded when semantic nodes expose its bounds, and the browser toolbar remains usable. Firefox cannot preserve Facebook navigation whose geometry is absent from its accessibility tree, but its browser address bar remains available. Screen-off/keyguard suspension and higher-window occlusion use the unchanged service policy. No permissions, SDKs, dependencies, manifests, signing, or release-version changes were introduced.

Verification on the connected Samsung SM-S721W: `./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest --offline` passed with 178 JVM tests and no lint errors; five Facebook/Instagram browser device tests passed. The debug APK was installed with data retained. Rebound real-service checks showed Home feed, actual Reels, Marketplace, and Story shields in Chrome, Brave and Firefox private tabs; section-off checks remained available. A Firefox Reel's normal grace button released its shield, and an unrelated Firefox site cleared Story blocking. A preliminary direct Firefox `/reels/`/inspection transition did not show a shield; actual `/reel/[id]` viewing passed after rebinding, so direct-endpoint/zero-delay behavior is not established. Current UI selection was verified with screenshots. The user requested matching native Facebook rules: browser Reels/Stories were left on and Feed/Marketplace off. Original rule keys, grace, enabled-service list, timeout and HUD startup state were restored/preserved; the normal HUD was confirmed foreground again. See `../../verification/facebook-browser-blocking/VERIFICATION.md` for evidence, inspection failures, excluded captures and remaining limits.


The single-toggle correction is verified separately in `../../verification/facebook-browser-toggle/VERIFICATION.md`. The earlier four-switch screenshots and verification describe the superseded editor; the route inspector and webpage shield behavior remain shared with that implementation.


### Shared Facebook Home feed rule (November 23, 2026)

Facebook/Facebook Lite now expose **Block Home feed** in the existing native section list. It stores `HOME_FEED` in the same `blocked_surfaces:<package>` set, defaults off, and needs no preference migration. The single **Block Facebook in browsers** toggle applies the main Facebook rule's current selection, including Home feed, in Chrome, Brave and Firefox. There is no separate browser Home setting.

Native Home detection requires a visible, clickable selected `android.app.ActionBar$Tab` with the fixed Home navigation label, a visible clickable `android.view.View` described exactly as Facebook logo, and a visible clickable Search Facebook Button (or `Search`; see November 25 below). The inspector returns a fixed Home boolean and geometry; a selected post, unselected Home tab, hidden toolbar, or profile/detail without that toolbar cannot identify Home. An actual Story viewer and actively selected Reels/Marketplace retain priority. A verified Home beats stale Reels/Marketplace content IDs. Native Home shields stop below the Facebook-logo toolbar and above visible native section tabs, leaving Search/Menu and bottom navigation available; daily-limit and usage-restriction decisions keep their existing whole-window priority.

Live inspection of the installed Facebook showed the selected Home tab and toolbar at the top of the feed, but scrolling hid those controls. Detection intentionally fails open when these markers are absent rather than guessing from post content or generic Home text. Enabling a rule on an already-scrolled unknown feed may require returning to its visible Home navigation. Browser classification retains its existing route/selected-navigation behavior and hidden-address-bar limitations. Facebook Lite is not installed on the test phone; its matching marker support remains unverified live. No new permissions, manifests, dependencies, SDKs, or release-version changes.

Verification for shared Facebook Home: 180 JVM tests, lint, debug APK and Android-test APK builds passed; 11 native/browser regression device tests plus one opt-in live native Home classifier test passed. Real-service checks confirmed native Home blocking with toolbar/bottom tabs preserved, Reels/Marketplace/Search available under Home-only rules, and Home blocking in Chrome, Brave and Firefox private tabs. Turning Home off cleared native and Firefox Home shields. One preliminary Search-return check was still on Search after keyboard dismissal; the verified return and live Home probe subsequently passed. The installed phone now has Home/Stories/Reels on, Marketplace off, and the existing single browser toggle on. Other rules, grace, services and timeout were checked preserved, and the HUD was confirmed foreground again. Evidence and limits: `../../verification/facebook-home-feed/VERIFICATION.md`.

### Facebook Home search label and hidden-bar fallback (November 25, 2026)

Facebook 588.0.0.42.55 labels the Home toolbar search button `Search` rather than `Search Facebook`, so the toolbar check above never matched and native Home blocking failed open. `isFacebookToolbarSearchDescription` accepts both exact labels; Home still also requires the selected Home tab and the Facebook logo.

Scrolling Home hides both the toolbar and the bottom tabs, which previously left an already-scrolled feed unblocked (for example after a grace period ends mid-scroll). This supersedes the fail-open note above for that case. A visible `Story tray` description or a visible clickable `Hide post` Button is reported as `facebookFeedControlsVisible`, and any visible `ActionBar$Tab` as `facebookTabBarVisible`. The service's `FacebookHomeMemory` treats feed controls as Home only when there is no visible tab and Home was last confirmed by the toolbar rule in the same window. It forgets Home when any tab is visible without that toolbar (Facebook's menu, the Groups tabs, other main tabs), on another window, or when window state is cleared. A frame without feed controls is not blocked but keeps the memory. Live testing showed the Groups feed also hides its bars and shows `Hide post`, so a stateless fallback wrongly blocked it; Groups is reached through the menu or its own tabs, which reset the memory. Only fixed booleans and a window id are retained, never post or author text. Without the toolbar, the shield covers the whole Facebook window, and Close still returns to Android Home.

Verification: `testDebugUnitTest`, `lintDebug`, `assembleDebug` and `assembleDebugAndroidTest` passed; the 6 `FacebookInspectorTest` device tests passed via `am instrument` on the SM-S721W. A live check before the fallback confirmed the `Search` fix blocked Home with tabs visible, left Reels and Profile available, and Close returned Home. Running `connectedDebugAndroidTest` uninstalls the app and clears its rules and permissions, so prefer `installDebug installDebugAndroidTest` plus `adb shell am instrument` on a personal device.


### Play update 1.8 preparation (November 28, 2026)

Version 1.8 uses code 11, incremented from the checkout's code 10. This is a local candidate, not evidence that code 11 is unused in Play Console or that a release has been uploaded. The application ID, SDK levels, dependencies, permissions, preference keys, and runtime code are unchanged by this release preparation. Existing settings should be retained by an in-place update signed with the matching installed certificate; this must be tested without uninstalling or clearing data.

Release gates:

1. Run `./gradlew --gradle-user-home .gradle-work testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest assembleRelease bundleRelease`. Add `--offline` only when every required dependency is already cached.
2. Verify bundle package/version metadata and preserve the release `mapping.txt` for crash symbolication. The generated AAB is unsigned because this checkout has no release signing configuration.
3. Sign using the existing Play upload key through Android Studio or a secure local signing workflow. Do not create a replacement key or sign a Play bundle with the Android debug key. Keep passwords and keystores outside Git. Verify the signed bundle and match its certificate to Play Console's upload-key certificate.
4. Confirm the highest used version code, current release track, policy declarations, and outstanding releases in Play Console. Adjust the candidate's code and rebuild if 11 has already been used.
5. On a test device, update without uninstalling and check saved goals, app rules, mode allow-lists/schedules, grace state, permissions, HUD start/stop, check-in restart timing, and supported section blocking. Do not use `connectedDebugAndroidTest` on a configured personal device because it can uninstall the app. A debug-signed update cannot validate an upgrade from a Play-signed installation.
6. Upload the signed bundle and use `release-notes.txt` for the English release notes. Validate through the existing test track and Play's pre-launch report before production. Use the user-approved rollout percentage; for this release the user explicitly selected 100%. If the app is still in closed testing, continue that track rather than assuming production access.

The privacy-policy URL `https://timehud.athers.org/privacy` returned HTTP 200 during preparation. No device or emulator was connected, and no browser connection was available for Play Console. The existing upload keystore was located outside the repository; its alias is `timehud-upload`. Previous release commands used an interactive password prompt, without saved password flags. Signing requires local password entry. Its certificate has not yet been matched to Play Console for this release.

Uploading, Google review, and public rollout are separate steps. Local build success alone does not establish signing, policy acceptance, runtime upgrade compatibility, or publication. See Google Play's [release guide](https://support.google.com/googleplay/android-developer/answer/9859348) and [staged rollout guide](https://support.google.com/googleplay/android-developer/answer/6346149).

Local verification: the full command in gate 1 passed after downloading missing lint dependencies (the initial offline run could not resolve those tools). All 202 JVM tests passed, lint reported 0 errors, 45 warnings and 1 hint, and debug APK, Android-test APK, minified release APK and release AAB assembly passed. Cached bundletool 1.18.3 validated the AAB and read package `com.boringutils.timehud`, code `11`, name `1.8`. `jarsigner -verify` confirmed the new AAB is unsigned. A versioned copy is saved at `app/release/TimeHUD-v1.8-code11-unsigned.aab`; its SHA-256 is in `release-source.json`. The release mapping remains at `app/build/outputs/mapping/release/mapping.txt`. No new tests were added for the metadata-only change.

Historical release evidence: the previous upload chat recorded version 1.7 code 9 as published worldwide on October 21, 2026. This is a historical observation, not a current Console check. The old signed bundle has certificate SHA-256 `CE:FB:00:5C:EE:E9:7E:05:13:D9:20:B2:5F:D3:2D:0E:36:71:FF:37:46:0B:8B:0C:23:B8:1C:AE:2D:76:7F:7B`; compare the newly signed bundle and the Console upload certificate before upload.

The user signed the candidate locally with the existing upload key. `jarsigner -verify app/release/TimeHUD-v1.8-code11-signed.aab` passed; its certificate SHA-256 matches the previous signed bundle listed above. The signed candidate path and file hash are recorded in `release-source.json`. The keystore password was not shared or saved. Play Console upload, live upload-certificate verification and device upgrade testing remain pending.

Play Console accepted the signed 1.8 code 11 bundle and release notes. The production release was submitted for a 10% staged rollout. Publishing overview showed Changes in review with quick checks running; Google will send it for review after those checks complete successfully. Managed publishing is off. Device support was unchanged from code 9. The only release warning was missing native debug symbols; the ReTrace mapping file was attached automatically. This records submission, not approval or publication.


### Play listing accessibility correction (November 30, 2026)

Google rejected 1.8 code 11 for **Accessibility API policy: Missing description in Play Listing**. The reviewer required the long description to explain AccessibilityService API use; no binary defect was cited. The English (United States) full description now includes the optional app-control purpose, window/navigation/focus/bounds information processed, browser address-field inspection for supported Instagram/Facebook section rules, local processing and data-retention boundaries, affirmative enablement, and the ability to disable the service. The exact submitted text is saved in `store-assets/play-store-full-description-en-US.txt` (1,924 characters excluding its final newline). Existing listing text and visual assets were preserved.

The existing accessibility declaration remains app-functionality-only with no collection/sharing declared and an existing unlisted reviewer demo at `https://www.youtube.com/watch?v=cEk08JFHkz0`. The demo link played successfully; inspected segments showed the prominent disclosure, Android Accessibility settings and configured app limits. It was not replaced or represented as a newly recorded 1.8 demonstration.

Publishing overview confirmed two resubmitted items: **11 (1.8) - Start full rollout** and **English (United States) default store listing - Change full description**. Status was **Changes in review**, with quick checks running and review queued after those checks. The 100% setting follows the user's explicit correction on November 29. Google approval/publication remains pending. No application code, version, permissions, signing or binary was changed for this listing correction, so Android builds/tests were not rerun. Verification comprised the live rejection/email, source disclosure comparison, saved listing review, working declaration demo link, exact resubmission-item readback, and `git diff --check`. Screenshot: `/tmp/timehud-accessibility-listing-resubmitted.jpg`.


### One-Handed Mode app-blocker support (December 9, 2026)

Samsung One-Handed Mode (triggered via the navigation-bar swipe-down gesture and rendered by `com.sec.android.easyonehand` inside display area `OneHanded:26:31`) scales and translates application, system-bar, and `TYPE_ACCESSIBILITY_OVERLAY` windows. Four interaction issues broke `TimeHudAccessibilityService` blockers in One-Handed Mode on Android 17 / One UI 9 (`SM-S721W`):

1. `com.sec.android.easyonehand`'s `OneHandBG` (`type=2600`, unmapped full-display outer `bounds=Rect(0, 0, 1080, 2340)` with a hollow 4-strip `Region` around the shrunk viewport) sits above blocked windows. Subtracting its outer bounding box erased all visible blocker rectangles.
2. When `TYPE_ACCESSIBILITY_OVERLAY` windows are placed using physical shrunk coordinates inside `OneHanded:26:31`, the display area applies the One-Handed scale/offset matrix a second time, shrinking and misaligning the shield.
3. On Android 17, `AccessibilityNodeInfo.getBoundsInScreen()` inside `AccessibilityService` returns already-transformed physical coordinates equal to `AccessibilityWindowInfo.getBoundsInScreen()`, so comparing `root.getBoundsInScreen()` to window bounds could not detect the active One-Handed transform on its own.
4. `InputDispatcher` on `SM-S721W` delivers unscaled, unshifted physical touch coordinates minus `(windowLeft, windowTop)` to `TYPE_ACCESSIBILITY_OVERLAY`, offsetting tap hit-boxes relative to SurfaceFlinger-rendered views.

Changes implemented in `app/src/main/java/com/boringutils/timehud/blocking/AppBlockModels.kt` and `TimeHudAccessibilityService.kt`:

- **Occluder region & background-frame guard**: `TimeHudAccessibilityService.windowRegionRects` extracts API 33+ `AccessibilityWindowInfo.getRegionInScreen` strips (with API 24–32 outer-bounds fallback), and `BlockingOccluderPolicy.shouldPreserve` ignores unmapped non-focused/non-active background frames (`window.type < 0` or `com.sec.android.easyonehand`) whose outer frame wraps a smaller target.
- **Display-level & per-window One-Handed transform detection**: `WindowDisplayTransform.detectDisplayTransform` recovers the active viewport scale/offset relative to full display bounds (`WindowManager.maximumWindowMetrics` on API 30+ / `Display.getRealSize` fallback below API 30) from `OneHandBG`'s hollow cutout refined by scaled app or system-bar bounds (with API 24–32 and API 34+ `getBoundsInWindow` fallbacks via `detectForWindow`), while separating `nodeToScreenTransform` (`root.getBoundsInScreen` vs window bounds) so already-transformed Android 17 partial-section bounds (`instagramContentBounds`, `facebookHomeBounds`, `browserBounds`) are not double-scaled and `WindowGeometryPolicy.isCompactWindow` compares logical rather than shrunk bounds.
- **Inverse overlay placement & self-calibrating touch remapping**: `BlockingOverlayController.render()` inverse-maps exposed physical rectangles via `WindowDisplayTransform.toWindowManagerRect` before placing `TYPE_ACCESSIBILITY_OVERLAY` pieces, and `OneHandedTouchOverlayContainer` uses `OneHandedTouchOffsetPolicy.resolveRemap` + `MotionEvent.transform(Matrix)` only when incoming `ACTION_DOWN` coordinates match unscaled/unshifted OEM input delivery (no-op when `InputDispatcher` already delivers view-local coordinates or in normal mode).

Verification: `./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest --offline` passed (`209` JVM tests, `0` failures, `0` skipped, `0` lint warnings in modified files). Live hardware verification on `SM-S721W` (`verify_fix.py`) passed with exact pixel alignment across baseline (`[0, 92, 1080, 2340]`), entering left-handed One-Handed Mode mid-block (`[28, 212, 870, 1964]`), launching a blocked app while in left-handed (`[28, 212, 870, 1964]`) and right-handed (`[210, 212, 1052, 1964]`) One-Handed Mode, dismissing via visual Close-button center taps in both left-handed (`[695, 333]`) and right-handed (`[877, 333]`) modes while empty top padding (`[877, 225]`) stayed blocked, and restoring full-screen bounds (`[0, 92, 1080, 2340]`) upon exit; original device settings and preferences were restored. No permissions, manifests, dependencies, SDK levels, or preference keys changed.
