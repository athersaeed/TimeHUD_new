package com.boringutils.timehud.blocking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AppBlockingTest {
    @Test fun facebook_home_requires_verified_toolbar_and_keeps_section_priority() {
        val home = AppUiSignals(facebookHomeFeedOpen = true, selectedLabels = setOf("home"))
        assertEquals(AppSurface.HOME_FEED, AppSurfaceClassifier.classify(FACEBOOK_PACKAGE, home))
        assertEquals(AppSurface.OTHER, AppSurfaceClassifier.classify(FACEBOOK_PACKAGE,
            AppUiSignals(selectedLabels = setOf("home"), labels = setOf("facebook logo", "search facebook"))))
        assertEquals(AppSurface.HOME_FEED, AppSurfaceClassifier.classify(FACEBOOK_PACKAGE,
            home.copy(viewIds = setOf("reels_feed", "marketplace_feed"))))
        assertEquals(AppSurface.STORIES, AppSurfaceClassifier.classify(FACEBOOK_PACKAGE,
            home.copy(facebookStoryViewerOpen = true)))
        assertEquals(AppSurface.REELS, AppSurfaceClassifier.classify(FACEBOOK_PACKAGE,
            home.copy(selectedLabels = setOf("reels"))))
        assertEquals(AppSurface.MARKETPLACE, AppSurfaceClassifier.classify(FACEBOOK_PACKAGE,
            home.copy(selectedLabels = setOf("marketplace"))))
    }

    @Test fun facebook_toolbar_search_accepts_current_and_legacy_labels_only() {
        assertTrue(isFacebookToolbarSearchDescription("search"))
        assertTrue(isFacebookToolbarSearchDescription("search facebook"))
        listOf(null, "", "search marketplace", "search reels", "searching").forEach {
            assertFalse(isFacebookToolbarSearchDescription(it))
        }
    }

    @Test fun facebook_feed_controls_keep_home_only_after_confirmed_home_in_same_window() {
        val memory = FacebookHomeMemory()
        fun step(window: Int = 1, confirmed: Boolean = false, tabs: Boolean = false, feed: Boolean = false) =
            memory.resolve(window, confirmed, tabs, feed)
        // Groups/unknown feed with hidden bars and Hide post, never confirmed as Home.
        assertFalse(step(feed = true))
        // Confirmed Home, then scrolled with bars hidden.
        assertTrue(step(confirmed = true, tabs = true, feed = true))
        assertTrue(step(feed = true))
        // A frame without feed controls is not blocked but does not forget Home.
        assertFalse(step())
        assertTrue(step(feed = true))
        // Another window does not inherit Home.
        assertFalse(step(window = 2, feed = true))
        assertFalse(step(feed = true))
        // Visible tabs without the Home toolbar (menu, Groups tabs, Profile) end it.
        assertTrue(step(confirmed = true, tabs = true))
        assertFalse(step(tabs = true, feed = true))
        assertFalse(step(feed = true))
        // clear() forgets Home.
        assertTrue(step(confirmed = true, tabs = true))
        memory.clear()
        assertFalse(step(feed = true))
    }

    @Test fun facebook_home_is_a_shared_opt_in_section() {
        for (pkg in listOf(FACEBOOK_PACKAGE, FACEBOOK_LITE_PACKAGE)) {
            assertTrue(AppSurface.HOME_FEED in supportedSurfacesFor(pkg))
            assertFalse(AppSurface.HOME_FEED in AppBlockRule(pkg).blockedSurfaces)
        }
        val rule = AppBlockRule(FACEBOOK_PACKAGE, blockedSurfaces = setOf(AppSurface.HOME_FEED), browserFacebook = true)
        assertEquals(BlockDecision.Block(BlockReason.HOME_FEED),
            AppBlockDecisionEngine.decide(rule, 0L, AppSurface.HOME_FEED))
        assertEquals(BlockDecision.Block(BlockReason.HOME_FEED),
            BrowserFacebookClassifier.decision(AppSurface.HOME_FEED, rule.blockedSurfaces))
        listOf(AppSurface.REELS, AppSurface.STORIES, AppSurface.MARKETPLACE, AppSurface.OTHER).forEach {
            assertEquals(BlockDecision.Allow, AppBlockDecisionEngine.decide(rule, 0L, it))
            assertEquals(BlockDecision.Allow, BrowserFacebookClassifier.decision(it, rule.blockedSurfaces))
        }
    }

    @Test
    fun instagram_home_requires_selected_navigation_and_visible_feed_content() {
        listOf(setOf("main_feed_action_bar"), setOf("reels_tray_container"),
            setOf("sticky_header_list", "row_feed_button_like")).forEach { ids ->
            assertEquals(AppSurface.HOME_FEED, AppSurfaceClassifier.classify(INSTAGRAM_PACKAGE,
                AppUiSignals(selectedLabels = setOf("home"), viewIds = ids)))
            assertEquals(AppSurface.OTHER, AppSurfaceClassifier.classify(INSTAGRAM_PACKAGE,
                AppUiSignals(labels = setOf("home"), viewIds = ids + "feed_tab")))
        }
        assertEquals(AppSurface.OTHER, AppSurfaceClassifier.classify(INSTAGRAM_PACKAGE,
            AppUiSignals(selectedLabels = setOf("home"), viewIds = setOf("profile_header"))))
    }

    @Test
    fun instagram_active_sections_beat_retained_home_feed_markers() {
        val retained = setOf("main_feed_action_bar", "reels_tray_container", "feed_tab")
        mapOf("messages" to AppSurface.MESSAGE_INBOX, "reels" to AppSurface.REELS,
            "explore" to AppSurface.EXPLORE).forEach { (selected, expected) ->
            assertEquals(expected, AppSurfaceClassifier.classify(INSTAGRAM_PACKAGE,
                AppUiSignals(selectedLabels = setOf(selected), viewIds = retained)))
        }
        assertEquals(AppSurface.STORIES, AppSurfaceClassifier.classify(INSTAGRAM_PACKAGE,
            AppUiSignals(selectedLabels = setOf("home"),
                viewIds = retained + "reel_viewer_root")))
        assertEquals(AppSurface.HOME_FEED, AppSurfaceClassifier.classify(INSTAGRAM_PACKAGE,
            AppUiSignals(selectedLabels = setOf("home"),
                viewIds = retained + setOf("direct_inbox", "clips_viewer", "explore_grid"))))
    }

    @Test
    fun home_feed_rule_blocks_only_home_and_preserves_message_exemption() {
        val homeRule = rule(INSTAGRAM_PACKAGE, blockedSurfaces = setOf(AppSurface.HOME_FEED))
        assertTrue(homeRule.isConfigured)
        assertEquals(BlockDecision.Block(BlockReason.HOME_FEED),
            AppBlockDecisionEngine.decide(homeRule, 0L, AppSurface.HOME_FEED))
        listOf(AppSurface.MESSAGE_INBOX, AppSurface.MESSAGE_THREAD, AppSurface.REELS,
            AppSurface.STORIES, AppSurface.EXPLORE, AppSurface.OTHER).forEach { surface ->
            assertEquals(BlockDecision.Allow, AppBlockDecisionEngine.decide(homeRule, 0L, surface))
        }
        assertEquals(BlockDecision.Allow, AppBlockDecisionEngine.decide(
            homeRule.copy(blockedSurfaces = emptySet()), 0L, AppSurface.HOME_FEED))
        assertEquals(BlockDecision.Allow, AppBlockDecisionEngine.decide(
            homeRule.copy(dailyLimitMinutes = 1), 120_000L, AppSurface.MESSAGE_INBOX))
    }

    @Test
    fun messages_exemption_wins_after_daily_limit() {
        val decision = AppBlockDecisionEngine.decide(
            rule = rule(
                packageName = INSTAGRAM_PACKAGE,
                dailyLimitMinutes = 10,
                blockedSurfaces = setOf(AppSurface.REELS, AppSurface.STORIES)
            ),
            focusedUsageMs = 11 * 60_000L,
            surface = AppSurface.MESSAGE_THREAD
        )

        assertEquals(BlockDecision.Allow, decision)
    }

    @Test
    fun configured_surface_blocks_before_daily_limit() {
        val rule = rule(
            packageName = YOUTUBE_PACKAGE,
            dailyLimitMinutes = 60,
            blockedSurfaces = setOf(AppSurface.SHORTS)
        )

        assertEquals(
            BlockDecision.Block(BlockReason.SHORTS),
            AppBlockDecisionEngine.decide(rule, focusedUsageMs = 0L, AppSurface.SHORTS)
        )
    }

    @Test
    fun daily_limit_blocks_other_app_surfaces_at_boundary() {
        val rule = rule(packageName = "example.app", dailyLimitMinutes = 15)

        assertEquals(
            BlockDecision.Allow,
            AppBlockDecisionEngine.decide(rule, 15 * 60_000L - 1L, AppSurface.UNKNOWN)
        )
        assertEquals(
            BlockDecision.Block(BlockReason.DAILY_LIMIT),
            AppBlockDecisionEngine.decide(rule, 15 * 60_000L, AppSurface.UNKNOWN)
        )
    }

    @Test
    fun active_grace_bypasses_daily_limits_and_section_blocks_but_not_brick_mode() {
        val activeGrace = AppLimitGraceStatus.Active(
            kind = AppLimitGraceKind.NORMAL,
            endMs = 20_000L
        )

        assertEquals(
            BlockDecision.Allow,
            AppLimitGracePolicy.applyTo(
                BlockDecision.Block(BlockReason.DAILY_LIMIT),
                activeGrace
            )
        )
        assertEquals(
            BlockDecision.Allow,
            AppLimitGracePolicy.applyTo(
                BlockDecision.Block(BlockReason.REELS),
                activeGrace
            )
        )
        assertEquals(
            BlockDecision.Allow,
            AppLimitGracePolicy.applyTo(
                BlockDecision.Block(BlockReason.MESSAGE_INBOX),
                activeGrace
            )
        )
        assertEquals(
            BlockDecision.Block(BlockReason.BRICK_MODE),
            AppLimitGracePolicy.applyTo(
                BlockDecision.Block(BlockReason.BRICK_MODE),
                activeGrace
            )
        )
    }

    @Test
    fun normal_grace_is_followed_by_shared_cooldown_and_one_emergency_grace() {
        val nowMs = 1_000_000L
        val normalState = AppLimitGracePolicy.startNormal(
            usagePeriodStartMs = 0L,
            durationMinutes = 10,
            nowMs = nowMs
        )
        assertEquals(
            AppLimitGraceStatus.Active(AppLimitGraceKind.NORMAL, nowMs + 10 * 60_000L),
            AppLimitGracePolicy.status(normalState, nowMs)
        )

        val afterNormalMs = nowMs + 10 * 60_000L
        assertEquals(
            AppLimitGraceStatus.Cooldown(
                endMs = afterNormalMs + 30 * 60_000L,
                emergencyAvailable = true
            ),
            AppLimitGracePolicy.status(normalState, afterNormalMs)
        )

        val emergencyState = AppLimitGracePolicy.startEmergency(normalState, afterNormalMs)
        assertEquals(
            AppLimitGraceStatus.Active(
                AppLimitGraceKind.EMERGENCY,
                afterNormalMs + 3 * 60_000L
            ),
            AppLimitGracePolicy.status(emergencyState, afterNormalMs)
        )
        assertEquals(
            AppLimitGraceStatus.Cooldown(
                endMs = afterNormalMs + 33 * 60_000L,
                emergencyAvailable = false,
                nextEmergencyAtMs = null
            ),
            AppLimitGracePolicy.status(emergencyState, afterNormalMs + 3 * 60_000L)
        )
        assertEquals(
            AppLimitGraceStatus.NormalAvailable,
            AppLimitGracePolicy.status(emergencyState, afterNormalMs + 33 * 60_000L)
        )
    }

    @Test
    fun ending_normal_grace_early_starts_cooldown_from_that_time() {
        val nowMs = 2_000_000L
        val normalState = AppLimitGracePolicy.startNormal(
            usagePeriodStartMs = 0L,
            durationMinutes = 30,
            nowMs = nowMs
        )
        val endedAtMs = nowMs + 5 * 60_000L
        val endedState = AppLimitGracePolicy.endActiveGrace(normalState, endedAtMs)

        assertEquals(
            AppLimitGraceStatus.Cooldown(
                endMs = endedAtMs + 30 * 60_000L,
                emergencyAvailable = true
            ),
            AppLimitGracePolicy.status(endedState, endedAtMs)
        )
    }

    @Test
    fun grace_cooldown_options_cover_30m_to_12h_in_15m_steps() {
        val options = AppLimitGraceSettings.COOLDOWN_OPTIONS_MINUTES
        assertEquals(47, options.size)
        assertEquals(30, options.first())
        assertEquals(45, options[1])
        assertEquals(60, options[2])
        assertEquals(75, options[3])
        assertEquals(720, options.last())
        assertTrue(options.zipWithNext().all { (a, b) -> b - a == 15 })
    }

    @Test
    fun grace_cooldown_normalization_accepts_valid_steps_and_falls_back_to_default() {
        assertEquals(30, AppLimitGraceSettings.normalizeCooldownMinutes(30))
        assertEquals(45, AppLimitGraceSettings.normalizeCooldownMinutes(45))
        assertEquals(60, AppLimitGraceSettings.normalizeCooldownMinutes(60))
        assertEquals(75, AppLimitGraceSettings.normalizeCooldownMinutes(75))
        assertEquals(720, AppLimitGraceSettings.normalizeCooldownMinutes(720))

        assertEquals(30, AppLimitGraceSettings.normalizeCooldownMinutes(0))
        assertEquals(30, AppLimitGraceSettings.normalizeCooldownMinutes(15))
        assertEquals(30, AppLimitGraceSettings.normalizeCooldownMinutes(31))
        assertEquals(30, AppLimitGraceSettings.normalizeCooldownMinutes(735))
        assertEquals(30, AppLimitGraceSettings.normalizeCooldownMinutes(-45))
    }

    @Test
    fun grace_cooldown_duration_formats_minutes_and_hours() {
        assertEquals("30m", formatGraceCooldownDuration(30))
        assertEquals("45m", formatGraceCooldownDuration(45))
        assertEquals("1h", formatGraceCooldownDuration(60))
        assertEquals("1h 15m", formatGraceCooldownDuration(75))
        assertEquals("12h", formatGraceCooldownDuration(720))
    }

    @Test
    fun normal_grace_and_early_end_use_configured_cooldown_duration() {
        val nowMs = 3_000_000L
        val normalState = AppLimitGracePolicy.startNormal(
            usagePeriodStartMs = 0L,
            durationMinutes = 10,
            nowMs = nowMs,
            cooldownMinutes = 75
        )
        val afterNormalMs = nowMs + 10 * 60_000L
        assertEquals(
            AppLimitGraceStatus.Cooldown(
                endMs = afterNormalMs + 75 * 60_000L,
                emergencyAvailable = true
            ),
            AppLimitGracePolicy.status(normalState, afterNormalMs)
        )

        val endedAtMs = nowMs + 4 * 60_000L
        val endedState = AppLimitGracePolicy.endActiveGrace(
            state = normalState,
            nowMs = endedAtMs,
            cooldownMinutes = 720
        )
        assertEquals(
            AppLimitGraceStatus.Cooldown(
                endMs = endedAtMs + 720 * 60_000L,
                emergencyAvailable = true
            ),
            AppLimitGracePolicy.status(endedState, endedAtMs)
        )
    }

    @Test
    fun cooldown_longer_than_30m_recharges_emergency_grace_every_30m() {
        val nowMs = 4_000_000L
        val normalState = AppLimitGracePolicy.startNormal(
            usagePeriodStartMs = 0L,
            durationMinutes = 10,
            nowMs = nowMs,
            cooldownMinutes = 75
        )
        val cooldownStartMs = nowMs + 10 * 60_000L
        val cooldownEndMs = cooldownStartMs + 75 * 60_000L

        assertEquals(
            AppLimitGraceStatus.Cooldown(
                endMs = cooldownEndMs,
                emergencyAvailable = true,
                nextEmergencyAtMs = null
            ),
            AppLimitGracePolicy.status(normalState, cooldownStartMs)
        )

        val emergency1State = AppLimitGracePolicy.startEmergency(normalState, cooldownStartMs)
        val emergency1EndMs = cooldownStartMs + 3 * 60_000L
        val nextEmergency1AtMs = emergency1EndMs + 30 * 60_000L
        assertEquals(
            AppLimitGraceStatus.Active(AppLimitGraceKind.EMERGENCY, emergency1EndMs),
            AppLimitGracePolicy.status(emergency1State, cooldownStartMs)
        )
        assertEquals(
            AppLimitGraceStatus.Cooldown(
                endMs = cooldownEndMs,
                emergencyAvailable = false,
                nextEmergencyAtMs = nextEmergency1AtMs
            ),
            AppLimitGracePolicy.status(emergency1State, emergency1EndMs)
        )
        assertEquals(
            AppLimitGraceStatus.Cooldown(
                endMs = cooldownEndMs,
                emergencyAvailable = false,
                nextEmergencyAtMs = nextEmergency1AtMs
            ),
            AppLimitGracePolicy.status(emergency1State, nextEmergency1AtMs - 1L)
        )
        assertEquals(
            AppLimitGraceStatus.Cooldown(
                endMs = cooldownEndMs,
                emergencyAvailable = true,
                nextEmergencyAtMs = null
            ),
            AppLimitGracePolicy.status(emergency1State, nextEmergency1AtMs)
        )

        val emergency2State = AppLimitGracePolicy.startEmergency(emergency1State, nextEmergency1AtMs)
        val emergency2EndMs = nextEmergency1AtMs + 3 * 60_000L
        val nextEmergency2AtMs = emergency2EndMs + 30 * 60_000L
        assertEquals(
            AppLimitGraceStatus.Cooldown(
                endMs = cooldownEndMs,
                emergencyAvailable = true,
                nextEmergencyAtMs = null
            ),
            AppLimitGracePolicy.status(emergency2State, nextEmergency2AtMs)
        )

        val emergency3State = AppLimitGracePolicy.startEmergency(emergency2State, nextEmergency2AtMs)
        val emergency3EndMs = nextEmergency2AtMs + 3 * 60_000L
        val emergency3CooldownEndMs = emergency3EndMs + 30 * 60_000L
        assertEquals(
            AppLimitGraceStatus.Cooldown(
                endMs = emergency3CooldownEndMs,
                emergencyAvailable = false,
                nextEmergencyAtMs = null
            ),
            AppLimitGracePolicy.status(emergency3State, emergency3EndMs)
        )
        assertEquals(
            AppLimitGraceStatus.Cooldown(
                endMs = emergency3CooldownEndMs,
                emergencyAvailable = false,
                nextEmergencyAtMs = null
            ),
            AppLimitGracePolicy.status(emergency3State, cooldownEndMs)
        )
        assertEquals(
            AppLimitGraceStatus.NormalAvailable,
            AppLimitGracePolicy.status(emergency3State, emergency3CooldownEndMs)
        )
    }

    @Test
    fun ending_emergency_grace_early_starts_30m_emergency_cooldown_from_end_time() {
        val nowMs = 5_000_000L
        val normalState = AppLimitGracePolicy.startNormal(
            usagePeriodStartMs = 0L,
            durationMinutes = 5,
            nowMs = nowMs,
            cooldownMinutes = 60
        )
        val cooldownStartMs = nowMs + 5 * 60_000L
        val cooldownEndMs = cooldownStartMs + 60 * 60_000L
        val emergencyState = AppLimitGracePolicy.startEmergency(normalState, cooldownStartMs)

        val endedEarlyAtMs = cooldownStartMs + 60_000L
        val endedState = AppLimitGracePolicy.endActiveGrace(emergencyState, endedEarlyAtMs)
        val nextEmergencyAtMs = endedEarlyAtMs + 30 * 60_000L

        assertEquals(
            AppLimitGraceStatus.Cooldown(
                endMs = cooldownEndMs,
                emergencyAvailable = false,
                nextEmergencyAtMs = nextEmergencyAtMs
            ),
            AppLimitGracePolicy.status(endedState, endedEarlyAtMs)
        )
        assertEquals(
            AppLimitGraceStatus.Cooldown(
                endMs = cooldownEndMs,
                emergencyAvailable = true,
                nextEmergencyAtMs = null
            ),
            AppLimitGracePolicy.status(endedState, nextEmergencyAtMs)
        )
    }

    @Test
    fun thirty_minute_cooldown_still_allows_only_one_emergency_grace_even_if_ended_early() {
        val nowMs = 6_000_000L
        val normalState = AppLimitGracePolicy.startNormal(
            usagePeriodStartMs = 0L,
            durationMinutes = 5,
            nowMs = nowMs,
            cooldownMinutes = 30
        )
        val cooldownStartMs = nowMs + 5 * 60_000L
        val cooldownEndMs = cooldownStartMs + 30 * 60_000L
        val emergencyState = AppLimitGracePolicy.startEmergency(normalState, cooldownStartMs)

        val endedEarlyAtMs = cooldownStartMs + 30_000L
        val endedState = AppLimitGracePolicy.endActiveGrace(emergencyState, endedEarlyAtMs)
        val expectedCooldownEndMs = endedEarlyAtMs + 30 * 60_000L
        assertEquals(
            AppLimitGraceStatus.Cooldown(
                endMs = expectedCooldownEndMs,
                emergencyAvailable = false,
                nextEmergencyAtMs = null
            ),
            AppLimitGracePolicy.status(endedState, expectedCooldownEndMs - 1L)
        )
        assertEquals(
            AppLimitGraceStatus.NormalAvailable,
            AppLimitGracePolicy.status(endedState, expectedCooldownEndMs)
        )
    }

    @Test
    fun emergency_grace_started_near_end_of_cooldown_enforces_30m_wait_before_normal_grace() {
        val nowMs = 7_000_000L
        val normalState = AppLimitGracePolicy.startNormal(
            usagePeriodStartMs = 0L,
            durationMinutes = 5,
            nowMs = nowMs,
            cooldownMinutes = 45
        )
        val cooldownStartMs = nowMs + 5 * 60_000L
        val cooldownEndMs = cooldownStartMs + 45 * 60_000L
        val nearEndMs = cooldownEndMs - 60_000L
        val emergencyState = AppLimitGracePolicy.startEmergency(normalState, nearEndMs)
        val emergencyEndMs = nearEndMs + 3 * 60_000L
        val emergencyCooldownEndMs = emergencyEndMs + 30 * 60_000L

        assertEquals(
            AppLimitGraceStatus.Active(AppLimitGraceKind.EMERGENCY, emergencyEndMs),
            AppLimitGracePolicy.status(emergencyState, cooldownEndMs)
        )
        assertEquals(
            AppLimitGraceStatus.Cooldown(
                endMs = emergencyCooldownEndMs,
                emergencyAvailable = false,
                nextEmergencyAtMs = null
            ),
            AppLimitGracePolicy.status(emergencyState, emergencyEndMs)
        )
        assertEquals(
            AppLimitGraceStatus.Cooldown(
                endMs = emergencyCooldownEndMs,
                emergencyAvailable = false,
                nextEmergencyAtMs = null
            ),
            AppLimitGracePolicy.status(emergencyState, emergencyCooldownEndMs - 1L)
        )
        assertEquals(
            AppLimitGraceStatus.NormalAvailable,
            AppLimitGracePolicy.status(emergencyState, emergencyCooldownEndMs)
        )
    }

    @Test
    fun emergency_grace_can_be_used_when_normal_grace_is_available_and_waits_30m() {
        val nowMs = 8_000_000L
        val freshState = AppLimitGraceState(0L)
        assertEquals(
            AppLimitGraceStatus.NormalAvailable,
            AppLimitGracePolicy.status(freshState, nowMs)
        )

        val emergencyState = AppLimitGracePolicy.startEmergency(freshState, nowMs)
        val emergencyEndMs = nowMs + 3 * 60_000L
        val cooldownEndMs = nowMs + 33 * 60_000L
        assertEquals(
            AppLimitGraceStatus.Active(AppLimitGraceKind.EMERGENCY, emergencyEndMs),
            AppLimitGracePolicy.status(emergencyState, nowMs)
        )
        assertEquals(
            AppLimitGraceStatus.Cooldown(
                endMs = cooldownEndMs,
                emergencyAvailable = false,
                nextEmergencyAtMs = null
            ),
            AppLimitGracePolicy.status(emergencyState, emergencyEndMs)
        )
        assertThrows(IllegalArgumentException::class.java) {
            AppLimitGracePolicy.startEmergency(emergencyState, emergencyEndMs)
        }
        assertEquals(
            AppLimitGraceStatus.NormalAvailable,
            AppLimitGracePolicy.status(emergencyState, cooldownEndMs)
        )

        val nextNormalState = AppLimitGracePolicy.startNormal(
            usagePeriodStartMs = 0L,
            durationMinutes = 5,
            nowMs = cooldownEndMs
        )
        assertEquals(
            AppLimitGraceStatus.Active(AppLimitGraceKind.NORMAL, cooldownEndMs + 5 * 60_000L),
            AppLimitGracePolicy.status(nextNormalState, cooldownEndMs)
        )
        val nextEmergencyState = AppLimitGracePolicy.startEmergency(emergencyState, cooldownEndMs)
        assertEquals(
            AppLimitGraceStatus.Active(AppLimitGraceKind.EMERGENCY, cooldownEndMs + 3 * 60_000L),
            AppLimitGracePolicy.status(nextEmergencyState, cooldownEndMs)
        )
    }

    @Test
    fun ending_emergency_grace_early_from_normal_available_starts_30m_wait_from_end_time() {
        val nowMs = 9_000_000L
        val emergencyState = AppLimitGracePolicy.startEmergency(AppLimitGraceState(0L), nowMs)
        val endedAtMs = nowMs + 60_000L
        val endedState = AppLimitGracePolicy.endActiveGrace(emergencyState, endedAtMs)
        val cooldownEndMs = endedAtMs + 30 * 60_000L

        assertEquals(
            AppLimitGraceStatus.Cooldown(
                endMs = cooldownEndMs,
                emergencyAvailable = false,
                nextEmergencyAtMs = null
            ),
            AppLimitGracePolicy.status(endedState, endedAtMs)
        )
        assertEquals(
            AppLimitGraceStatus.NormalAvailable,
            AppLimitGracePolicy.status(endedState, cooldownEndMs)
        )
    }

    @Test
    fun emergency_grace_after_long_cooldown_expires_waits_30m_instead_of_long_cooldown() {
        val nowMs = 10_000_000L
        val normalState = AppLimitGracePolicy.startNormal(
            usagePeriodStartMs = 0L,
            durationMinutes = 10,
            nowMs = nowMs,
            cooldownMinutes = 240
        )
        val cooldownEndMs = nowMs + 10 * 60_000L + 240 * 60_000L
        assertEquals(
            AppLimitGraceStatus.NormalAvailable,
            AppLimitGracePolicy.status(normalState, cooldownEndMs)
        )

        val emergencyState = AppLimitGracePolicy.startEmergency(normalState, cooldownEndMs)
        val emergencyEndMs = cooldownEndMs + 3 * 60_000L
        val emergencyCooldownEndMs = cooldownEndMs + 33 * 60_000L
        assertEquals(
            AppLimitGraceStatus.Cooldown(
                endMs = emergencyCooldownEndMs,
                emergencyAvailable = false,
                nextEmergencyAtMs = null
            ),
            AppLimitGracePolicy.status(emergencyState, emergencyEndMs)
        )
        assertEquals(
            AppLimitGraceStatus.NormalAvailable,
            AppLimitGracePolicy.status(emergencyState, emergencyCooldownEndMs)
        )
    }

    @Test
    fun screenshot_apps_expose_the_expected_options() {
        assertEquals(
            listOf(
                AppSurface.SHORTS,
                AppSurface.VIDEO_SEARCH,
                AppSurface.PICTURE_IN_PICTURE,
                AppSurface.COMMENTS
            ),
            supportedSurfacesFor(YOUTUBE_PACKAGE)
        )
        assertEquals(
            listOf(AppSurface.HOME_FEED, AppSurface.STORIES, AppSurface.REELS, AppSurface.EXPLORE),
            supportedSurfacesFor(INSTAGRAM_PACKAGE)
        )
        assertEquals(
            listOf(AppSurface.HOME_FEED, AppSurface.STORIES, AppSurface.REELS, AppSurface.MARKETPLACE),
            supportedSurfacesFor(FACEBOOK_PACKAGE)
        )
        assertEquals(
            listOf(AppSurface.SPOTLIGHT, AppSurface.DISCOVER, AppSurface.STORIES),
            supportedSurfacesFor(SNAPCHAT_PACKAGE)
        )
        assertEquals(
            listOf(AppSurface.EXPLORE, AppSurface.VIDEO_FEED),
            supportedSurfacesFor(X_PACKAGE)
        )
    }

    @Test
    fun classifiers_recognize_all_configurable_surfaces() {
        val cases = listOf(
            Triple(YOUTUBE_PACKAGE, signals(selected = "shorts"), AppSurface.SHORTS),
            Triple(YOUTUBE_PACKAGE, signals(focused = "search youtube"), AppSurface.VIDEO_SEARCH),
            Triple(
                YOUTUBE_PACKAGE,
                signals(compactWindow = true),
                AppSurface.PICTURE_IN_PICTURE
            ),
            Triple(YOUTUBE_PACKAGE, signals(viewId = "comments_panel"), AppSurface.COMMENTS),
            Triple(INSTAGRAM_PACKAGE, signals(viewId = "story_viewer"), AppSurface.STORIES),
            Triple(INSTAGRAM_PACKAGE, signals(selected = "reels"), AppSurface.REELS),
            Triple(INSTAGRAM_PACKAGE, signals(viewId = "explore_grid"), AppSurface.EXPLORE),
            Triple(FACEBOOK_PACKAGE, signals(viewId = "stories_viewer"), AppSurface.STORIES),
            Triple(FACEBOOK_PACKAGE, signals(viewId = "reels_feed"), AppSurface.REELS),
            Triple(FACEBOOK_PACKAGE, signals(selected = "marketplace"), AppSurface.MARKETPLACE),
            Triple(SNAPCHAT_PACKAGE, signals(selected = "spotlight"), AppSurface.SPOTLIGHT),
            Triple(SNAPCHAT_PACKAGE, signals(viewId = "discover_viewer"), AppSurface.DISCOVER),
            Triple(SNAPCHAT_PACKAGE, signals(viewId = "stories_feed"), AppSurface.STORIES),
            Triple(X_PACKAGE, signals(viewId = "explore_timeline"), AppSurface.EXPLORE)
        )

        cases.forEach { (packageName, signals, expected) ->
            assertEquals(
                "$packageName should classify ${expected.name}",
                expected,
                AppSurfaceClassifier.classify(packageName, signals)
            )
        }
    }

    @Test
    fun youtube_open_comments_header_blocks_but_preview_text_does_not() {
        val rule = AppBlockRule(YOUTUBE_PACKAGE, blockedSurfaces = setOf(AppSurface.COMMENTS))
        val openPanel = AppSurfaceClassifier.classify(YOUTUBE_PACKAGE,
            AppUiSignals(youtubeCommentsPanelOpen = true))
        assertEquals(AppSurface.COMMENTS, openPanel)
        assertEquals(BlockDecision.Block(BlockReason.COMMENTS),
            AppBlockDecisionEngine.decide(rule, 0L, openPanel))
        val preview = AppSurfaceClassifier.classify(YOUTUBE_PACKAGE,
            AppUiSignals(labels = setOf("comments", "replies"),
                viewIds = setOf("com.google.android.youtube:id/modern_title")))
        assertEquals(AppSurface.OTHER, preview)
        assertEquals(BlockDecision.Allow, AppBlockDecisionEngine.decide(rule, 0L, preview))
    }

    @Test
    fun snapchat_section_rules_block_independently_and_leave_chat_and_camera_available() {
        val sections = listOf(
            Triple("spotlight", AppSurface.SPOTLIGHT, BlockReason.SPOTLIGHT),
            Triple("discover", AppSurface.DISCOVER, BlockReason.DISCOVER),
            Triple("stories", AppSurface.STORIES, BlockReason.STORIES)
        )
        sections.forEach { (_, blockedSurface, reason) ->
            val rule = rule(SNAPCHAT_PACKAGE, blockedSurfaces = setOf(blockedSurface))
            sections.forEach { (label, surface, _) ->
                val detected = AppSurfaceClassifier.classify(SNAPCHAT_PACKAGE,
                    if (surface == AppSurface.DISCOVER) signals(viewId = "discover_viewer")
                    else signals(selected = label)
                )
                assertEquals(surface, detected)
                assertEquals(
                    if (surface == blockedSurface) BlockDecision.Block(reason) else BlockDecision.Allow,
                    AppBlockDecisionEngine.decide(rule, 0L, detected)
                )
            }
            listOf("chat", "camera").forEach { label ->
                val detected = AppSurfaceClassifier.classify(SNAPCHAT_PACKAGE, signals(selected = label))
                assertEquals(BlockDecision.Allow, AppBlockDecisionEngine.decide(rule, 0L, detected))
            }
        }
    }

    @Test
    fun snapchat_discover_navigation_does_not_block_the_browsing_page() {
        assertEquals(
            AppSurface.OTHER,
            AppSurfaceClassifier.classify(
                SNAPCHAT_PACKAGE, signals(selected = "discover", viewId = "discover_feed")
            )
        )
        assertEquals(
            AppSurface.SPOTLIGHT,
            AppSurfaceClassifier.classify(
                SNAPCHAT_PACKAGE, signals(selected = "spotlight", viewId = "discover_feed")
            )
        )
    }

    @Test
    fun snapchat_unselected_navigation_and_plain_labels_do_not_block_chat() {
        assertEquals(
            AppSurface.OTHER,
            AppSurfaceClassifier.classify(
                SNAPCHAT_PACKAGE,
                AppUiSignals(
                    labels = setOf("spotlight", "discover", "stories"),
                    viewIds = setOf("spotlight_tab", "discover_tab", "stories_tab")
                )
            )
        )
    }

    @Test
    fun snapchat_discover_and_spotlight_content_containers_are_recognized() {
        listOf("discover_viewer", "discover_player").forEach { id ->
            assertEquals(
                AppSurface.DISCOVER,
                AppSurfaceClassifier.classify(SNAPCHAT_PACKAGE, signals(viewId = id))
            )
        }
        assertEquals(
            AppSurface.SPOTLIGHT,
            AppSurfaceClassifier.classify(SNAPCHAT_PACKAGE, signals(viewId = "spotlight_feed"))
        )
    }

    @Test
    fun snapchat_discover_grid_remains_available_until_a_post_opens() {
        listOf("discover_feed", "discover_page", "df_large_story").forEach { id ->
            val surface = AppSurfaceClassifier.classify(SNAPCHAT_PACKAGE, signals(viewId = id))
            assertEquals(AppSurface.OTHER, surface)
            assertEquals(BlockDecision.Allow, AppBlockDecisionEngine.decide(
                rule(SNAPCHAT_PACKAGE, blockedSurfaces = setOf(AppSurface.DISCOVER)), 0L, surface
            ))
        }
        val viewer = AppUiSignals(viewIds = setOf("opera_viewer", "context_chrome_header/chrome_subscribe_button", "discover_feed"))
        val opened = AppSurfaceClassifier.classify(SNAPCHAT_PACKAGE, viewer)
        assertEquals(AppSurface.DISCOVER, opened)
        assertEquals(BlockDecision.Block(BlockReason.DISCOVER), AppBlockDecisionEngine.decide(
            rule(SNAPCHAT_PACKAGE, blockedSurfaces = setOf(AppSurface.DISCOVER)), 0L, opened
        ))
        assertEquals(AppSurface.OTHER, AppSurfaceClassifier.classify(SNAPCHAT_PACKAGE, signals(viewId = "opera_viewer")))
    }

    @Test
    fun snapchat_friends_navigation_and_reply_controls_override_shared_publisher_controls() {
        val publicViewer = AppUiSignals(viewIds = setOf("opera_viewer", "context_chrome_header/chrome_subscribe_button"))
        val variants = listOf(
            publicViewer.copy(snapchatFriendStoryNavigation = true),
            publicViewer.copy(editableLabels = setOf("send a chat")),
            publicViewer.copy(viewIds = publicViewer.viewIds + "story_reply")
        )
        variants.forEach { signals ->
            val surface = AppSurfaceClassifier.classify(SNAPCHAT_PACKAGE, signals)
            assertEquals(AppSurface.STORIES, surface)
            assertEquals(BlockDecision.Allow, AppBlockDecisionEngine.decide(
                rule(SNAPCHAT_PACKAGE, blockedSurfaces = setOf(AppSurface.DISCOVER)), 0L, surface
            ))
        }
    }

    @Test
    fun snapchat_friends_marker_is_scoped_to_navigation_subtitle() {
        assertTrue(isSnapchatFriendStoryNavigation("chrome_subtitle", "Example from Quick Add"))
        assertTrue(isSnapchatFriendStoryNavigation("$SNAPCHAT_PACKAGE:id/chrome_subtitle", "Example FROM QUICK ADD"))
        assertFalse(isSnapchatFriendStoryNavigation("post_caption", "Example from Quick Add"))
        assertFalse(isSnapchatFriendStoryNavigation("chrome_subtitle", "Example"))
        assertFalse(isSnapchatFriendStoryNavigation("chrome_subtitle", null))
    }

    @Test
    fun old_snapchat_stories_rules_retain_discover_coverage_without_changing_spotlight() {
        assertEquals(
            setOf(AppSurface.STORIES, AppSurface.DISCOVER),
            migrateSnapchatDiscoverSurfaces(setOf(AppSurface.STORIES))
        )
        assertEquals(
            setOf(AppSurface.SPOTLIGHT),
            migrateSnapchatDiscoverSurfaces(setOf(AppSurface.SPOTLIGHT))
        )
        assertEquals(emptySet<AppSurface>(), migrateSnapchatDiscoverSurfaces(emptySet()))
    }

    @Test
    fun x_video_feed_blocks_only_when_its_rule_is_enabled() {
        val signals = signals(viewId = "videotab")
        val surface = AppSurfaceClassifier.classify(X_PACKAGE, signals)
        assertEquals(AppSurface.VIDEO_FEED, surface)
        assertEquals(
            BlockDecision.Block(BlockReason.VIDEO_FEED),
            AppBlockDecisionEngine.decide(
                rule(X_PACKAGE, blockedSurfaces = setOf(AppSurface.VIDEO_FEED)), 0L, surface
            )
        )
        assertEquals(
            BlockDecision.Allow,
            AppBlockDecisionEngine.decide(
                rule(X_PACKAGE, blockedSurfaces = setOf(AppSurface.EXPLORE)), 0L, surface
            )
        )
    }

    @Test
    fun x_video_feed_has_priority_over_underlying_explore_signals() {
        assertEquals(
            AppSurface.VIDEO_FEED,
            AppSurfaceClassifier.classify(
                X_PACKAGE,
                signals(selected = "explore", viewIds = setOf("videotab", "explore_timeline"))
            )
        )
        assertEquals(
            AppSurface.VIDEO_FEED,
            AppSurfaceClassifier.classify(X_PACKAGE, signals(viewId = "$X_PACKAGE:id/videotab"))
        )
    }

    @Test
    fun x_timeline_and_photo_controls_do_not_qualify_as_video_feed() {
        listOf("mainlanding", "scaffold_home_tabbed", "video_tab_button", "videotab_button", "photo_viewer")
            .forEach { viewId ->
                val surface = AppSurfaceClassifier.classify(
                    X_PACKAGE,
                    AppUiSignals(
                        labels = setOf("video", "back", "more options", "like", "share", "follow"),
                        viewIds = setOf(viewId)
                    )
                )
                assertEquals(AppSurface.OTHER, surface)
                assertEquals(
                    BlockDecision.Allow,
                    AppBlockDecisionEngine.decide(
                        rule(X_PACKAGE, blockedSurfaces = setOf(AppSurface.VIDEO_FEED)), 0L, surface
                    )
                )
            }
        assertEquals(AppSurface.OTHER, AppSurfaceClassifier.classify(X_PACKAGE, AppUiSignals()))
        assertEquals(
            AppSurface.UNKNOWN,
            AppSurfaceClassifier.classify("other.app", signals(viewId = "videotab"))
        )
    }

    @Test
    fun facebook_reel_viewer_is_recognized_without_navigation_tab() {
        val signals = AppUiSignals(
            labels = setOf("add a comment...", "original audio", "follow", "like", "share")
        )

        assertEquals(AppSurface.REELS, AppSurfaceClassifier.classify(FACEBOOK_PACKAGE, signals))
        assertEquals(AppSurface.REELS, AppSurfaceClassifier.classify(FACEBOOK_LITE_PACKAGE, signals))
    }

    @Test
    fun facebook_post_comment_prompt_alone_does_not_block_as_reel() {
        val signals = AppUiSignals(labels = setOf("add a comment...", "like", "share"))

        assertEquals(AppSurface.OTHER, AppSurfaceClassifier.classify(FACEBOOK_PACKAGE, signals))
    }

    @Test
    fun facebook_story_controls_take_priority_and_obey_the_independent_story_rule() {
        for (packageName in listOf(FACEBOOK_PACKAGE, FACEBOOK_LITE_PACKAGE)) {
            val surface = AppSurfaceClassifier.classify(packageName,
                AppUiSignals(facebookStoryViewerOpen = true, selectedLabels = setOf("reels")))
            assertEquals(AppSurface.STORIES, surface)
            assertEquals(BlockDecision.Block(BlockReason.STORIES), AppBlockDecisionEngine.decide(
                AppBlockRule(packageName, blockedSurfaces = setOf(AppSurface.STORIES)), 0L, surface))
            assertEquals(BlockDecision.Allow, AppBlockDecisionEngine.decide(
                AppBlockRule(packageName, blockedSurfaces = setOf(AppSurface.REELS)), 0L, surface))
        }
    }

    @Test
    fun open_instagram_chat_has_priority_over_stale_reels_signals() {
        val surface = AppSurfaceClassifier.classify(
            INSTAGRAM_PACKAGE,
            signals(
                selected = "messages",
                viewIds = setOf("reels_viewer", "message_composer")
            )
        )

        assertEquals(AppSurface.MESSAGE_THREAD, surface)
    }

    @Test
    fun instagram_inbox_remains_available_with_section_blocking() {
        val surface = AppSurfaceClassifier.classify(
            INSTAGRAM_PACKAGE,
            signals(selected = "messages", viewId = "direct_inbox")
        )

        assertEquals(AppSurface.MESSAGE_INBOX, surface)
        assertEquals(
            BlockDecision.Allow,
            AppBlockDecisionEngine.decide(
                rule = rule(
                    packageName = INSTAGRAM_PACKAGE,
                    blockedSurfaces = setOf(AppSurface.REELS)
                ),
                focusedUsageMs = 0L,
                surface = surface
            )
        )
    }

    @Test
    fun instagram_inbox_exemption_applies_after_daily_limit_and_can_be_disabled() {
        val rule = rule(INSTAGRAM_PACKAGE, dailyLimitMinutes = 10)
        assertEquals(BlockDecision.Allow,
            AppBlockDecisionEngine.decide(rule, 11 * 60_000L, AppSurface.MESSAGE_INBOX))
        assertEquals(BlockDecision.Block(BlockReason.DAILY_LIMIT),
            AppBlockDecisionEngine.decide(rule.copy(allowMessages = false),
                11 * 60_000L, AppSurface.MESSAGE_INBOX))
    }

    @Test
    fun instagram_story_reply_composer_does_not_exempt_the_story() {
        listOf("story_viewer", "stories_viewer", "com.instagram.android:id/reel_viewer_root")
            .forEach { viewerId ->
                val surface = AppSurfaceClassifier.classify(INSTAGRAM_PACKAGE, AppUiSignals(
                    viewIds = setOf(viewerId, "message_composer_container", "direct_inbox"),
                    selectedLabels = setOf("messages"),
                    editableLabels = setOf("send message")
                ))
                assertEquals(AppSurface.STORIES, surface)
                assertEquals(BlockDecision.Block(BlockReason.STORIES),
                    AppBlockDecisionEngine.decide(rule(INSTAGRAM_PACKAGE,
                        blockedSurfaces = setOf(AppSurface.STORIES)), 0L, surface))
            }
    }

    @Test
    fun instagram_story_tray_does_not_block_home_or_inbox() {
        assertEquals(AppSurface.OTHER, AppSurfaceClassifier.classify(INSTAGRAM_PACKAGE,
            AppUiSignals(viewIds = setOf("reels_tray_container", "reel_empty_badge", "search_tab", "explore_tab"))))
        assertEquals(AppSurface.MESSAGE_INBOX, AppSurfaceClassifier.classify(INSTAGRAM_PACKAGE,
            AppUiSignals(viewIds = setOf("direct_inbox_action_bar",
                "inbox_refreshable_thread_list_recyclerview", "search_tab", "explore_tab"))))
    }

    @Test
    fun selected_reels_beats_a_stale_messages_container() {
        val surface = AppSurfaceClassifier.classify(
            INSTAGRAM_PACKAGE,
            signals(selected = "reels", viewId = "direct_inbox")
        )

        assertEquals(AppSurface.REELS, surface)
    }

    @Test
    fun reels_viewer_beats_a_stale_messages_container() {
        val surface = AppSurfaceClassifier.classify(
            INSTAGRAM_PACKAGE,
            AppUiSignals(viewIds = setOf("reels_viewer", "thread_list"))
        )

        assertEquals(AppSurface.REELS, surface)
    }

    @Test
    fun higher_popup_is_removed_from_blocked_window_region() {
        val visible = VisibleRegionCalculator.calculate(
            target = ScreenRect(0, 0, 100, 100),
            occluders = listOf(ScreenRect(25, 25, 75, 75))
        )

        assertEquals(4, visible.size)
        assertEquals(7_500L, visible.sumOf(ScreenRect::area))
        assertTrue(visible.none { it.intersection(ScreenRect(25, 25, 75, 75)) != null })
    }

    @Test
    fun edge_aligned_popup_leaves_one_contiguous_blocked_region() {
        val visible = VisibleRegionCalculator.calculate(
            target = ScreenRect(0, 0, 100, 100),
            occluders = listOf(ScreenRect(50, 0, 100, 100))
        )

        assertEquals(listOf(ScreenRect(0, 0, 50, 100)), visible)
    }

    @Test
    fun volume_panel_keeps_blocking_controls_in_usable_upper_region() {
        val target = ScreenRect(0, 0, 626, 1_280)
        val visible = VisibleRegionCalculator.calculate(
            target,
            listOf(ScreenRect(497, 285, 626, 683))
        )

        assertEquals(
            ScreenRect(0, 0, 497, 1_280),
            BlockingControlsPlacement.order(target, visible, 280, 220).first()
        )
    }

    @Test
    fun short_regions_fall_back_to_largest_space() {
        val target = ScreenRect(0, 0, 600, 1_200)
        val visible = listOf(
            ScreenRect(0, 0, 600, 250),
            ScreenRect(0, 250, 600, 540)
        )

        assertEquals(
            ScreenRect(0, 250, 600, 540),
            BlockingControlsPlacement.order(target, visible, 280, 220).first()
        )
    }

    @Test
    fun full_screen_allowed_window_hides_the_background_blocker() {
        val visible = VisibleRegionCalculator.calculate(
            target = ScreenRect(0, 0, 100, 100),
            occluders = listOf(ScreenRect(0, 0, 100, 100))
        )

        assertTrue(visible.isEmpty())
    }

    @Test
    fun blocking_overlays_do_not_leave_a_hole_for_a_compact_floating_bubble() {
        val target = ScreenRect(0, 0, 1_000, 2_000)
        val bubble = ScreenRect(820, 120, 940, 240)

        assertFalse(
            BlockingOccluderPolicy.shouldPreserve(
                targetBounds = target,
                occluderBounds = bubble,
            )
        )
    }

    @Test
    fun blocking_overlays_still_preserve_full_width_system_ui() {
        val target = ScreenRect(0, 0, 1_000, 2_000)
        val statusBar = ScreenRect(0, 0, 1_000, 80)

        assertTrue(
            BlockingOccluderPolicy.shouldPreserve(
                targetBounds = target,
                occluderBounds = statusBar,
            )
        )
    }

    @Test
    fun volume_control_does_not_shrink_blocker() {
        val target = ScreenRect(0, 0, 626, 1_280)
        val volumeWindow = ScreenRect(497, 285, 626, 683)

        assertTrue(BlockingOccluderPolicy.isVolumeControlId("com.android.systemui:id/volume_dialog"))
        assertTrue(BlockingOccluderPolicy.isVolumeControlId("com.samsung.systemui.volume:id/slider"))
        assertFalse(BlockingOccluderPolicy.isVolumeControlId("com.android.systemui:id/status_bar"))
        assertFalse(
            BlockingOccluderPolicy.shouldPreserve(
                targetBounds = target,
                occluderBounds = volumeWindow,
                isVolumePanel = true,
            )
        )
        assertEquals(
            listOf(target),
            VisibleRegionCalculator.calculate(
                target,
                listOf(volumeWindow).filter {
                    BlockingOccluderPolicy.shouldPreserve(target, it, isVolumePanel = true)
                }
            )
        )
    }

    @Test
    fun one_handed_hollow_background_region_does_not_occlude_shrunk_app() {
        val target = ScreenRect(28, 190, 778, 1_815)
        val oneHandBorderStrips = listOf(
            ScreenRect(0, 0, 1_080, 189),
            ScreenRect(0, 190, 27, 1_815),
            ScreenRect(779, 190, 1_080, 1_815),
            ScreenRect(0, 1_816, 1_080, 2_340)
        )
        val scaledStatusBar = ScreenRect(28, 190, 778, 254)

        val visible = VisibleRegionCalculator.calculate(
            target = target,
            occluders = oneHandBorderStrips + scaledStatusBar
        )

        assertEquals(listOf(ScreenRect(28, 254, 778, 1_815)), visible)
    }

    @Test
    fun unmapped_one_handed_background_frame_is_ignored_without_hiding_regular_windows() {
        val shrunkTarget = ScreenRect(28, 190, 778, 1_815)
        val fullScreenFrame = ScreenRect(0, 0, 1_080, 2_340)

        assertFalse(
            BlockingOccluderPolicy.shouldPreserve(
                targetBounds = shrunkTarget,
                occluderBounds = fullScreenFrame,
                isUnmappedBackgroundFrame = true
            )
        )
        assertTrue(
            BlockingOccluderPolicy.shouldPreserve(
                targetBounds = shrunkTarget,
                occluderBounds = fullScreenFrame,
                isUnmappedBackgroundFrame = false
            )
        )
        assertTrue(
            BlockingOccluderPolicy.shouldPreserve(
                targetBounds = fullScreenFrame,
                occluderBounds = fullScreenFrame,
                isUnmappedBackgroundFrame = true
            )
        )
    }

    @Test
    fun coordinate_mapper_scales_partial_section_bounds_for_one_handed_modes() {
        val root = ScreenRect(0, 0, 1_080, 2_340)
        val leftWindow = ScreenRect(28, 190, 778, 1_815)
        val rightWindow = ScreenRect(302, 190, 1_052, 1_815)

        val instagramHome = ScreenRect(0, 0, 1_080, 2_140)
        val facebookHome = ScreenRect(0, 216, 1_080, 2_140)
        val browserWebView = ScreenRect(0, 240, 1_080, 2_298)

        assertEquals(
            ScreenRect(28, 190, 778, 1_676),
            WindowCoordinateMapper.mapToWindow(instagramHome, root, leftWindow)
        )
        assertEquals(
            ScreenRect(302, 190, 1_052, 1_676),
            WindowCoordinateMapper.mapToWindow(instagramHome, root, rightWindow)
        )
        assertEquals(
            ScreenRect(28, 340, 778, 1_676),
            WindowCoordinateMapper.mapToWindow(facebookHome, root, leftWindow)
        )
        assertEquals(
            ScreenRect(302, 357, 1_052, 1_786),
            WindowCoordinateMapper.mapToWindow(browserWebView, root, rightWindow)
        )

        // Normal full-screen and decor-inset root remain unstretched.
        val decorRoot = ScreenRect(0, 92, 1_080, 2_298)
        assertEquals(
            ScreenRect(0, 0, 1_080, 2_140),
            WindowCoordinateMapper.mapToWindow(instagramHome, decorRoot, root)
        )
        assertEquals(
            ScreenRect(0, 216, 1_080, 2_140),
            WindowCoordinateMapper.mapToWindow(facebookHome, root, root)
        )

        // Stock Android vertical-shift One-Handed Mode shifts vertically and clips at bottom.
        val shiftedWindow = ScreenRect(0, 936, 1_080, 2_340)
        assertEquals(
            ScreenRect(0, 1_152, 1_080, 2_340),
            WindowCoordinateMapper.mapToWindow(facebookHome, root, shiftedWindow)
        )
        assertNull(WindowCoordinateMapper.mapToWindow(instagramHome, root, ScreenRect(0, 0, 0, 0)))
    }

    @Test
    fun full_screen_app_in_one_handed_mode_is_not_classified_as_compact_pip() {
        val fullScreenRoot = ScreenRect(0, 0, 1_080, 2_340)
        val shrunkWindow = ScreenRect(28, 190, 778, 1_815)

        assertFalse(
            WindowGeometryPolicy.isCompactWindow(
                windowBounds = shrunkWindow,
                rootBounds = fullScreenRoot,
                displayWidth = 1_080,
                displayHeight = 2_340,
                isInPictureInPictureMode = false
            )
        )
        assertTrue(
            WindowGeometryPolicy.isCompactWindow(
                windowBounds = shrunkWindow,
                rootBounds = fullScreenRoot,
                displayWidth = 1_080,
                displayHeight = 2_340,
                isInPictureInPictureMode = true
            )
        )
        val popupWindow = ScreenRect(190, 400, 890, 1_500) // 700x1100
        assertTrue(
            WindowGeometryPolicy.isCompactWindow(
                windowBounds = popupWindow,
                rootBounds = popupWindow,
                displayWidth = 1_080,
                displayHeight = 2_340,
                isInPictureInPictureMode = false
            )
        )
        val oneHandedPopup = ScreenRect(160, 468, 646, 1_232) // 486x764
        assertTrue(
            WindowGeometryPolicy.isCompactWindow(
                windowBounds = oneHandedPopup,
                rootBounds = popupWindow,
                displayWidth = 1_080,
                displayHeight = 2_340,
                isInPictureInPictureMode = false
            )
        )
    }

    @Test
    fun display_transform_inverse_maps_one_handed_overlay_rects_to_logical_window_coords() {
        val fullDisplay = ScreenRect(0, 0, 1_080, 2_340)

        val samsungLeftScaledWindow = ScreenRect(28, 140, 870, 1_964) // ~0.7795 scale
        val samsungLeftTransform = WindowDisplayTransform.detect(
            rootBounds = fullDisplay,
            windowBounds = samsungLeftScaledWindow
        )
        assertFalse(samsungLeftTransform.isIdentity)
        assertEquals(
            ScreenRect(0, 92, 1_080, 2_340),
            samsungLeftTransform.toWindowManagerRect(ScreenRect(28, 212, 870, 1_964))
        )
        assertEquals(
            ScreenRect(0, 92, 1_080, 2_140),
            samsungLeftTransform.toWindowManagerRect(ScreenRect(28, 212, 870, 1_808))
        )

        val samsungRightScaledWindow = ScreenRect(302, 190, 1_052, 1_815) // ~0.6944 scale
        val samsungRightTransform = WindowDisplayTransform.detect(
            rootBounds = fullDisplay,
            windowBounds = samsungRightScaledWindow
        )
        assertFalse(samsungRightTransform.isIdentity)
        assertEquals(
            ScreenRect(0, 92, 1_080, 2_340),
            samsungRightTransform.toWindowManagerRect(ScreenRect(302, 254, 1_052, 1_815))
        )

        val identityTransform = WindowDisplayTransform.detect(
            rootBounds = fullDisplay,
            windowBounds = fullDisplay
        )
        assertTrue(identityTransform.isIdentity)
        assertEquals(
            ScreenRect(0, 92, 1_080, 2_340),
            identityTransform.toWindowManagerRect(ScreenRect(0, 92, 1_080, 2_340))
        )

        val stockVerticalShiftWindow = ScreenRect(0, 936, 1_080, 2_340)
        val stockShiftTransform = WindowDisplayTransform.detect(
            rootBounds = fullDisplay,
            windowBounds = stockVerticalShiftWindow
        )
        assertFalse(stockShiftTransform.isIdentity)
        assertEquals(
            ScreenRect(0, 0, 1_080, 1_404),
            stockShiftTransform.toWindowManagerRect(stockVerticalShiftWindow)
        )
    }

    @Test
    fun display_transform_detects_samsung_one_handed_mode_when_node_bounds_are_already_transformed() {
        val fullDisplay = ScreenRect(0, 0, 1_080, 2_340)
        val oneHandBgStrips = listOf(
            ScreenRect(0, 0, 1_080, 139),
            ScreenRect(0, 140, 27, 1_964),
            ScreenRect(871, 140, 1_080, 1_964),
            ScreenRect(0, 1_965, 1_080, 2_340)
        )
        val oneHandBgSnapshot = DisplayWindowSnapshot(
            bounds = fullDisplay,
            occluderRects = oneHandBgStrips,
            isUnmappedBackgroundFrame = true
        )
        val scaledStatusBar = DisplayWindowSnapshot(
            bounds = ScreenRect(28, 140, 870, 212),
            isSystem = true
        )
        val scaledCalculator = DisplayWindowSnapshot(
            bounds = ScreenRect(28, 140, 870, 1_964),
            isApplication = true
        )

        val liveTransform = WindowDisplayTransform.detectDisplayTransform(
            displayBounds = fullDisplay,
            windows = listOf(oneHandBgSnapshot, scaledStatusBar, scaledCalculator)
        )
        assertFalse(liveTransform.isIdentity)
        assertEquals(
            ScreenRect(0, 92, 1_080, 2_340),
            liveTransform.toWindowManagerRect(ScreenRect(28, 212, 870, 1_964))
        )
        assertEquals(
            ScreenRect(0, 92, 1_080, 2_140),
            liveTransform.toWindowManagerRect(ScreenRect(28, 212, 870, 1_808))
        )

        val scaledPopup = DisplayWindowSnapshot(
            bounds = ScreenRect(184, 530, 730, 1_309),
            isApplication = true
        )
        val popupOneHandTransform = WindowDisplayTransform.detectDisplayTransform(
            displayBounds = fullDisplay,
            windows = listOf(oneHandBgSnapshot, scaledStatusBar, scaledPopup)
        )
        assertFalse(popupOneHandTransform.isIdentity)
        val logicalPopup = popupOneHandTransform.toWindowManagerRect(scaledPopup.bounds)
        org.junit.Assert.assertNotNull(logicalPopup)
        assertTrue(logicalPopup!!.left in 199..201)
        assertTrue(logicalPopup.top in 499..501)
        assertTrue(logicalPopup.right in 899..901)
        assertTrue(logicalPopup.bottom in 1_499..1_501)

        val api32FallbackTransform = WindowDisplayTransform.detectDisplayTransform(
            displayBounds = fullDisplay,
            windows = listOf(
                DisplayWindowSnapshot(bounds = fullDisplay, isUnmappedBackgroundFrame = true),
                DisplayWindowSnapshot(bounds = ScreenRect(302, 190, 1_052, 1_815), isApplication = true)
            )
        )
        assertFalse(api32FallbackTransform.isIdentity)
        assertEquals(
            ScreenRect(0, 92, 1_080, 2_340),
            api32FallbackTransform.toWindowManagerRect(ScreenRect(302, 254, 1_052, 1_815))
        )

        val normalPopupBounds = ScreenRect(200, 500, 900, 1_500)
        assertTrue(
            WindowDisplayTransform.detectDisplayTransform(
                displayBounds = fullDisplay,
                windows = listOf(
                    DisplayWindowSnapshot(bounds = ScreenRect(0, 0, 1_080, 92), isSystem = true),
                    DisplayWindowSnapshot(bounds = normalPopupBounds, isApplication = true)
                )
            ).isIdentity
        )
        assertTrue(
            WindowDisplayTransform.detectForWindow(
                displayBounds = fullDisplay,
                rootBoundsInWindow = ScreenRect(0, 0, 700, 1_000),
                rootBoundsInScreen = normalPopupBounds,
                windowBounds = normalPopupBounds
            ).isIdentity
        )

        val splitBottomBounds = ScreenRect(0, 1_170, 1_080, 2_340)
        assertTrue(
            WindowDisplayTransform.detectDisplayTransform(
                displayBounds = fullDisplay,
                windows = listOf(
                    DisplayWindowSnapshot(bounds = ScreenRect(0, 0, 1_080, 92), isSystem = true),
                    DisplayWindowSnapshot(bounds = splitBottomBounds, isApplication = true)
                )
            ).isIdentity
        )
        assertTrue(
            WindowDisplayTransform.detectForWindow(
                displayBounds = fullDisplay,
                rootBoundsInWindow = ScreenRect(0, 0, 1_080, 1_170),
                rootBoundsInScreen = splitBottomBounds,
                windowBounds = splitBottomBounds
            ).isIdentity
        )

        val scaledAppWindow = ScreenRect(28, 140, 870, 1_964)
        assertTrue(WindowDisplayTransform.detect(scaledAppWindow, scaledAppWindow).isIdentity)
        val scaledForWindow = WindowDisplayTransform.detectForWindow(
            displayBounds = fullDisplay,
            rootBoundsInWindow = fullDisplay,
            rootBoundsInScreen = scaledAppWindow,
            windowBounds = scaledAppWindow
        )
        assertFalse(scaledForWindow.isIdentity)
        assertEquals(
            ScreenRect(0, 92, 1_080, 2_340),
            scaledForWindow.toWindowManagerRect(ScreenRect(28, 212, 870, 1_964))
        )

        val stockVerticalWindow = ScreenRect(0, 936, 1_080, 2_340)
        assertTrue(WindowDisplayTransform.detect(stockVerticalWindow, stockVerticalWindow).isIdentity)
        val stockForWindow = WindowDisplayTransform.detectForWindow(
            displayBounds = fullDisplay,
            rootBoundsInWindow = fullDisplay,
            rootBoundsInScreen = stockVerticalWindow,
            windowBounds = stockVerticalWindow
        )
        assertFalse(stockForWindow.isIdentity)
        assertEquals(
            ScreenRect(0, 0, 1_080, 1_404),
            stockForWindow.toWindowManagerRect(stockVerticalWindow)
        )
    }

    @Test
    fun one_handed_touch_offset_policy_compensates_only_shifted_window_events() {
        val fullDisplay = ScreenRect(0, 0, 1_080, 2_340)
        val rightViewport = ScreenRect(210, 140, 1_052, 1_964)
        val rightTransform = WindowDisplayTransform.detectDisplayTransform(
            displayBounds = fullDisplay,
            windows = listOf(
                DisplayWindowSnapshot(bounds = fullDisplay, isUnmappedBackgroundFrame = true),
                DisplayWindowSnapshot(bounds = rightViewport, isApplication = true)
            )
        )
        assertFalse(rightTransform.isIdentity)

        val leftViewport = ScreenRect(28, 140, 870, 1_964)
        val leftTransform = WindowDisplayTransform.detectDisplayTransform(
            displayBounds = fullDisplay,
            windows = listOf(
                DisplayWindowSnapshot(bounds = fullDisplay, isUnmappedBackgroundFrame = true),
                DisplayWindowSnapshot(bounds = leftViewport, isApplication = true)
            )
        )
        assertFalse(leftTransform.isIdentity)

        val rightUnscaledRemap = OneHandedTouchOffsetPolicy.resolveRemap(
            eventX = 877f,
            eventY = 241f,
            rawX = 877f,
            rawY = 333f,
            windowLeft = 0,
            windowTop = 92,
            transform = rightTransform
        )
        assertFalse(rightUnscaledRemap.isIdentity)
        val (rightCloseX, rightCloseY) = rightUnscaledRemap.mapPoint(877f, 241f)
        assertEquals(855.5f, rightCloseX, 1.0f)
        assertEquals(155.6f, rightCloseY, 1.0f)
        val (rightPadX, rightPadY) = rightUnscaledRemap.mapPoint(877f, 133f)
        assertEquals(855.5f, rightPadX, 1.0f)
        assertEquals(17.0f, rightPadY, 1.0f)

        val leftUnscaledRemap = OneHandedTouchOffsetPolicy.resolveRemap(
            eventX = 694f,
            eventY = 243f,
            rawX = 694f,
            rawY = 335f,
            windowLeft = 0,
            windowTop = 92,
            transform = leftTransform
        )
        assertFalse(leftUnscaledRemap.isIdentity)
        val (leftCloseX, leftCloseY) = leftUnscaledRemap.mapPoint(694f, 243f)
        assertEquals(854.3f, leftCloseX, 1.0f)
        assertEquals(158.2f, leftCloseY, 1.0f)

        val immersiveRemap = OneHandedTouchOffsetPolicy.resolveRemap(
            eventX = 694f,
            eventY = 335f,
            rawX = 694f,
            rawY = 335f,
            windowLeft = 0,
            windowTop = 0,
            transform = leftTransform
        )
        assertFalse(immersiveRemap.isIdentity)
        val (immX, immY) = immersiveRemap.mapPoint(694f, 335f)
        assertEquals(854.3f, immX, 1.0f)
        assertEquals(250.2f, immY, 1.0f)

        val popupRemap = OneHandedTouchOffsetPolicy.resolveRemap(
            eventX = 243.89f,
            eventY = 146.67f,
            rawX = 443.89f,
            rawY = 646.67f,
            windowLeft = 200,
            windowTop = 500,
            transform = rightTransform
        )
        assertFalse(popupRemap.isIdentity)
        val (popX, popY) = popupRemap.mapPoint(243.89f, 146.67f)
        assertEquals(100f, popX, 1.0f)
        assertEquals(150f, popY, 1.0f)

        val properlyTransformed = OneHandedTouchOffsetPolicy.resolveRemap(
            eventX = 855.5f,
            eventY = 155.6f,
            rawX = 877f,
            rawY = 333f,
            windowLeft = 0,
            windowTop = 92,
            transform = rightTransform
        )
        assertTrue(properlyTransformed.isIdentity)

        val scaledUnshifted = OneHandedTouchOffsetPolicy.resolveRemap(
            eventX = 855.5f,
            eventY = 247.6f,
            rawX = 877f,
            rawY = 333f,
            windowLeft = 0,
            windowTop = 92,
            transform = rightTransform
        )
        assertFalse(scaledUnshifted.isIdentity)
        assertEquals(1f, scaledUnshifted.scaleX, 1e-4f)
        assertEquals(1f, scaledUnshifted.scaleY, 1e-4f)
        assertEquals(0f, scaledUnshifted.translateX, 0.001f)
        assertEquals(-92f, scaledUnshifted.translateY, 0.001f)
        val (unshiftedX, unshiftedY) = scaledUnshifted.mapPoint(855.5f, 247.6f)
        assertEquals(855.5f, unshiftedX, 1.0f)
        assertEquals(155.6f, unshiftedY, 1.0f)

        val normalIdentity = OneHandedTouchOffsetPolicy.resolveRemap(
            eventX = 855.0f,
            eventY = 158.0f,
            rawX = 855.0f,
            rawY = 250.0f,
            windowLeft = 0,
            windowTop = 92,
            transform = WindowDisplayTransform.IDENTITY
        )
        assertTrue(normalIdentity.isIdentity)
    }

    private fun rule(
        packageName: String,
        dailyLimitMinutes: Int? = null,
        blockedSurfaces: Set<AppSurface> = emptySet()
    ) = AppBlockRule(
        packageName = packageName,
        dailyLimitMinutes = dailyLimitMinutes,
        blockedSurfaces = blockedSurfaces,
        allowMessages = true
    )

    private fun signals(
        selected: String? = null,
        focused: String? = null,
        viewId: String? = null,
        viewIds: Set<String> = emptySet(),
        editable: String? = null,
        windowTitle: String = "",
        compactWindow: Boolean = false
    ) = AppUiSignals(
        labels = setOfNotNull(selected, focused),
        selectedLabels = setOfNotNull(selected),
        focusedLabels = setOfNotNull(focused),
        editableLabels = setOfNotNull(editable),
        viewIds = viewIds + setOfNotNull(viewId),
        windowTitle = windowTitle,
        isCompactWindow = compactWindow
    )
}
