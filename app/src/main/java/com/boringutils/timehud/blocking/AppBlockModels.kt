package com.boringutils.timehud.blocking

import kotlin.math.abs
import kotlin.math.roundToInt

internal const val YOUTUBE_PACKAGE = "com.google.android.youtube"
internal const val INSTAGRAM_PACKAGE = "com.instagram.android"
internal const val FACEBOOK_PACKAGE = "com.facebook.katana"
internal const val FACEBOOK_LITE_PACKAGE = "com.facebook.lite"
internal const val SNAPCHAT_PACKAGE = "com.snapchat.android"
internal const val X_PACKAGE = "com.twitter.android"

internal data class AppBlockRule(
    val packageName: String,
    val dailyLimitMinutes: Int? = null,
    val blockedSurfaces: Set<AppSurface> = emptySet(),
    val allowMessages: Boolean = true,
    val browserInstagramTest: Boolean = false,
    val browserFacebook: Boolean = false
) {
    val isConfigured: Boolean
        get() = dailyLimitMinutes != null || blockedSurfaces.isNotEmpty() || browserInstagramTest ||
                (packageName == FACEBOOK_PACKAGE && browserFacebook)
}

internal enum class AppSurface {
    MESSAGE_INBOX,
    MESSAGE_THREAD,
    SHORTS,
    VIDEO_SEARCH,
    VIDEO_FEED,
    HOME_FEED,
    PICTURE_IN_PICTURE,
    COMMENTS,
    REELS,
    STORIES,
    EXPLORE,
    MARKETPLACE,
    SPOTLIGHT,
    DISCOVER,
    OTHER,
    UNKNOWN
}

internal fun supportedSurfacesFor(packageName: String): List<AppSurface> = when (packageName) {
    YOUTUBE_PACKAGE -> listOf(
        AppSurface.SHORTS,
        AppSurface.VIDEO_SEARCH,
        AppSurface.PICTURE_IN_PICTURE,
        AppSurface.COMMENTS
    )
    INSTAGRAM_PACKAGE -> listOf(
        AppSurface.HOME_FEED,
        AppSurface.STORIES,
        AppSurface.REELS,
        AppSurface.EXPLORE
    )
    FACEBOOK_PACKAGE, FACEBOOK_LITE_PACKAGE -> listOf(
        AppSurface.HOME_FEED,
        AppSurface.STORIES,
        AppSurface.REELS,
        AppSurface.MARKETPLACE
    )
    SNAPCHAT_PACKAGE -> listOf(AppSurface.SPOTLIGHT, AppSurface.DISCOVER, AppSurface.STORIES)
    X_PACKAGE -> listOf(AppSurface.EXPLORE, AppSurface.VIDEO_FEED)
    else -> emptyList()
}

internal fun migrateSnapchatDiscoverSurfaces(surfaces: Set<AppSurface>): Set<AppSurface> =
    if (AppSurface.STORIES in surfaces) surfaces + AppSurface.DISCOVER else surfaces

internal enum class BlockReason {
    BRICK_MODE,
    DAILY_LIMIT,
    MESSAGE_INBOX,
    SHORTS,
    VIDEO_SEARCH,
    VIDEO_FEED,
    HOME_FEED,
    PICTURE_IN_PICTURE,
    COMMENTS,
    REELS,
    STORIES,
    EXPLORE,
    MARKETPLACE,
    SPOTLIGHT,
    DISCOVER
}

internal sealed interface BlockDecision {
    data object Allow : BlockDecision

    data class Block(val reason: BlockReason) : BlockDecision
}

internal object AppBlockDecisionEngine {
    fun decide(
        rule: AppBlockRule,
        focusedUsageMs: Long,
        surface: AppSurface
    ): BlockDecision {
        if (rule.allowMessages && (
            surface == AppSurface.MESSAGE_THREAD ||
                (rule.packageName == INSTAGRAM_PACKAGE && surface == AppSurface.MESSAGE_INBOX)
            )
        ) {
            return BlockDecision.Allow
        }
        if (surface in rule.blockedSurfaces) {
            return BlockDecision.Block(surface.blockReason())
        }

        val limitMs = rule.dailyLimitMinutes?.toLong()?.times(60_000L)
        return if (limitMs != null && focusedUsageMs >= limitMs) {
            BlockDecision.Block(BlockReason.DAILY_LIMIT)
        } else {
            BlockDecision.Allow
        }
    }

