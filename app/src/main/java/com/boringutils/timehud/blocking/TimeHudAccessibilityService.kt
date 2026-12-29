package com.boringutils.timehud.blocking

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.Region
import android.graphics.RegionIterator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Button
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import com.boringutils.timehud.AppLimitGraceControls
import com.boringutils.timehud.ActiveOverlayContentController
import com.boringutils.timehud.ActiveOverlayTrigger
import com.boringutils.timehud.AccessibilityForegroundAppStateStore
import com.boringutils.timehud.BlockingOverlayStateStore
import com.boringutils.timehud.R
import com.boringutils.timehud.createTimeHudDestinationIntent
import com.boringutils.timehud.ui.navigation.TimeHudDestination
import com.boringutils.timehud.ui.usage.AppUsageLoadResult
import com.boringutils.timehud.ui.usage.AppUsageRepository
import com.boringutils.timehud.ui.usage.currentUsagePeriodStart
import java.util.ArrayDeque
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

class TimeHudAccessibilityService : AccessibilityService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val usageExecutor = Executors.newSingleThreadExecutor()
    private val usageSeedInProgress = AtomicBoolean(false)
    private val brickCatalogLoadInProgress = AtomicBoolean(false)
    private val destroyed = AtomicBoolean(false)
    private lateinit var overlayController: BlockingOverlayController

    @Volatile
    private var brickModeCatalog = BrickModeCatalog()

    @Volatile
    private var brickCatalogLoadedAtElapsedMs = 0L

    private val appWindowMemory = AppWindowMemory()
    private val facebookHomeMemory = FacebookHomeMemory()
    private var rememberedAppWindows = emptyList<ObservedAppWindow>()

    private var focusedPackage: String? = null
    private var focusStartedElapsedMs = 0L
    private var focusStartedWallMs = 0L

    private val evaluationSchedule = WindowEvaluationSchedule()
    private val evaluateRunnable = Runnable {
        evaluationSchedule.clear()
        evaluateWindows()
    }
    private var screenReceiverRegistered = false
    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> suspendBlockingForScreen()
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> scheduleEvaluation(delayMs = 0L)
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        AccessibilityForegroundAppStateStore.markConnected()
        overlayController = BlockingOverlayController(
            service = this,
            onClose = ::returnHome,
            onOpenBrickMode = ::openBrickMode,
            onStartNormalGrace = ::startNormalGrace,
            onStartEmergencyGrace = ::startEmergencyGrace,
            onEndGrace = ::endGrace,
            onGraceExpired = { scheduleEvaluation(delayMs = 0L) }
        )
        if (!screenReceiverRegistered) {
            ContextCompat.registerReceiver(
                this,
                screenStateReceiver,
                IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_USER_PRESENT)
                },
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            screenReceiverRegistered = true
        }
        refreshBrickModeCatalog(force = true)
        scheduleEvaluation(delayMs = 0L)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            refreshBrickModeCatalog()
        }
        scheduleEvaluation()
    }

    override fun onInterrupt() {
        AccessibilityForegroundAppStateStore.updatePackage(null)
        flushFocusedUsage()
        focusedPackage = null
        focusStartedElapsedMs = 0L
        focusStartedWallMs = 0L
        appWindowMemory.clear()
        facebookHomeMemory.clear()
        rememberedAppWindows = emptyList()
        if (::overlayController.isInitialized) overlayController.clear()
    }

    override fun onDestroy() {
        AccessibilityForegroundAppStateStore.markDisconnected()
        destroyed.set(true)
        mainHandler.removeCallbacksAndMessages(null)
        if (screenReceiverRegistered) {
            unregisterReceiver(screenStateReceiver)
            screenReceiverRegistered = false
        }
        flushFocusedUsage()
        appWindowMemory.clear()
        facebookHomeMemory.clear()
        rememberedAppWindows = emptyList()
        if (::overlayController.isInitialized) overlayController.clear()
        usageExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun scheduleEvaluation(delayMs: Long = WINDOW_DEBOUNCE_MS) {
        if (destroyed.get()) return
        if (!evaluationSchedule.request(SystemClock.uptimeMillis(), delayMs)) return
        mainHandler.removeCallbacks(evaluateRunnable)
        mainHandler.postDelayed(evaluateRunnable, delayMs)
    }

    private fun refreshBrickModeCatalog(force: Boolean = false) {
        val nowElapsedMs = SystemClock.elapsedRealtime()
        val catalogIsFresh = brickCatalogLoadedAtElapsedMs > 0L &&
            nowElapsedMs - brickCatalogLoadedAtElapsedMs < BRICK_CATALOG_REFRESH_MS
        if ((!force && catalogIsFresh) || !brickCatalogLoadInProgress.compareAndSet(false, true)) {
            return
        }
        usageExecutor.execute {
            val loadedCatalog = runCatching { BrickModeCatalogLoader.load(this) }
                .getOrDefault(BrickModeCatalog())
            brickModeCatalog = loadedCatalog
            brickCatalogLoadedAtElapsedMs = SystemClock.elapsedRealtime()
            brickCatalogLoadInProgress.set(false)
            if (!destroyed.get()) {
                mainHandler.post { scheduleEvaluation(delayMs = 0L) }
            }
        }
    }

    private fun isScreenAvailableForBlocking(): Boolean =
        getSystemService(PowerManager::class.java).isInteractive &&
            !getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun suspendBlockingForScreen() {
        mainHandler.removeCallbacks(evaluateRunnable)
        evaluationSchedule.clear()
        AccessibilityForegroundAppStateStore.updatePackage(null)
        updateFocusedPackage(null)
        appWindowMemory.clear()
        facebookHomeMemory.clear()
        rememberedAppWindows = emptyList()
        if (::overlayController.isInitialized) overlayController.clear()
    }

    private fun evaluateWindows() {
        if (!isScreenAvailableForBlocking()) {
            suspendBlockingForScreen()
            return
        }
        val windows = runCatching { windows.orEmpty() }.getOrDefault(emptyList())
        AccessibilityForegroundAppStateStore.updatePackage(findFocusedPackage(windows))
        val nowWallMs = System.currentTimeMillis()
        val graceState = AppLimitGraceStore.load(this, nowWallMs)
        val graceStatus = AppLimitGracePolicy.status(graceState, nowWallMs)
        val rules = AppBlockSettings.loadRules(this).associateBy { it.packageName }
        val browserTestEnabled = rules[INSTAGRAM_PACKAGE]?.browserInstagramTest == true
        val facebookBrowserSurfaces = rules[FACEBOOK_PACKAGE]
            ?.takeIf { it.browserFacebook }?.blockedSurfaces.orEmpty()
        val brickModeConfig = BrickModeSettings.load(this, nowWallMs)
        val brickModeSchedules = BrickModeSettings.loadSchedules(this)
        val scheduledRestrictionMode = BrickModeSchedulePolicy.activeMode(
            brickModeSchedules,
            nowWallMs
        )
        val currentBrickModeCatalog = brickModeCatalog
        if (
            rules.isEmpty() &&
            !brickModeConfig.enabled &&
            brickModeSchedules.none(BrickModeSchedule::enabled)
        ) {
            updateFocusedPackage(null)
            overlayController.clear()
            appWindowMemory.clear()
            facebookHomeMemory.clear()
            rememberedAppWindows = emptyList()
            return
        }

        val geometries = windows.mapNotNull(::windowGeometry)
        val fullDisplayBounds = displayBounds()
        val displayOverlayTransform = WindowDisplayTransform.detectDisplayTransform(
            displayBounds = fullDisplayBounds,
            windows = geometries.map { geometry ->
                DisplayWindowSnapshot(
                    bounds = geometry.bounds,
                    occluderRects = geometry.occluderRects,
                    isApplication = geometry.type == AccessibilityWindowInfo.TYPE_APPLICATION,
                    isSystem = geometry.type == AccessibilityWindowInfo.TYPE_SYSTEM,
                    isVolumePanel = geometry.isVolumePanel,
                    isUnmappedBackgroundFrame = geometry.isUnmappedBackgroundFrame,
                    isInPictureInPictureMode = geometry.isInPictureInPictureMode
                )
            }
        )
        val focusedPackageOnScreen = findFocusedPackage(windows)
        // Underlying apps can retain their focused/active flags while the shade is open.
        val topInteractiveWindow = windows
            .filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
            .filter { it.isFocused || it.isActive }
            .maxByOrNull { it.layer }
        val systemPanelActive = topInteractiveWindow?.let { window ->
            window.type == AccessibilityWindowInfo.TYPE_SYSTEM ||
                runCatching { window.root?.packageName?.toString() }
                    .getOrNull() == "com.android.systemui"
        } == true
        val windowObservationInterrupted = systemPanelActive || (
            geometries.isEmpty() &&
                getSystemService(PowerManager::class.java).isInteractive &&
                !getSystemService(KeyguardManager::class.java).isKeyguardLocked
            )
        var hasUnreadableAppWindow = false
        val observedAppWindows = windows.mapNotNull { window ->
            val geometry = windowGeometry(window) ?: return@mapNotNull null
            if (geometry.type != AccessibilityWindowInfo.TYPE_APPLICATION) return@mapNotNull null
            val root = runCatching { window.root }.getOrNull()
            val packageName = root?.packageName?.toString()?.takeIf { it.isNotBlank() }
            if (root == null || packageName == null) {
                hasUnreadableAppWindow = true
                return@mapNotNull rememberedAppWindows.firstOrNull { it.geometry.id == geometry.id }
                    ?.copy(geometry = geometry, surface = AppSurface.UNKNOWN)
            }
            val rule = rules[packageName]
            val brickModeDecision = BrickModeDecisionEngine.decide(
                config = brickModeConfig,
                packageName = packageName,
                catalog = currentBrickModeCatalog,
                scheduledMode = scheduledRestrictionMode,
                nowMs = nowWallMs
            )
            val inspectFacebookBrowser = facebookBrowserSurfaces.isNotEmpty() && packageName in INSTAGRAM_TEST_BROWSERS
            val inspectBrowser = browserTestEnabled && packageName in INSTAGRAM_TEST_BROWSERS
            if (brickModeDecision == BlockDecision.Allow && rule == null && !inspectBrowser && !inspectFacebookBrowser) {
                return@mapNotNull null
            }
            val rootBounds = Rect().also(root::getBoundsInScreen).let { r ->
                ScreenRect(r.left, r.top, r.right, r.bottom).takeIf { it.area > 0L }
            }
            val rootBoundsInWindow = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                Rect().also(root::getBoundsInWindow).let { r ->
                    ScreenRect(r.left, r.top, r.right, r.bottom).takeIf { it.area > 0L }
                }
            } else {
                null
            }
            val logicalWindowBounds = if (!displayOverlayTransform.isIdentity) {
                displayOverlayTransform.toWindowManagerRect(geometry.bounds)
            } else {
                rootBoundsInWindow ?: rootBounds
            }
            var instagramContentBounds: ScreenRect? = null
            var facebookHomeBounds: ScreenRect? = null
            val surface = if (rule != null && brickModeDecision == BlockDecision.Allow) {
                val signals = AppWindowInspector.inspect(
                    root = root,
                    windowTitle = runCatching { window.title?.toString() }.getOrNull(),
                    packageName = packageName
                ).copy(
                    isCompactWindow = WindowGeometryPolicy.isCompactWindow(
                        windowBounds = geometry.bounds,
                        rootBounds = logicalWindowBounds,
                        displayWidth = fullDisplayBounds.width,
                        displayHeight = fullDisplayBounds.height,
                        isInPictureInPictureMode = geometry.isInPictureInPictureMode
                    )
                ).let { inspected ->
                    if (packageName == FACEBOOK_PACKAGE || packageName == FACEBOOK_LITE_PACKAGE) {
                        inspected.copy(facebookHomeFeedOpen = facebookHomeMemory.resolve(
                            windowId = geometry.id,
                            confirmedHome = inspected.facebookHomeFeedOpen,
                            tabBarVisible = inspected.facebookTabBarVisible,
                            feedControlsVisible = inspected.facebookFeedControlsVisible
                        ))
                    } else inspected
                }
                instagramContentBounds = signals.instagramContentBounds
                facebookHomeBounds = signals.facebookHomeBounds
                if (signals.labels.isEmpty() && signals.viewIds.isEmpty()) {
                    hasUnreadableAppWindow = true
                    AppSurface.UNKNOWN
                } else {
                    AppSurfaceClassifier.classify(packageName, signals)
                }
            } else {
                AppSurface.UNKNOWN
            }
            val browser = if (inspectBrowser && brickModeDecision == BlockDecision.Allow) {
                BrowserInstagramInspector.inspect(root, packageName)
            } else null
            val facebookBrowser = if (inspectFacebookBrowser && brickModeDecision == BlockDecision.Allow) {
                BrowserFacebookInspector.inspect(root, packageName)
            } else null
            ObservedAppWindow(
                geometry = geometry,
                packageName = packageName,
                surface = surface,
                rule = rule,
                brickModeDecision = brickModeDecision,
                browserDecision = browser?.let {
                    BrowserInstagramClassifier.decision(BrowserInstagramClassifier.classify(it.signals))
                } ?: BlockDecision.Allow,
                browserBounds = browser?.contentBounds,
                facebookBrowserSurface = facebookBrowser?.let { BrowserFacebookClassifier.classify(it.signals) }
                    ?: AppSurface.OTHER,
                facebookBrowserBounds = facebookBrowser?.contentBounds,
                instagramContentBounds = instagramContentBounds,
                facebookHomeBounds = facebookHomeBounds,
                rootBounds = rootBounds,
                rootBoundsInWindow = rootBoundsInWindow
            )
        }

        val snapshots = appWindowMemory.update(
            current = observedAppWindows.map {
                AppWindowSnapshot(it.geometry.id, it.packageName, it.surface)
            },
            systemPanelActive = windowObservationInterrupted
        )
        val appWindows = snapshots.mapNotNull { snapshot ->
            val observed = observedAppWindows.firstOrNull {
                it.geometry.id == snapshot.windowId && it.packageName == snapshot.packageName
            } ?: rememberedAppWindows.firstOrNull {
                it.geometry.id == snapshot.windowId && it.packageName == snapshot.packageName
            } ?: return@mapNotNull null
            val rule = rules[snapshot.packageName]
            val restriction = BrickModeDecisionEngine.decide(
                config = brickModeConfig,
                packageName = snapshot.packageName,
                catalog = currentBrickModeCatalog,
                scheduledMode = scheduledRestrictionMode,
                nowMs = nowWallMs
            )
            observed.copy(
                geometry = geometries.firstOrNull { it.id == snapshot.windowId } ?: observed.geometry,
                surface = snapshot.surface,
                rule = rule,
                brickModeDecision = restriction,
                browserDecision = if (browserTestEnabled) observed.browserDecision else BlockDecision.Allow
            )
        }
        rememberedAppWindows = appWindows
        updateFocusedPackage(
            focusedPackageOnScreen?.takeIf { packageName ->
                !systemPanelActive && rules[packageName]?.dailyLimitMinutes != null
            }
        )
        flushFocusedUsage()
        seedUninitializedUsage(rules.values)

        val nowElapsedMs = SystemClock.elapsedRealtime()
        val targets = appWindows.mapNotNull { observed ->
            val focusedUsageMs = if (
                observed.brickModeDecision == BlockDecision.Allow && observed.rule != null
            ) {
                currentFocusedUsageMs(
                    packageName = observed.packageName,
                    nowElapsedMs = nowElapsedMs,
                    nowWallMs = nowWallMs
                )
            } else {
                0L
            }
            val appControlDecision = AppControlDecisionEngine.decide(
                brickModeDecision = observed.brickModeDecision,
                appBlockRule = observed.rule,
                focusedUsageMs = focusedUsageMs,
                surface = observed.surface
            )
            val facebookDecision = BrowserFacebookClassifier.decision(
                observed.facebookBrowserSurface, facebookBrowserSurfaces
            )
            val browserDecision = if (observed.browserDecision is BlockDecision.Block) {
                observed.browserDecision
            } else facebookDecision
            val browserBounds = if (observed.browserDecision is BlockDecision.Block) {
                observed.browserBounds
            } else observed.facebookBrowserBounds
            val combinedDecision = if (appControlDecision == BlockDecision.Allow) {
                browserDecision
            } else appControlDecision
            val decision = AppLimitGracePolicy.applyTo(combinedDecision, graceStatus)
            when (decision) {
                BlockDecision.Allow -> null
                is BlockDecision.Block -> {
                    val nodeToScreenTransform = WindowDisplayTransform.detect(
                        rootBounds = observed.rootBounds,
                        windowBounds = observed.geometry.bounds
                    )
                    val overlayTransform = if (!displayOverlayTransform.isIdentity) {
                        displayOverlayTransform
                    } else {
                        WindowDisplayTransform.detectForWindow(
                            displayBounds = fullDisplayBounds,
                            rootBoundsInWindow = observed.rootBoundsInWindow,
                            rootBoundsInScreen = observed.rootBounds,
                            windowBounds = observed.geometry.bounds
                        )
                    }
                    BlockTarget(
                        windowId = observed.geometry.id,
                        bounds = if (appControlDecision == BlockDecision.Allow &&
                            browserDecision is BlockDecision.Block
                        ) {
                            val rawBounds = browserBounds ?: return@mapNotNull null
                            nodeToScreenTransform.toScreenRect(rawBounds)
                                ?.intersection(observed.geometry.bounds)
                                ?: return@mapNotNull null
                        } else if (observed.packageName == INSTAGRAM_PACKAGE &&
                            (decision.reason == BlockReason.HOME_FEED || decision.reason == BlockReason.REELS)
                        ) {
                            observed.instagramContentBounds?.let {
                                nodeToScreenTransform.toScreenRect(it)
                                    ?.intersection(observed.geometry.bounds)
                            } ?: observed.geometry.bounds
                        } else if (observed.packageName in setOf(FACEBOOK_PACKAGE, FACEBOOK_LITE_PACKAGE) &&
                            decision.reason == BlockReason.HOME_FEED
                        ) {
                            observed.facebookHomeBounds?.let {
                                nodeToScreenTransform.toScreenRect(it)
                                    ?.intersection(observed.geometry.bounds)
                            } ?: observed.geometry.bounds
                        } else observed.geometry.bounds,
                        layer = observed.geometry.layer,
                        reason = decision.reason,
                        displayTransform = overlayTransform
                    )
                }
            }
        }

        // Lock state can change while the accessibility tree is being inspected.
        if (!isScreenAvailableForBlocking()) {
            suspendBlockingForScreen()
            return
        }
        overlayController.render(targets, geometries, graceStatus)
        scheduleNextBoundary(
            appWindows = appWindows,
            brickModeConfig = brickModeConfig,
            brickModeSchedules = brickModeSchedules,
            graceStatus = graceStatus,
            nowElapsedMs = nowElapsedMs,
            nowWallMs = nowWallMs
        )
        if ((windowObservationInterrupted || hasUnreadableAppWindow) && appWindows.isNotEmpty()) {
            scheduleEvaluation(delayMs = WINDOW_RECOVERY_DELAY_MS)
        }
    }

    private fun updateFocusedPackage(newPackage: String?) {
        val nowElapsedMs = SystemClock.elapsedRealtime()
        val nowWallMs = System.currentTimeMillis()
        if (focusedPackage == newPackage) return

        flushFocusedUsage(nowElapsedMs, nowWallMs)
        focusedPackage = newPackage
        focusStartedElapsedMs = nowElapsedMs
        focusStartedWallMs = nowWallMs
    }

    private fun flushFocusedUsage(
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
        nowWallMs: Long = System.currentTimeMillis()
    ) {
        val packageName = focusedPackage ?: return
        if (focusStartedElapsedMs <= 0L) return
        val elapsedDuration = (nowElapsedMs - focusStartedElapsedMs).coerceAtLeast(0L)
        val currentPeriodStart = currentUsagePeriodStart(nowWallMs)
        val durationInCurrentPeriod = if (focusStartedWallMs < currentPeriodStart) {
            (nowWallMs - currentPeriodStart).coerceAtLeast(0L)
        } else {
            elapsedDuration
        }
        FocusedAppUsageStore.addFocusedUsage(
            context = this,
            packageName = packageName,
            durationMs = min(elapsedDuration, durationInCurrentPeriod),
            nowMs = nowWallMs
        )
        focusStartedElapsedMs = nowElapsedMs
        focusStartedWallMs = nowWallMs
    }

    private fun currentFocusedUsageMs(
        packageName: String,
        nowElapsedMs: Long,
        nowWallMs: Long
    ): Long {
        val storedUsage = FocusedAppUsageStore.usageMs(this, packageName, nowWallMs)
        if (focusedPackage != packageName || focusStartedElapsedMs <= 0L) return storedUsage
        val currentPeriodStart = currentUsagePeriodStart(nowWallMs)
        val liveDuration = if (focusStartedWallMs < currentPeriodStart) {
            (nowWallMs - currentPeriodStart).coerceAtLeast(0L)
        } else {
            (nowElapsedMs - focusStartedElapsedMs).coerceAtLeast(0L)
        }
        return storedUsage + liveDuration
    }

    private fun seedUninitializedUsage(rules: Collection<AppBlockRule>) {
        val nowMs = System.currentTimeMillis()
        val packagesToSeed = rules.asSequence()
            .filter { it.dailyLimitMinutes != null }
            .map { it.packageName }
            .filterNot { FocusedAppUsageStore.isSeeded(this, it, nowMs) }
            .toSet()
        if (packagesToSeed.isEmpty() || !usageSeedInProgress.compareAndSet(false, true)) return

        usageExecutor.execute {
            val usageByPackage = when (val result = AppUsageRepository.load(this)) {
                is AppUsageLoadResult.Success -> result.entries.associate {
                    it.packageName to it.durationMs
                }
                AppUsageLoadResult.AccessDenied,
                AppUsageLoadResult.Unavailable -> emptyMap()
            }
            packagesToSeed.forEach { packageName ->
                FocusedAppUsageStore.seedIfNeeded(
                    context = this,
                    packageName = packageName,
                    usageMs = usageByPackage[packageName] ?: 0L,
                    nowMs = System.currentTimeMillis()
                )
            }
            usageSeedInProgress.set(false)
            if (!destroyed.get()) {
                mainHandler.post { scheduleEvaluation(delayMs = 0L) }
            }
        }
    }

    private fun scheduleNextBoundary(
        appWindows: List<ObservedAppWindow>,
        brickModeConfig: BrickModeConfig,
        brickModeSchedules: List<BrickModeSchedule>,
        graceStatus: AppLimitGraceStatus,
        nowElapsedMs: Long,
        nowWallMs: Long
    ) {
        val appLimitRemainingMs = appWindows
            .firstOrNull { it.packageName == focusedPackage }
            ?.let { focused ->
                val limitMs = focused.rule?.dailyLimitMinutes?.toLong()?.times(60_000L)
                    ?: return@let null
                limitMs - currentFocusedUsageMs(
                    focused.packageName,
                    nowElapsedMs,
                    nowWallMs
                )
            }
            ?.takeIf { it > 0L }
        val brickModeRemainingMs = brickModeConfig.remainingMs(nowWallMs)
            ?.takeIf { it > 0L }
        val scheduledBoundaryRemainingMs = BrickModeSchedulePolicy.nextBoundaryEpochMs(
            schedules = brickModeSchedules,
            nowMs = nowWallMs
        )?.let { boundaryMs -> boundaryMs - nowWallMs }
            ?.takeIf { it > 0L }
        val graceBoundaryRemainingMs = when (graceStatus) {
            is AppLimitGraceStatus.Active -> graceStatus.endMs - nowWallMs
            is AppLimitGraceStatus.Cooldown -> {
                val nextBoundaryAtMs = graceStatus.nextEmergencyAtMs
                    ?.takeIf { it < graceStatus.endMs }
                    ?: graceStatus.endMs
                nextBoundaryAtMs - nowWallMs
            }
            AppLimitGraceStatus.NormalAvailable -> null
        }?.takeIf { it > 0L }
        val nextBoundaryMs = listOfNotNull(
            appLimitRemainingMs?.coerceAtMost(MAX_LIMIT_TIMER_DELAY_MS),
            brickModeRemainingMs,
            scheduledBoundaryRemainingMs,
            graceBoundaryRemainingMs
        ).minOrNull() ?: return
        scheduleEvaluation(delayMs = nextBoundaryMs)
    }

    private fun startNormalGrace(durationMinutes: Int) {
        runCatching {
            AppLimitGraceStore.startNormal(this, durationMinutes, System.currentTimeMillis())
        }.onSuccess {
            scheduleEvaluation(delayMs = 0L)
        }
    }

    private fun startEmergencyGrace() {
        runCatching {
            AppLimitGraceStore.startEmergency(this, System.currentTimeMillis())
        }.onSuccess {
            scheduleEvaluation(delayMs = 0L)
        }
    }

    private fun endGrace() {
        AppLimitGraceStore.endActiveGrace(this, System.currentTimeMillis())
        scheduleEvaluation(delayMs = 0L)
    }

    private fun returnHome() {
        if (performGlobalAction(GLOBAL_ACTION_HOME)) {
            overlayController.clear()
            updateFocusedPackage(null)
            scheduleEvaluation(delayMs = HOME_NAVIGATION_DELAY_MS)
        }
    }

    private fun openBrickMode() {
        overlayController.clear()
        updateFocusedPackage(null)
        startActivity(createTimeHudDestinationIntent(this, TimeHudDestination.BRICK_MODE))
        scheduleEvaluation(delayMs = HOME_NAVIGATION_DELAY_MS)
    }

    private fun findFocusedPackage(windows: List<AccessibilityWindowInfo>): String? {
        val applicationWindows = windows.asSequence()
            .mapNotNull { window ->
                val geometry = windowGeometry(window) ?: return@mapNotNull null
                if (geometry.type != AccessibilityWindowInfo.TYPE_APPLICATION) {
                    return@mapNotNull null
                }
                val packageName = runCatching { window.root?.packageName?.toString() }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                geometry to packageName
            }
            .toList()
        return applicationWindows.firstOrNull { it.first.isFocused }?.second
            ?: applicationWindows.firstOrNull { it.first.isActive }?.second
    }

    private fun windowGeometry(window: AccessibilityWindowInfo): WindowGeometry? {
        if (window.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) return null
        val rect = Rect()
        window.getBoundsInScreen(rect)
        val bounds = ScreenRect(rect.left, rect.top, rect.right, rect.bottom)
        if (bounds.area <= 0L) return null
        val occluderRects = windowRegionRects(window, bounds)
        val systemRoot = if (window.type == AccessibilityWindowInfo.TYPE_SYSTEM) {
            runCatching { window.root }.getOrNull()
        } else {
            null
        }
        val isOneHandWindow = systemRoot?.packageName?.toString() == ONE_HAND_PACKAGE
        val isUnmappedBackgroundFrame =
            !window.isFocused &&
                !window.isActive &&
                (window.type < 0 || isOneHandWindow)
        val isPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            window.isInPictureInPictureMode
        return WindowGeometry(
            id = window.id,
            bounds = bounds,
            occluderRects = occluderRects,
            layer = window.layer,
            type = window.type,
            isFocused = window.isFocused,
            isActive = window.isActive,
            isVolumePanel = isVolumePanel(systemRoot),
            isUnmappedBackgroundFrame = isUnmappedBackgroundFrame,
            isInPictureInPictureMode = isPip
        )
    }

    private fun displayBounds(): ScreenRect {
        val windowManager = getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && windowManager != null) {
            val metricsBounds = windowManager.maximumWindowMetrics.bounds
            if (metricsBounds.width() > 0 && metricsBounds.height() > 0) {
                return ScreenRect(
                    left = metricsBounds.left,
                    top = metricsBounds.top,
                    right = metricsBounds.right,
                    bottom = metricsBounds.bottom
                )
            }
        }
        return legacyRealDisplayBounds(windowManager)
            ?: ScreenRect(0, 0, resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
    }

    @Suppress("DEPRECATION")
    private fun legacyRealDisplayBounds(windowManager: WindowManager?): ScreenRect? {
        val size = Point()
        windowManager?.defaultDisplay?.getRealSize(size) ?: return null
        if (size.x <= 0 || size.y <= 0) return null
        return ScreenRect(0, 0, size.x, size.y)
    }

    private fun windowRegionRects(
        window: AccessibilityWindowInfo,
        fallbackBounds: ScreenRect
    ): List<ScreenRect> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return listOf(fallbackBounds)
        val region = Region()
        val ok = runCatching {
            window.getRegionInScreen(region)
            true
        }.getOrDefault(false)
        if (!ok || region.isEmpty) return listOf(fallbackBounds)
        val rects = mutableListOf<ScreenRect>()
        val iterator = RegionIterator(region)
        val part = Rect()
        while (iterator.next(part)) {
            val rect = ScreenRect(part.left, part.top, part.right, part.bottom)
            if (rect.area > 0L) rects += rect
        }
        return if (rects.isNotEmpty()) rects else listOf(fallbackBounds)
    }

    private fun isVolumePanel(root: AccessibilityNodeInfo?): Boolean {
        if (root == null) return false
        val nodes = ArrayDeque<AccessibilityNodeInfo>()
        nodes.add(root)
        var visited = 0
        while (nodes.isNotEmpty() && visited < MAX_VOLUME_WINDOW_NODES) {
            val node = nodes.removeFirst()
            visited++
            val viewId = node.viewIdResourceName.orEmpty()
            if (BlockingOccluderPolicy.isVolumeControlId(viewId)) {
                return true
            }
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let(nodes::addLast)
            }
        }
        return false
    }

    private companion object {
        const val WINDOW_DEBOUNCE_MS = 120L
        const val WINDOW_RECOVERY_DELAY_MS = 250L
        const val HOME_NAVIGATION_DELAY_MS = 350L
        const val MAX_LIMIT_TIMER_DELAY_MS = 30_000L
        const val BRICK_CATALOG_REFRESH_MS = 60_000L
        const val MAX_VOLUME_WINDOW_NODES = 80
        const val ONE_HAND_PACKAGE = "com.sec.android.easyonehand"
    }
}

