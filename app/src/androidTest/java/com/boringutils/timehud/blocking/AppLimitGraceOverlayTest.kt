package com.boringutils.timehud.blocking

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.boringutils.timehud.ActiveOverlayContentController
import com.boringutils.timehud.AppLimitGraceControls
import com.boringutils.timehud.MainActivity
import com.boringutils.timehud.R
import com.boringutils.timehud.ui.usage.currentUsagePeriodStart
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppLimitGraceOverlayTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = object : ContextWrapper(instrumentation.targetContext) {
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            super.getSharedPreferences("grace_overlay_test_$name", mode)
    }
    private var controller: ActiveOverlayContentController? = null
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun clearSettings() {
        context.getSharedPreferences("timehud_app_limit_grace", Context.MODE_PRIVATE)
            .edit().clear().commit()
        context.getSharedPreferences("timehud_app_limit_grace_settings", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @After
    fun cleanup() {
        instrumentation.runOnMainSync {
            controller?.dispose()
            controller = null
        }
        scenario?.close()
        scenario = null
        clearSettings()
    }

    @Test
    fun normal_available_shows_emergency_button_and_starts_30m_wait_after_emergency_ends() {
        val nowMs = System.currentTimeMillis()
        assertEquals(
            AppLimitGraceStatus.NormalAvailable,
            AppLimitGracePolicy.status(AppLimitGraceStore.load(context, nowMs), nowMs)
        )

        var overlay: View? = null
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario!!.onActivity { activity ->
            val root = LayoutInflater.from(activity).inflate(R.layout.overlay_active, null)
            overlay = root
            activity.setContentView(root)
            controller = ActiveOverlayContentController(
                context = context,
                handler = Handler(Looper.getMainLooper()),
                rootView = root,
                timeText = "0h15m",
                requiresCloseDelay = false,
                onClose = {},
                onOpenBrickMode = {},
                graceControls = AppLimitGraceControls(
                    optionsMinutes = APP_LIMIT_GRACE_MINUTES,
                    emergencyAvailable = true,
                    onStartNormal = {},
                    onStartEmergency = { AppLimitGraceStore.startEmergency(context, nowMs) }
                )
            )
        }
        instrumentation.waitForIdleSync()

        val minTouchTargetPx = (48 * context.resources.displayMetrics.density).toInt()
        instrumentation.runOnMainSync {
            val root = overlay!!
            val graceLayout = root.findViewById<View>(R.id.layout_app_limit_grace)
            val normalLayout = root.findViewById<View>(R.id.layout_normal_grace)
            val startNormalButton = root.findViewById<Button>(R.id.btn_start_grace)
            val emergencyButton = root.findViewById<Button>(R.id.btn_emergency_grace)
            val cooldownText = root.findViewById<TextView>(R.id.tv_grace_cooldown)

            assertEquals(View.VISIBLE, graceLayout.visibility)
            assertEquals(View.VISIBLE, normalLayout.visibility)
            assertEquals(View.VISIBLE, startNormalButton.visibility)
            assertEquals(View.VISIBLE, emergencyButton.visibility)
            assertEquals(
                context.getString(R.string.app_limit_emergency_grace_start),
                emergencyButton.text.toString()
            )
            assertTrue(
                "Expected emergency button height >= $minTouchTargetPx px, got ${emergencyButton.height}",
                emergencyButton.height >= minTouchTargetPx
            )
            assertEquals(View.GONE, cooldownText.visibility)

            emergencyButton.performClick()
        }

        assertEquals(
            AppLimitGraceStatus.Active(AppLimitGraceKind.EMERGENCY, nowMs + 3 * 60_000L),
            AppLimitGracePolicy.status(AppLimitGraceStore.load(context, nowMs), nowMs)
        )

        val endedAtMs = nowMs + 60_000L
        AppLimitGraceStore.endActiveGrace(context, endedAtMs)
        assertEquals(
            AppLimitGraceStatus.Cooldown(
                endMs = endedAtMs + 30 * 60_000L,
                emergencyAvailable = false,
                nextEmergencyAtMs = null
            ),
            AppLimitGracePolicy.status(AppLimitGraceStore.load(context, endedAtMs), endedAtMs)
        )

        scenario!!.onActivity { activity ->
            controller?.dispose()
            val root = LayoutInflater.from(activity).inflate(R.layout.overlay_active, null)
            overlay = root
            activity.setContentView(root)
            controller = ActiveOverlayContentController(
                context = context,
                handler = Handler(Looper.getMainLooper()),
                rootView = root,
                timeText = "0h16m",
                requiresCloseDelay = false,
                onClose = {},
                onOpenBrickMode = {},
                graceControls = AppLimitGraceControls(
                    cooldownRemainingMs = 30 * 60_000L,
                    emergencyAvailable = false,
                    nextEmergencyRemainingMs = null,
                    onStartEmergency = {}
                )
            )
        }
        instrumentation.waitForIdleSync()

        instrumentation.runOnMainSync {
            val root = overlay!!
            assertEquals(View.GONE, root.findViewById<View>(R.id.layout_normal_grace).visibility)
            assertEquals(View.GONE, root.findViewById<View>(R.id.btn_emergency_grace).visibility)
            val cooldownText = root.findViewById<TextView>(R.id.tv_grace_cooldown)
            assertEquals(View.VISIBLE, cooldownText.visibility)
            assertTrue(
                "Expected cooldown text to contain '30 minutes', got '${cooldownText.text}'",
                cooldownText.text.toString().contains("30 minutes")
            )
        }

        val afterWaitMs = endedAtMs + 30 * 60_000L
        assertEquals(
            AppLimitGraceStatus.NormalAvailable,
            AppLimitGracePolicy.status(AppLimitGraceStore.load(context, afterWaitMs), afterWaitMs)
        )
    }

    @Test
    fun emergency_grace_after_long_cooldown_persists_30m_wait_not_long_cooldown() {
        AppLimitGraceSettings.saveCooldownMinutes(context, 180)
        val nowMs = currentUsagePeriodStart(System.currentTimeMillis()) + 60 * 60_000L
        AppLimitGraceStore.startNormal(context, durationMinutes = 10, nowMs = nowMs)

        val afterLongCooldownMs = nowMs + 190 * 60_000L
        assertEquals(
            AppLimitGraceStatus.NormalAvailable,
            AppLimitGracePolicy.status(
                AppLimitGraceStore.load(context, afterLongCooldownMs),
                afterLongCooldownMs
            )
        )

        AppLimitGraceStore.startEmergency(context, afterLongCooldownMs)
        val afterEmergencyMs = afterLongCooldownMs + 3 * 60_000L
        val afterWaitMs = afterLongCooldownMs + 33 * 60_000L
        assertEquals(
            AppLimitGraceStatus.Cooldown(
                endMs = afterWaitMs,
                emergencyAvailable = false,
                nextEmergencyAtMs = null
            ),
            AppLimitGracePolicy.status(
                AppLimitGraceStore.load(context, afterEmergencyMs),
                afterEmergencyMs
            )
        )
        assertEquals(
            AppLimitGraceStatus.NormalAvailable,
            AppLimitGracePolicy.status(
                AppLimitGraceStore.load(context, afterWaitMs),
                afterWaitMs
            )
        )
    }
}