    private fun AppSurface.blockReason(): BlockReason = when (this) {
        AppSurface.SHORTS -> BlockReason.SHORTS
        AppSurface.VIDEO_SEARCH -> BlockReason.VIDEO_SEARCH
        AppSurface.VIDEO_FEED -> BlockReason.VIDEO_FEED
        AppSurface.HOME_FEED -> BlockReason.HOME_FEED
        AppSurface.PICTURE_IN_PICTURE -> BlockReason.PICTURE_IN_PICTURE
        AppSurface.COMMENTS -> BlockReason.COMMENTS
        AppSurface.REELS -> BlockReason.REELS
        AppSurface.STORIES -> BlockReason.STORIES
        AppSurface.EXPLORE -> BlockReason.EXPLORE
        AppSurface.MARKETPLACE -> BlockReason.MARKETPLACE
        AppSurface.SPOTLIGHT -> BlockReason.SPOTLIGHT
        AppSurface.DISCOVER -> BlockReason.DISCOVER
        AppSurface.MESSAGE_INBOX,
        AppSurface.MESSAGE_THREAD,
        AppSurface.OTHER,
        AppSurface.UNKNOWN -> error("$this is not a blockable surface")
    }
}

internal data class AppUiSignals(
    val labels: Set<String> = emptySet(),
    val selectedLabels: Set<String> = emptySet(),
    val focusedLabels: Set<String> = emptySet(),
    val editableLabels: Set<String> = emptySet(),
    val viewIds: Set<String> = emptySet(),
    val windowTitle: String = "",
    val snapchatFriendStoryNavigation: Boolean = false,
    val isCompactWindow: Boolean = false,
    val instagramContentBounds: ScreenRect? = null,
    val youtubeCommentsPanelOpen: Boolean = false,
    val facebookStoryViewerOpen: Boolean = false,
    val facebookHomeFeedOpen: Boolean = false,
    val facebookTabBarVisible: Boolean = false,
    val facebookFeedControlsVisible: Boolean = false,
    val facebookHomeBounds: ScreenRect? = null
) {
    fun hasLabel(vararg candidates: String): Boolean =
        candidates.any { candidate -> labels.any { it == candidate || it.startsWith("$candidate ") } }

    fun hasSelectedLabel(vararg candidates: String): Boolean =
        candidates.any { candidate -> selectedLabels.any { it == candidate || it.startsWith("$candidate ") } }

    fun hasFocusedLabel(vararg candidates: String): Boolean =
        candidates.any { candidate -> focusedLabels.any { it == candidate || it.startsWith("$candidate ") } }

    fun hasEditableLabel(vararg candidates: String): Boolean =
        candidates.any { candidate -> editableLabels.any { it == candidate || it.startsWith("$candidate ") } }

    fun hasViewId(vararg fragments: String): Boolean =
        fragments.any { fragment -> viewIds.any { fragment in it } }

    fun titleContains(vararg fragments: String): Boolean =
        fragments.any { it in windowTitle }
}

internal fun isSnapchatFriendStoryNavigation(viewId: String?, text: CharSequence?): Boolean {
    if (viewId != "chrome_subtitle" && viewId != "$SNAPCHAT_PACKAGE:id/chrome_subtitle") return false
    // Read only the fixed navigation marker; never retain the surrounding identity.
    return text?.toString()?.contains("from quick add", ignoreCase = true) == true
}

internal object AppSurfaceClassifier {
    fun classify(packageName: String, signals: AppUiSignals): AppSurface = when (packageName) {
        YOUTUBE_PACKAGE -> classifyYouTube(signals)
        INSTAGRAM_PACKAGE -> classifyInstagram(signals)
        FACEBOOK_PACKAGE, FACEBOOK_LITE_PACKAGE -> classifyFacebook(signals)
        SNAPCHAT_PACKAGE -> classifySnapchat(signals)
        X_PACKAGE -> classifyX(signals)
        else -> AppSurface.UNKNOWN
    }