private data class WindowGeometry(
    val id: Int,
    val bounds: ScreenRect,
    val occluderRects: List<ScreenRect> = listOf(bounds),
    val layer: Int,
    val type: Int,
    val isFocused: Boolean,
    val isActive: Boolean,
    val isVolumePanel: Boolean,
    val isUnmappedBackgroundFrame: Boolean = false,
    val isInPictureInPictureMode: Boolean = false
)

private data class ObservedAppWindow(
    val geometry: WindowGeometry,
    val packageName: String,
    val surface: AppSurface,
    val rule: AppBlockRule?,
    val brickModeDecision: BlockDecision,
    val browserDecision: BlockDecision = BlockDecision.Allow,
    val browserBounds: ScreenRect? = null,
    val facebookBrowserSurface: AppSurface = AppSurface.OTHER,
    val facebookBrowserBounds: ScreenRect? = null,
    val instagramContentBounds: ScreenRect? = null,
    val facebookHomeBounds: ScreenRect? = null,
    val rootBounds: ScreenRect? = null,
    val rootBoundsInWindow: ScreenRect? = null
)

private data class BlockTarget(
    val windowId: Int,
    val bounds: ScreenRect,
    val layer: Int,
    val reason: BlockReason,
    val displayTransform: WindowDisplayTransform = WindowDisplayTransform.IDENTITY
)