    private fun classifyYouTube(signals: AppUiSignals): AppSurface = when {
        signals.titleContains("picture-in-picture", "picture in picture") ||
            signals.hasViewId("picture_in_picture", "pip_controls", "pip_control") ||
            signals.isCompactWindow -> {
            AppSurface.PICTURE_IN_PICTURE
        }
        signals.youtubeCommentsPanelOpen ||
            signals.hasViewId("comments_panel", "comments_sheet", "comment_replies") ||
            signals.hasSelectedLabel("comments") -> AppSurface.COMMENTS
        signals.hasViewId("search_results", "search_query", "search_edit_text") ||
            signals.hasFocusedLabel("search", "search youtube") -> AppSurface.VIDEO_SEARCH
        signals.hasSelectedLabel("shorts") ||
            signals.hasViewId("shorts_player", "reel_watch", "shorts_watch") -> AppSurface.SHORTS
        else -> AppSurface.OTHER
    }

    private fun classifyInstagram(signals: AppUiSignals): AppSurface {
        val messageThreadOpen = signals.hasViewId(
            "direct_thread",
            "message_thread",
            "thread_detail",
            "conversation_view",
            "chat_thread",
            "message_composer",
            "composer_input",
            "message_edit_text"
        ) || signals.hasEditableLabel("message", "write a message", "send message")
        val messagesSelected = signals.hasSelectedLabel("message", "messages", "direct", "inbox")

        return when {
            // Instagram calls its Stories viewer "reel_viewer" and includes a
            // message composer for story replies. Identify it before Messages.
            signals.hasViewId("story_viewer", "stories_viewer", "reel_viewer_root") ||
                signals.hasLabel("story by") -> AppSurface.STORIES
            signals.hasSelectedLabel("reels", "reels tab") -> AppSurface.REELS
            signals.hasSelectedLabel("explore", "search and explore") -> AppSurface.EXPLORE
            messagesSelected && messageThreadOpen -> AppSurface.MESSAGE_THREAD
            messagesSelected -> AppSurface.MESSAGE_INBOX
            // The Home icon is selected even when its tab container is not.
            // Require feed content as well: profiles/posts can retain Home navigation.
            signals.hasSelectedLabel("home") && (
                signals.hasViewId("main_feed_action_bar", "reels_tray_container") ||
                    (signals.hasViewId("sticky_header_list") && signals.hasViewId("row_feed_"))
                ) -> AppSurface.HOME_FEED
            signals.hasViewId("clips_viewer", "reels_viewer") -> AppSurface.REELS
            signals.hasViewId("explore_grid", "explore_feed") -> AppSurface.EXPLORE
            messageThreadOpen -> AppSurface.MESSAGE_THREAD
            signals.hasViewId("direct_inbox", "inbox_container", "thread_list") -> {
                AppSurface.MESSAGE_INBOX
            }
            else -> AppSurface.OTHER
        }
    }

    private fun classifyFacebook(signals: AppUiSignals): AppSurface = when {
        signals.facebookStoryViewerOpen || signals.hasViewId("story_viewer", "stories_viewer") ||
            signals.hasLabel("story by") -> AppSurface.STORIES
        signals.hasSelectedLabel("reels") -> AppSurface.REELS
        signals.hasSelectedLabel("marketplace") -> AppSurface.MARKETPLACE
        // The inspector requires the real selected Home tab and the Home toolbar.
        // A profile/post may retain Home navigation without that toolbar.
        signals.facebookHomeFeedOpen -> AppSurface.HOME_FEED
        signals.hasViewId("reels_tab", "reels_feed", "reels_viewer") ||
            (signals.hasLabel("add a comment", "add a comment...") &&
                signals.hasLabel("original audio", "follow")) -> AppSurface.REELS
        signals.hasViewId("marketplace_tab", "marketplace_feed") -> AppSurface.MARKETPLACE
        else -> AppSurface.OTHER
    }

    private fun classifySnapchat(signals: AppUiSignals): AppSurface = when {
        signals.hasSelectedLabel("spotlight") ||
            signals.hasViewId("spotlight_feed", "spotlight_player", "spotlight_viewer", "spotlight_container") -> {
            AppSurface.SPOTLIGHT
        }
        // Friends-row recommendations and Discover share the public-story viewer.
        // Only navigation/composer controls identify the Friends variant.
        signals.hasViewId("opera_viewer") && (
            signals.snapchatFriendStoryNavigation ||
                signals.hasViewId("story_reply", "reply_to_story") ||
                signals.hasEditableLabel("send a chat", "reply", "send chat")
            ) -> AppSurface.STORIES
        signals.hasViewId("discover_viewer", "discover_player") ||
            (signals.hasViewId("opera_viewer") && signals.hasViewId("chrome_subscribe_button")) -> {
            AppSurface.DISCOVER
        }
        signals.hasSelectedLabel("stories") ||
            signals.hasViewId("stories_feed", "story_viewer", "stories_viewer") -> AppSurface.STORIES
        // The Discover tab/grid is deliberately available until a post opens.
        else -> AppSurface.OTHER
    }

    private fun classifyX(signals: AppUiSignals): AppSurface = when {
        // X exposes this Compose test tag for the immersive, swipeable video player.
        // Match the complete ID so a regular timeline's video-tab button cannot qualify.
        signals.viewIds.any { it == "videotab" || it == "$X_PACKAGE:id/videotab" } -> {
            AppSurface.VIDEO_FEED
        }
        signals.hasSelectedLabel("explore", "search and explore") ||
            signals.hasViewId("explore_tab", "search_timeline", "explore_timeline") -> {
            AppSurface.EXPLORE
        }
        else -> AppSurface.OTHER
    }
}

internal data class ScreenRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val area: Long get() = width.toLong() * height.toLong()

    fun intersection(other: ScreenRect): ScreenRect? {
        val intersection = ScreenRect(
            left = maxOf(left, other.left),
            top = maxOf(top, other.top),
            right = minOf(right, other.right),
            bottom = minOf(bottom, other.bottom)
        )
        return intersection.takeIf { it.area > 0L }
    }

    fun contains(other: ScreenRect): Boolean =
        other.area > 0L &&
            left <= other.left &&
            top <= other.top &&
            right >= other.right &&
            bottom >= other.bottom

    fun subtract(other: ScreenRect): List<ScreenRect> {
        val overlap = intersection(other) ?: return listOf(this)
        return buildList {
            addIfVisible(ScreenRect(left, top, overlap.left, bottom))
            addIfVisible(ScreenRect(overlap.right, top, right, bottom))
            addIfVisible(ScreenRect(overlap.left, top, overlap.right, overlap.top))
            addIfVisible(ScreenRect(overlap.left, overlap.bottom, overlap.right, bottom))
        }
    }

    private fun MutableList<ScreenRect>.addIfVisible(rect: ScreenRect) {
        if (rect.area > 0L) add(rect)
    }
}

internal object VisibleRegionCalculator {
    fun calculate(target: ScreenRect, occluders: List<ScreenRect>): List<ScreenRect> =
        occluders.fold(listOf(target)) { visibleRects, occluder ->
            visibleRects.flatMap { it.subtract(occluder) }
        }
}

internal object BlockingControlsPlacement {
    fun order(
        target: ScreenRect,
        visibleRects: List<ScreenRect>,
        minWidth: Int,
        minHeight: Int
    ): List<ScreenRect> {
        val preferredHeight = maxOf(minHeight, target.height / 4)
        val preferred = visibleRects.filter {
            it.width >= minWidth && it.height >= preferredHeight
        }
        if (preferred.isEmpty()) return visibleRects.sortedByDescending(ScreenRect::area)
        return preferred.sortedWith(compareBy<ScreenRect> { it.top }.thenByDescending { it.area }) +
            visibleRects.filterNot { it in preferred }.sortedByDescending(ScreenRect::area)
    }
}

internal object BlockingOccluderPolicy {
    fun isVolumeControlId(viewId: String): Boolean =
        viewId.contains("volume", ignoreCase = true)

    fun shouldPreserve(
        targetBounds: ScreenRect,
        occluderBounds: ScreenRect,
        isVolumePanel: Boolean = false,
        isUnmappedBackgroundFrame: Boolean = false,
    ): Boolean {
        // Volume-window bounds can include transparent space around the slider;
        // subtracting them unnecessarily resizes the blocking check-in.
        if (isVolumePanel) return false
        // Samsung One-Handed Mode places an unmapped full-screen background window above apps
        // whose bounding box wraps the shrunk target; on API < 33 without getRegionInScreen
        // (or if region extraction falls back), do not let that outer frame erase the target.
        if (isUnmappedBackgroundFrame &&
            occluderBounds.contains(targetBounds) &&
            targetBounds.area < occluderBounds.area
        ) {
            return false
        }
        if (targetBounds.width <= 0 || targetBounds.height <= 0) return true

        val isCompactFloatingBubble =
            occluderBounds.width * 3 <= targetBounds.width &&
                occluderBounds.height * 5 <= targetBounds.height &&
                occluderBounds.area <= targetBounds.area / 20L

        return !isCompactFloatingBubble
    }
}