internal object AppWindowInspector {
    private const val MAX_NODES = 600

    fun inspect(
        root: AccessibilityNodeInfo,
        windowTitle: String?,
        packageName: String
    ): AppUiSignals {
        val labels = mutableSetOf<String>()
        val selectedLabels = mutableSetOf<String>()
        val focusedLabels = mutableSetOf<String>()
        val editableLabels = mutableSetOf<String>()
        val viewIds = mutableSetOf<String>()
        var snapchatFriendStoryNavigation = false
        var instagramNavigationTop: Int? = null
        var youtubeCommentsPanelOpen = false
        var facebookStoryReply = false
        var facebookHomeSelected = false
        var facebookLogoBottom: Int? = null
        var facebookSearch = false
        var facebookNavigationTop: Int? = null
        var facebookTabBarVisible = false
        var facebookStoryTray = false
        var facebookHidePost = false
        val isFacebook = packageName == FACEBOOK_PACKAGE || packageName == FACEBOOK_LITE_PACKAGE
        val windowBounds = Rect().also(root::getBoundsInScreen)
        traverse(root) { node ->
            // Apps can retain closed viewers/navigation in the tree.
            // Only visible, on-screen nodes may describe its current surface.
            if (packageName == SNAPCHAT_PACKAGE || packageName == INSTAGRAM_PACKAGE ||
                packageName == YOUTUBE_PACKAGE || isFacebook) {
                val nodeBounds = Rect().also(node::getBoundsInScreen)
                if (!node.isVisibleToUser || (isFacebook && nodeBounds.isEmpty) ||
                    !Rect.intersects(windowBounds, nodeBounds)) return@traverse
            }
            if (packageName == YOUTUBE_PACKAGE && isYouTubeCommentsHeader(node)) {
                youtubeCommentsPanelOpen = true
            }
            if (isFacebook) {
                facebookSelectedNavigation(node)?.let { label ->
                    selectedLabels += label
                    if (label == "home") facebookHomeSelected = true
                }
                if (node.className == "android.app.ActionBar\$Tab") facebookTabBarVisible = true
                if (node.contentDescription?.toString()?.normalizeSignal() == "story tray") {
                    facebookStoryTray = true
                }
                if (node.isClickable) {
                    val description = node.contentDescription?.toString()?.normalizeSignal()
                    val bounds = Rect().also(node::getBoundsInScreen)
                    if (description == "facebook logo" && node.className == "android.view.View") {
                        facebookLogoBottom = bounds.bottom
                    }
                    if (isFacebookToolbarSearchDescription(description) &&
                        node.className == "android.widget.Button"
                    ) {
                        facebookSearch = true
                    }
                    if (node.className == "android.app.ActionBar\$Tab" &&
                        facebookSelectedTabLabel(node.contentDescription?.toString()) != null
                    ) facebookNavigationTop = minOf(facebookNavigationTop ?: bounds.top, bounds.top)
                }
                if (node.isClickable && node.className == "android.widget.Button") {
                    val description = node.contentDescription?.toString()?.normalizeSignal()
                    if (isFacebookStoryReplyDescription(description)) facebookStoryReply = true
                    if (description == "hide post") facebookHidePost = true
                }
            }
            if (packageName == INSTAGRAM_PACKAGE) {
                if (node.viewIdResourceName == "$INSTAGRAM_PACKAGE:id/tab_bar") {
                    val bounds = Rect().also(node::getBoundsInScreen)
                    if (bounds.top > windowBounds.top && bounds.top < windowBounds.bottom) {
                        instagramNavigationTop = bounds.top
                    }
                }
                instagramSelectedNavigation(node)?.let(selectedLabels::add)
            }
            val nodeLabels = buildList<CharSequence> {
                node.contentDescription?.let(::add)
                node.text?.let(::add)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    node.hintText?.let(::add)
                }
            }
                .map { it.toString().normalizeSignal() }
                .filter { it.isNotEmpty() }
                // Only the reply-control marker is retained, never its recipient.
                .filterNot { isFacebook && isFacebookStoryReplyDescription(it) }
            if (packageName == SNAPCHAT_PACKAGE && (
                isSnapchatFriendStoryNavigation(node.viewIdResourceName, node.text) ||
                    isSnapchatFriendStoryNavigation(node.viewIdResourceName, node.contentDescription)
                )
            ) {
                snapchatFriendStoryNavigation = true
            }
            labels += nodeLabels
            if (node.isSelected) selectedLabels += nodeLabels
            // X's Compose tabs expose selection on an unlabeled parent and the
            // navigation description on a child. Do not propagate arbitrary post text.
            if (packageName == X_PACKAGE) {
                node.contentDescription?.toString()?.normalizeSignal()
                    ?.takeIf { it == "explore" || it == "search and explore" }
                    ?.takeIf { !node.isEditable && hasSelectedTabAncestor(node) }
                    ?.let(selectedLabels::add)
            }
            if (node.isFocused) focusedLabels += nodeLabels
            if (node.isEditable) editableLabels += nodeLabels
            node.viewIdResourceName?.normalizeSignal()?.takeIf { it.isNotEmpty() }?.let(viewIds::add)
        }
        return AppUiSignals(
            labels = labels,
            selectedLabels = selectedLabels,
            focusedLabels = focusedLabels,
            editableLabels = editableLabels,
            viewIds = viewIds,
            windowTitle = windowTitle.orEmpty().normalizeSignal(),
            snapchatFriendStoryNavigation = snapchatFriendStoryNavigation,
            youtubeCommentsPanelOpen = youtubeCommentsPanelOpen,
            facebookStoryViewerOpen = facebookStoryReply,
            facebookHomeFeedOpen = facebookHomeSelected && facebookSearch && facebookLogoBottom != null,
            facebookTabBarVisible = facebookTabBarVisible,
            facebookFeedControlsVisible = facebookStoryTray || facebookHidePost,
            facebookHomeBounds = facebookLogoBottom?.let { top ->
                val bottom = facebookNavigationTop ?: windowBounds.bottom
                ScreenRect(windowBounds.left, top, windowBounds.right, bottom)
                    .intersection(ScreenRect(windowBounds.left, windowBounds.top, windowBounds.right, windowBounds.bottom))
            },
            instagramContentBounds = instagramNavigationTop?.let { bottom ->
                ScreenRect(windowBounds.left, windowBounds.top, windowBounds.right, bottom)
            }
        )
    }

    private fun facebookSelectedNavigation(node: AccessibilityNodeInfo): String? {
        if (!node.isSelected || !node.isClickable ||
            node.className != "android.app.ActionBar\$Tab") return null
        return facebookSelectedTabLabel(node.contentDescription?.toString())
    }

    private fun facebookSelectedTabLabel(description: String?): String? {
        val normalized = description?.normalizeSignal() ?: return null
        return listOf("home", "reels", "marketplace").firstOrNull { label ->
            normalized == label || normalized.startsWith("$label, tab ")
        }
    }

    private fun isFacebookStoryReplyDescription(description: String?): Boolean =
        description?.startsWith("send message, reply to ") == true && description.endsWith("'s story")

    private fun isYouTubeCommentsHeader(node: AccessibilityNodeInfo): Boolean {
        if (node.viewIdResourceName != "$YOUTUBE_PACKAGE:id/modern_title" ||
            node.text?.toString()?.normalizeSignal() !in setOf("comments", "replies")) return false
        // A preview card or a video named Comments is not an open comments panel.
        var ancestor = node.parent
        repeat(8) {
            val parent = ancestor ?: return false
            if (!parent.isVisibleToUser) return false
            if (parent.viewIdResourceName == "$YOUTUBE_PACKAGE:id/panel_header") return true
            ancestor = parent.parent
        }
        return false
    }

    private fun instagramSelectedNavigation(node: AccessibilityNodeInfo): String? {
        if (!node.isSelected || node.isEditable) return null
        val id = node.viewIdResourceName
        // Only fixed navigation IDs qualify; selected text in a post cannot select Home.
        fun label(viewId: String?): String? = when (viewId) {
            "$INSTAGRAM_PACKAGE:id/feed_tab" -> "home"
            "$INSTAGRAM_PACKAGE:id/direct_tab" -> "messages"
            "$INSTAGRAM_PACKAGE:id/clips_tab" -> "reels"
            "$INSTAGRAM_PACKAGE:id/search_tab" -> "explore"
            else -> null
        }
        label(id)?.let { return it }
        if (id != "$INSTAGRAM_PACKAGE:id/tab_icon") return null
        val parent = node.parent ?: return null
        val bounds = Rect().also(parent::getBoundsInScreen)
        if (!parent.isVisibleToUser || bounds.isEmpty) return null
        return label(parent.viewIdResourceName)
    }

    private fun hasSelectedTabAncestor(node: AccessibilityNodeInfo): Boolean {
        var ancestor = node.parent
        repeat(2) {
            val parent = ancestor ?: return false
            if (parent.isSelected && parent.isFocusable &&
                !parent.isEditable && !parent.isScrollable &&
                parent.text.isNullOrBlank() && parent.contentDescription.isNullOrBlank()
            ) {
                return true
            }
            ancestor = parent.parent
        }
        return false
    }

    private fun traverse(root: AccessibilityNodeInfo, visit: (AccessibilityNodeInfo) -> Unit) {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val node = queue.removeFirst()
            visited += 1
            visit(node)
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let(queue::addLast)
            }
        }
    }

    private fun String.normalizeSignal(): String = trim().lowercase()
}