internal data class DisplayWindowSnapshot(
    val bounds: ScreenRect,
    val occluderRects: List<ScreenRect> = listOf(bounds),
    val isApplication: Boolean = false,
    val isSystem: Boolean = false,
    val isVolumePanel: Boolean = false,
    val isUnmappedBackgroundFrame: Boolean = false,
    val isInPictureInPictureMode: Boolean = false
)

/**
 * Linear display-area transform between logical accessibility node coordinates and
 * physical screen coordinates (for example during Samsung or stock One-Handed Mode).
 */
internal data class WindowDisplayTransform(
    val scaleX: Double = 1.0,
    val scaleY: Double = 1.0,
    val offsetX: Double = 0.0,
    val offsetY: Double = 0.0,
    val clipBounds: ScreenRect? = null
) {
    val isIdentity: Boolean
        get() = abs(scaleX - 1.0) < 1e-6 &&
            abs(scaleY - 1.0) < 1e-6 &&
            abs(offsetX) < 1e-6 &&
            abs(offsetY) < 1e-6

    fun toScreenRect(rect: ScreenRect): ScreenRect? {
        if (rect.area <= 0L) return null
        val mapped = if (isIdentity) {
            rect
        } else {
            ScreenRect(
                left = (offsetX + rect.left * scaleX).roundToInt(),
                top = (offsetY + rect.top * scaleY).roundToInt(),
                right = (offsetX + rect.right * scaleX).roundToInt(),
                bottom = (offsetY + rect.bottom * scaleY).roundToInt()
            )
        }
        return if (clipBounds != null) {
            mapped.intersection(clipBounds)
        } else {
            mapped.takeIf { it.area > 0L }
        }
    }

    /**
     * Inverse-maps physical screen coordinates back into logical display coordinates for
     * WindowManager overlays that inherit the display area's One-Handed matrix.
     */
    fun toWindowManagerRect(rect: ScreenRect): ScreenRect? {
        if (rect.area <= 0L || scaleX <= 0.0 || scaleY <= 0.0) return null
        val source = if (clipBounds != null) {
            rect.intersection(clipBounds) ?: return null
        } else {
            rect
        }
        if (isIdentity) return source
        val left = ((source.left - offsetX) / scaleX).roundToInt().coerceAtLeast(0)
        val top = ((source.top - offsetY) / scaleY).roundToInt().coerceAtLeast(0)
        val right = ((source.right - offsetX) / scaleX).roundToInt()
        val bottom = ((source.bottom - offsetY) / scaleY).roundToInt()
        if (right <= left || bottom <= top) return null
        return ScreenRect(left = left, top = top, right = right, bottom = bottom)
    }

    companion object {
        private const val VIEWPORT_EDGE_TOLERANCE_PX = 4
        private const val MIN_ONE_HAND_SCALE = 0.45
        private const val MAX_ONE_HAND_SCALE = 0.98
        private const val MAX_SCALE_ASPECT_DELTA = 0.05

        val IDENTITY = WindowDisplayTransform()

        fun detect(
            rootBounds: ScreenRect?,
            windowBounds: ScreenRect
        ): WindowDisplayTransform {
            if (windowBounds.area <= 0L ||
                rootBounds == null ||
                rootBounds.area <= 0L ||
                rootBounds == windowBounds ||
                windowBounds.contains(rootBounds)
            ) {
                return IDENTITY
            }
            val scaleX = windowBounds.width.toDouble() / rootBounds.width.toDouble()
            val scaleY = windowBounds.height.toDouble() / rootBounds.height.toDouble()
            if (scaleX < MAX_ONE_HAND_SCALE && scaleY < MAX_ONE_HAND_SCALE && abs(scaleX - scaleY) <= MAX_SCALE_ASPECT_DELTA) {
                return WindowDisplayTransform(
                    scaleX = scaleX,
                    scaleY = scaleY,
                    offsetX = windowBounds.left.toDouble() - rootBounds.left.toDouble() * scaleX,
                    offsetY = windowBounds.top.toDouble() - rootBounds.top.toDouble() * scaleY,
                    clipBounds = windowBounds
                )
            }
            if (rootBounds.width == windowBounds.width &&
                windowBounds.top > rootBounds.top &&
                windowBounds.bottom == rootBounds.bottom
            ) {
                return WindowDisplayTransform(
                    scaleX = 1.0,
                    scaleY = 1.0,
                    offsetX = 0.0,
                    offsetY = (windowBounds.top - rootBounds.top).toDouble(),
                    clipBounds = windowBounds
                )
            }
            return IDENTITY
        }

        fun detectDisplayTransform(
            displayBounds: ScreenRect,
            windows: List<DisplayWindowSnapshot>
        ): WindowDisplayTransform {
            if (displayBounds.area <= 0L) return IDENTITY
            val backgroundFrame = windows.firstOrNull {
                it.isUnmappedBackgroundFrame &&
                    it.bounds.width >= displayBounds.width - VIEWPORT_EDGE_TOLERANCE_PX &&
                    it.bounds.height >= displayBounds.height - VIEWPORT_EDGE_TOLERANCE_PX
            } ?: return IDENTITY

            if (backgroundFrame.occluderRects.size >= 2) {
                val hole = VisibleRegionCalculator
                    .calculate(backgroundFrame.bounds, backgroundFrame.occluderRects)
                    .maxByOrNull { it.area }
                if (hole != null && isUniformlyScaledViewport(hole, displayBounds)) {
                    val refinedApp = windows.firstOrNull { window ->
                        window.isApplication &&
                            !window.isInPictureInPictureMode &&
                            edgesWithinTolerance(window.bounds, hole)
                    }?.bounds
                    val refinedBar = if (refinedApp == null) {
                        windows.firstOrNull { window ->
                            window.isSystem &&
                                !window.isVolumePanel &&
                                !window.isUnmappedBackgroundFrame &&
                                window.bounds.height < window.bounds.width &&
                                abs(window.bounds.left - hole.left) <= VIEWPORT_EDGE_TOLERANCE_PX &&
                                abs(window.bounds.top - hole.top) <= VIEWPORT_EDGE_TOLERANCE_PX &&
                                abs(window.bounds.right - hole.right) <= VIEWPORT_EDGE_TOLERANCE_PX
                        }?.let { bar ->
                            val scale = bar.bounds.width.toDouble() / displayBounds.width.toDouble()
                            ScreenRect(
                                left = bar.bounds.left,
                                top = bar.bounds.top,
                                right = bar.bounds.right,
                                bottom = bar.bounds.top + (displayBounds.height * scale).roundToInt()
                            )
                        }
                    } else {
                        null
                    }
                    return fromScaledViewport(displayBounds, refinedApp ?: refinedBar ?: hole)
                }
            }

            val fallbackApp = windows
                .filter {
                    it.isApplication &&
                        !it.isInPictureInPictureMode &&
                        isUniformlyScaledViewport(it.bounds, displayBounds)
                }
                .maxByOrNull { it.bounds.area }
            if (fallbackApp != null) {
                return fromScaledViewport(displayBounds, fallbackApp.bounds)
            }

            val fallbackBar = windows.firstOrNull { window ->
                window.isSystem &&
                    !window.isVolumePanel &&
                    !window.isUnmappedBackgroundFrame &&
                    window.bounds.height in 1..(displayBounds.height / 5) &&
                    window.bounds.height < window.bounds.width &&
                    (window.bounds.width.toDouble() / displayBounds.width.toDouble()) in MIN_ONE_HAND_SCALE..MAX_ONE_HAND_SCALE
            }
            if (fallbackBar != null) {
                val scale = fallbackBar.bounds.width.toDouble() / displayBounds.width.toDouble()
                val viewport = ScreenRect(
                    left = fallbackBar.bounds.left,
                    top = fallbackBar.bounds.top,
                    right = fallbackBar.bounds.right,
                    bottom = fallbackBar.bounds.top + (displayBounds.height * scale).roundToInt()
                )
                return fromScaledViewport(displayBounds, viewport)
            }
            return IDENTITY
        }

        fun detectForWindow(
            displayBounds: ScreenRect,
            rootBoundsInWindow: ScreenRect?,
            rootBoundsInScreen: ScreenRect?,
            windowBounds: ScreenRect
        ): WindowDisplayTransform {
            val fromScreenNodes = detect(rootBoundsInScreen, windowBounds)
            if (!fromScreenNodes.isIdentity) return fromScreenNodes

            if (displayBounds.area > 0L &&
                rootBoundsInWindow != null &&
                rootBoundsInWindow.area > 0L &&
                windowBounds.area > 0L
            ) {
                if (rootBoundsInWindow.width >= displayBounds.width - VIEWPORT_EDGE_TOLERANCE_PX &&
                    rootBoundsInWindow.height >= displayBounds.height - VIEWPORT_EDGE_TOLERANCE_PX &&
                    isUniformlyScaledViewport(windowBounds, displayBounds)
                ) {
                    return fromScaledViewport(displayBounds, windowBounds)
                }
                if (rootBoundsInWindow.width == windowBounds.width &&
                    rootBoundsInWindow.height > windowBounds.height &&
                    windowBounds.top > displayBounds.top &&
                    windowBounds.bottom == displayBounds.bottom
                ) {
                    return WindowDisplayTransform(
                        scaleX = 1.0,
                        scaleY = 1.0,
                        offsetX = 0.0,
                        offsetY = (windowBounds.top - displayBounds.top).toDouble(),
                        clipBounds = windowBounds
                    )
                }
            }
            return IDENTITY
        }

        private fun isUniformlyScaledViewport(
            viewport: ScreenRect,
            displayBounds: ScreenRect
        ): Boolean {
            if (displayBounds.area <= 0L || viewport.area <= 0L) return false
            val scaleX = viewport.width.toDouble() / displayBounds.width.toDouble()
            val scaleY = viewport.height.toDouble() / displayBounds.height.toDouble()
            return scaleX in MIN_ONE_HAND_SCALE..MAX_ONE_HAND_SCALE &&
                scaleY in MIN_ONE_HAND_SCALE..MAX_ONE_HAND_SCALE &&
                abs(scaleX - scaleY) <= MAX_SCALE_ASPECT_DELTA
        }

        private fun fromScaledViewport(
            displayBounds: ScreenRect,
            viewport: ScreenRect
        ): WindowDisplayTransform {
            val scaleX = viewport.width.toDouble() / displayBounds.width.toDouble()
            val scaleY = viewport.height.toDouble() / displayBounds.height.toDouble()
            return WindowDisplayTransform(
                scaleX = scaleX,
                scaleY = scaleY,
                offsetX = viewport.left.toDouble() - displayBounds.left.toDouble() * scaleX,
                offsetY = viewport.top.toDouble() - displayBounds.top.toDouble() * scaleY,
                clipBounds = viewport
            )
        }

        private fun edgesWithinTolerance(
            candidate: ScreenRect,
            hole: ScreenRect
        ): Boolean =
            abs(candidate.left - hole.left) <= VIEWPORT_EDGE_TOLERANCE_PX &&
                abs(candidate.top - hole.top) <= VIEWPORT_EDGE_TOLERANCE_PX &&
                abs(candidate.right - hole.right) <= VIEWPORT_EDGE_TOLERANCE_PX &&
                abs(candidate.bottom - hole.bottom) <= VIEWPORT_EDGE_TOLERANCE_PX
    }
}

internal object WindowCoordinateMapper {
    fun mapToWindow(
        rect: ScreenRect,
        rootBounds: ScreenRect?,
        windowBounds: ScreenRect
    ): ScreenRect? {
        if (windowBounds.area <= 0L) return null
        val mapped = WindowDisplayTransform.detect(rootBounds, windowBounds)
            .toScreenRect(rect) ?: return null
        return mapped.intersection(windowBounds)
    }
}

internal data class OneHandedTouchRemap(
    val scaleX: Float,
    val scaleY: Float,
    val translateX: Float,
    val translateY: Float
) {
    val isIdentity: Boolean
        get() = abs(scaleX - 1f) < 1e-4f &&
            abs(scaleY - 1f) < 1e-4f &&
            abs(translateX) < 1e-3f &&
            abs(translateY) < 1e-3f

    fun mapPoint(x: Float, y: Float): Pair<Float, Float> =
        (x * scaleX + translateX) to (y * scaleY + translateY)

    companion object {
        val IDENTITY = OneHandedTouchRemap(1f, 1f, 0f, 0f)
    }
}

internal object OneHandedTouchOffsetPolicy {
    private const val TOLERANCE_PX = 6f

    /**
     * Detects when an OEM One-Handed input path delivers unscaled or unshifted coordinates
     * to a TYPE_ACCESSIBILITY_OVERLAY whose SurfaceFlinger layer is transformed by [transform],
     * returning the affine [OneHandedTouchRemap] that maps incoming MotionEvent coordinates
     * into rendered view-local coordinates (for both taps and 1:1 dragging/scrolling).
     * Returns [OneHandedTouchRemap.IDENTITY] when InputDispatcher already maps touches properly.
     */
    fun resolveRemap(
        eventX: Float,
        eventY: Float,
        rawX: Float,
        rawY: Float,
        windowLeft: Int,
        windowTop: Int,
        transform: WindowDisplayTransform
    ): OneHandedTouchRemap {
        if (transform.isIdentity || transform.scaleX <= 0.0 || transform.scaleY <= 0.0) {
            return OneHandedTouchRemap.IDENTITY
        }

        val leftF = windowLeft.toFloat()
        val topF = windowTop.toFloat()
        val invScaleX = (1.0 / transform.scaleX).toFloat()
        val invScaleY = (1.0 / transform.scaleY).toFloat()
        val logicalRawX = ((rawX - transform.offsetX) / transform.scaleX).toFloat()
        val logicalRawY = ((rawY - transform.offsetY) / transform.scaleY).toFloat()
        val expectedViewX = logicalRawX - leftF
        val expectedViewY = logicalRawY - topF

        val errProper = abs(eventX - expectedViewX) + abs(eventY - expectedViewY)
        if (errProper <= TOLERANCE_PX) return OneHandedTouchRemap.IDENTITY

        val errUnscaledPassthrough = abs(eventX - (rawX - leftF)) + abs(eventY - (rawY - topF))
        val errRawPassthrough = abs(eventX - rawX) + abs(eventY - rawY)
        val errScaledUnshifted = if (windowLeft != 0 || windowTop != 0) {
            abs(eventX - logicalRawX) + abs(eventY - logicalRawY)
        } else {
            Float.MAX_VALUE
        }

        val unscaledRemap = OneHandedTouchRemap(
            scaleX = invScaleX,
            scaleY = invScaleY,
            translateX = ((windowLeft - transform.offsetX) / transform.scaleX - windowLeft).toFloat(),
            translateY = ((windowTop - transform.offsetY) / transform.scaleY - windowTop).toFloat()
        )
        val rawRemap = OneHandedTouchRemap(
            scaleX = invScaleX,
            scaleY = invScaleY,
            translateX = (-transform.offsetX / transform.scaleX - windowLeft).toFloat(),
            translateY = (-transform.offsetY / transform.scaleY - windowTop).toFloat()
        )
        val scaledUnshiftedRemap = OneHandedTouchRemap(
            scaleX = 1f,
            scaleY = 1f,
            translateX = -leftF,
            translateY = -topF
        )

        val candidates = listOf(
            errUnscaledPassthrough to unscaledRemap,
            errRawPassthrough to rawRemap,
            errScaledUnshifted to scaledUnshiftedRemap
        )
        val (bestErr, bestRemap) = candidates.minBy { it.first }
        return if (bestErr <= TOLERANCE_PX && bestErr < errProper) {
            bestRemap
        } else {
            OneHandedTouchRemap.IDENTITY
        }
    }
}

internal object WindowGeometryPolicy {
    private const val COMPACT_WINDOW_RATIO = 0.85f

    fun isCompactWindow(
        windowBounds: ScreenRect,
        rootBounds: ScreenRect?,
        displayWidth: Int,
        displayHeight: Int,
        isInPictureInPictureMode: Boolean = false
    ): Boolean {
        if (isInPictureInPictureMode) return true
        if (displayWidth <= 0 || displayHeight <= 0) return false
        val effectiveBounds = if (
            rootBounds != null &&
            rootBounds.width > windowBounds.width &&
            rootBounds.height > windowBounds.height
        ) {
            rootBounds
        } else {
            windowBounds
        }
        return effectiveBounds.width < displayWidth * COMPACT_WINDOW_RATIO &&
            effectiveBounds.height < displayHeight * COMPACT_WINDOW_RATIO
    }
}