private class BlockingOverlayController(
    private val service: AccessibilityService,
    private val onClose: () -> Unit,
    private val onOpenBrickMode: () -> Unit,
    private val onStartNormalGrace: (Int) -> Unit,
    private val onStartEmergencyGrace: () -> Unit,
    private val onEndGrace: () -> Unit,
    private val onGraceExpired: () -> Unit
) {
    private val windowManager = service.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val blockingViews = mutableListOf<View>()
    private val contentControllers = mutableListOf<ActiveOverlayContentController>()
    private var graceCountdownButton: Button? = null
    private var graceCountdownEndMs = 0L
    private var lastSignature: String? = null

    private val updateGraceCountdownRunnable = object : Runnable {
        override fun run() {
            val button = graceCountdownButton ?: return
            val remainingMs = graceCountdownEndMs - System.currentTimeMillis()
            if (remainingMs <= 0L) {
                clearGraceCountdown()
                onGraceExpired()
                return
            }
            button.text = service.getString(
                R.string.app_limit_grace_countdown,
                formatCountdown(remainingMs)
            )
            mainHandler.postDelayed(this, GRACE_COUNTDOWN_TICK_MS)
        }
    }

    fun render(
        targets: List<BlockTarget>,
        windows: List<WindowGeometry>,
        graceStatus: AppLimitGraceStatus
    ) {
        val pieces = targets.flatMap { target ->
            val occluders = windows.asSequence()
                .filter { it.layer > target.layer }
                .filter { window ->
                    BlockingOccluderPolicy.shouldPreserve(
                        targetBounds = target.bounds,
                        occluderBounds = window.bounds,
                        isVolumePanel = window.isVolumePanel,
                        isUnmappedBackgroundFrame = window.isUnmappedBackgroundFrame,
                    )
                }
                .flatMap { it.occluderRects.asSequence() }
                .toList()
            val visibleRects = VisibleRegionCalculator.calculate(target.bounds, occluders)
                .filter { it.width >= MIN_OVERLAY_EDGE_PX && it.height >= MIN_OVERLAY_EDGE_PX }
            val layoutRects = visibleRects
                .mapNotNull { target.displayTransform.toWindowManagerRect(it) }
                .filter { it.width >= MIN_OVERLAY_EDGE_PX && it.height >= MIN_OVERLAY_EDGE_PX }
            val layoutTarget = target.displayTransform.toWindowManagerRect(target.bounds) ?: target.bounds
            val orderedRects = BlockingControlsPlacement.order(
                target = layoutTarget,
                visibleRects = layoutRects,
                minWidth = MIN_CARD_WIDTH_PX,
                minHeight = MIN_CARD_HEIGHT_PX
            )
            orderedRects.mapIndexed { index, rect -> OverlayPiece(target, rect, showControls = index == 0) }
        }
        val signature = pieces.joinToString("|") { piece ->
            "${piece.target.windowId}:${piece.target.reason}:${piece.rect}:${piece.showControls}"
        } + ":${graceStatus.uiSignature()}"
        if (signature != lastSignature) {
            clearBlockingViews()
            lastSignature = signature
            val allPiecesAttached = pieces.map { attachPiece(it, graceStatus) }.all { it }
            if (!allPiecesAttached) {
                clearBlockingViews()
                lastSignature = null
            }
            BlockingOverlayStateStore.setVisible(pieces.isNotEmpty() && allPiecesAttached)
        } else {
            blockingViews.forEachIndexed { index, view ->
                val piece = pieces.getOrNull(index) ?: return@forEachIndexed
                (view as? OneHandedTouchOverlayContainer)?.updateTransform(
                    windowLeft = piece.rect.left,
                    windowTop = piece.rect.top,
                    displayTransform = piece.target.displayTransform
                )
            }
        }

        when (graceStatus) {
            is AppLimitGraceStatus.Active -> showGraceCountdown(graceStatus.endMs)
            AppLimitGraceStatus.NormalAvailable,
            is AppLimitGraceStatus.Cooldown -> clearGraceCountdown()
        }
    }

    fun clear() {
        clearBlockingViews()
        clearGraceCountdown()
        BlockingOverlayStateStore.setVisible(false)
    }

    private fun clearBlockingViews() {
        contentControllers.forEach(ActiveOverlayContentController::dispose)
        contentControllers.clear()
        blockingViews.forEach { view ->
            runCatching { windowManager.removeViewImmediate(view) }
        }
        blockingViews.clear()
        lastSignature = null
    }

    private fun attachPiece(
        piece: OverlayPiece,
        graceStatus: AppLimitGraceStatus
    ): Boolean {
        val view = createPieceView(piece, graceStatus)
        val params = WindowManager.LayoutParams(
            piece.rect.width,
            piece.rect.height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = piece.rect.left
            y = piece.rect.top
        }
        return runCatching {
            windowManager.addView(view, params)
            blockingViews += view
        }.isSuccess
    }

    @SuppressLint("InflateParams")
    private fun createPieceView(
        piece: OverlayPiece,
        graceStatus: AppLimitGraceStatus
    ): View {
        if (piece.showControls && piece.rect.width >= MIN_CARD_WIDTH_PX &&
            piece.rect.height >= MIN_CARD_HEIGHT_PX
        ) {
            val contentView = LayoutInflater.from(service).inflate(R.layout.overlay_active, null).apply {
                contentDescription = service.getString(R.string.blocking_overlay_content_description)
                contentControllers += ActiveOverlayContentController(
                    context = service,
                    handler = Handler(Looper.getMainLooper()),
                    rootView = this,
                    timeText = null,
                    requiresCloseDelay = ActiveOverlayTrigger.APP_BLOCK.requiresCloseDelay,
                    onClose = onClose,
                    onOpenBrickMode = onOpenBrickMode,
                    graceControls = graceStatus.controlsFor(piece.target.reason)
                )
            }
            return OneHandedTouchOverlayContainer(
                context = service,
                windowLeft = piece.rect.left,
                windowTop = piece.rect.top,
                displayTransform = piece.target.displayTransform
            ).apply {
                addView(
                    contentView,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                )
            }
        }

        return FrameLayout(service).apply {
            setBackgroundColor(service.getColor(R.color.graphite_overlay_background))
            contentDescription = service.getString(R.string.blocking_overlay_content_description)
            isClickable = true
            setOnTouchListener { view, event ->
                if (event.action == MotionEvent.ACTION_UP) view.performClick()
                true
            }
        }
    }

    private fun AppLimitGraceStatus.controlsFor(reason: BlockReason): AppLimitGraceControls? {
        if (reason == BlockReason.BRICK_MODE) return null
        return when (this) {
            AppLimitGraceStatus.NormalAvailable -> AppLimitGraceControls(
                optionsMinutes = APP_LIMIT_GRACE_MINUTES,
                emergencyAvailable = true,
                onStartNormal = onStartNormalGrace,
                onStartEmergency = onStartEmergencyGrace
            )
            is AppLimitGraceStatus.Cooldown -> {
                val nowMs = System.currentTimeMillis()
                AppLimitGraceControls(
                    cooldownRemainingMs = endMs - nowMs,
                    emergencyAvailable = emergencyAvailable,
                    nextEmergencyRemainingMs = nextEmergencyAtMs?.let { it - nowMs },
                    onStartEmergency = onStartEmergencyGrace
                )
            }
            is AppLimitGraceStatus.Active -> null
        }
    }

    private fun AppLimitGraceStatus.uiSignature(): String = when (this) {
        AppLimitGraceStatus.NormalAvailable -> "normal"
        is AppLimitGraceStatus.Active -> "active:$kind:$endMs"
        is AppLimitGraceStatus.Cooldown -> "cooldown:$endMs:$emergencyAvailable:$nextEmergencyAtMs"
    }

    private fun showGraceCountdown(endMs: Long) {
        if (graceCountdownButton != null && graceCountdownEndMs == endMs) return
        clearGraceCountdown()
        graceCountdownEndMs = endMs
        val button = Button(service).apply {
            isAllCaps = false
            textSize = 14f
            setTextColor(service.getColor(R.color.graphite_text_primary))
            backgroundTintList = ColorStateList.valueOf(
                service.getColor(R.color.graphite_surface_elevated)
            )
            contentDescription = service.getString(R.string.app_limit_grace_countdown_description)
            setOnClickListener { onEndGrace() }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            dp(GRACE_COUNTDOWN_HEIGHT_DP),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(GRACE_COUNTDOWN_TOP_MARGIN_DP)
        }
        val attached = runCatching { windowManager.addView(button, params) }.isSuccess
        if (!attached) {
            graceCountdownEndMs = 0L
            return
        }
        graceCountdownButton = button
        updateGraceCountdownRunnable.run()
    }

    private fun clearGraceCountdown() {
        mainHandler.removeCallbacks(updateGraceCountdownRunnable)
        graceCountdownButton?.let { view ->
            runCatching { windowManager.removeViewImmediate(view) }
        }
        graceCountdownButton = null
        graceCountdownEndMs = 0L
    }

    private fun formatCountdown(remainingMs: Long): String {
        val totalSeconds = ((remainingMs + 999L) / 1_000L).coerceAtLeast(0L)
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        return "%d:%02d".format(minutes, seconds)
    }

    private fun dp(value: Int): Int =
        (value * service.resources.displayMetrics.density).toInt()

    private data class OverlayPiece(
        val target: BlockTarget,
        val rect: ScreenRect,
        val showControls: Boolean
    )

    private companion object {
        const val MIN_OVERLAY_EDGE_PX = 2
        const val MIN_CARD_WIDTH_PX = 280
        const val MIN_CARD_HEIGHT_PX = 220
        const val GRACE_COUNTDOWN_TICK_MS = 1_000L
        const val GRACE_COUNTDOWN_HEIGHT_DP = 48
        const val GRACE_COUNTDOWN_TOP_MARGIN_DP = 18
    }
}

// Facebook 588 labels the Home toolbar search button "Search"; older builds use
// "Search Facebook". Either still requires the selected Home tab and logo.
internal fun isFacebookToolbarSearchDescription(description: String?): Boolean =
    description == "search facebook" || description == "search"

/**
 * Facebook Home is confirmed by its selected tab and toolbar. Scrolling Home hides both
 * bars, and Groups also hides them while showing the same post controls. So feed controls
 * (the stories tray or a post's Hide button) keep Home only for the window where Home was
 * last confirmed. Any visible tab without the Home toolbar (Groups, menu, other tabs) ends it.
 */
internal class FacebookHomeMemory {
    private var windowId: Int? = null

    fun resolve(
        windowId: Int,
        confirmedHome: Boolean,
        tabBarVisible: Boolean,
        feedControlsVisible: Boolean
    ): Boolean {
        when {
            confirmedHome -> this.windowId = windowId
            tabBarVisible || this.windowId != windowId -> this.windowId = null
        }
        return confirmedHome || (this.windowId == windowId && !tabBarVisible && feedControlsVisible)
    }

    fun clear() {
        windowId = null
    }
}

@SuppressLint("ViewConstructor")
private class OneHandedTouchOverlayContainer(
    context: Context,
    private var windowLeft: Int,
    private var windowTop: Int,
    private var displayTransform: WindowDisplayTransform
) : FrameLayout(context) {
    private var activeGestureRemap = OneHandedTouchRemap.IDENTITY
    private val touchMatrix = Matrix()

    fun updateTransform(
        windowLeft: Int,
        windowTop: Int,
        displayTransform: WindowDisplayTransform
    ) {
        this.windowLeft = windowLeft
        this.windowTop = windowTop
        this.displayTransform = displayTransform
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            activeGestureRemap = OneHandedTouchOffsetPolicy.resolveRemap(
                eventX = ev.x,
                eventY = ev.y,
                rawX = ev.rawX,
                rawY = ev.rawY,
                windowLeft = windowLeft,
                windowTop = windowTop,
                transform = displayTransform
            )
        }
        val remap = activeGestureRemap
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
            activeGestureRemap = OneHandedTouchRemap.IDENTITY
        }
        if (remap.isIdentity) {
            return super.dispatchTouchEvent(ev)
        }
        touchMatrix.setScale(remap.scaleX, remap.scaleY)
        touchMatrix.postTranslate(remap.translateX, remap.translateY)
        val adjusted = MotionEvent.obtain(ev)
        return try {
            adjusted.transform(touchMatrix)
            super.dispatchTouchEvent(adjusted)
        } finally {
            adjusted.recycle()
        }
    }
}
