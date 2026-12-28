package com.boringutils.timehud

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import com.boringutils.timehud.blocking.AccessibilityServiceStatus
import com.boringutils.timehud.blocking.BrickModeCatalogLoader
import com.boringutils.timehud.blocking.BrickModeSchedulePolicy
import com.boringutils.timehud.blocking.BrickModeSettings
import com.boringutils.timehud.blocking.UsageRestrictionMode
import com.boringutils.timehud.blocking.UsageRestrictionPolicy
import com.boringutils.timehud.blocking.formatGraceCooldownDuration
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class AppLimitGraceControls(
    val optionsMinutes: List<Int> = emptyList(),
    val cooldownRemainingMs: Long? = null,
    val emergencyAvailable: Boolean = false,
    val nextEmergencyRemainingMs: Long? = null,
    val onStartNormal: ((Int) -> Unit)? = null,
    val onStartEmergency: (() -> Unit)? = null
)

internal class ActiveOverlayContentController(
    private val context: Context,
    private val handler: Handler,
    private val rootView: View,
    timeText: String?,
    requiresCloseDelay: Boolean,
    private val onClose: () -> Unit,
    private val onOpenBrickMode: () -> Unit,
    graceControls: AppLimitGraceControls? = null,
    private val isAppControlEnabled: () -> Boolean = { AccessibilityServiceStatus.isEnabled(context) }
) {
    private var activeGoalConfig = GoalSettings.load(context)
    private var activeGoalMode = GoalMode.SHORT_TERM
    private val agendaScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var modeConfirmationJob: Job? = null
    private val modeButtons = mapOf(
        UsageRestrictionMode.RESTRICTED to R.id.btn_overlay_mode_restricted,
        UsageRestrictionMode.BRICK to R.id.btn_overlay_mode_brick,
        UsageRestrictionMode.SLEEP to R.id.btn_overlay_mode_sleep
    )

    private val enableCloseRunnable = Runnable {
        rootView.findViewById<Button>(R.id.btn_close_active)?.let {
            configureCloseButton(it, enabled = true)
        }
    }

    init {
        rootView.findViewById<TextView>(R.id.tv_time)?.text = timeText ?: "…"
        if (timeText == null) {
            agendaScope.launch {
                val result = withContext(Dispatchers.IO) {
                    try {
                        ScreenTimeDisplay.current(context)
                    } catch (_: RuntimeException) {
                        null
                    }
                }
                result?.let { rootView.findViewById<TextView>(R.id.tv_time)?.text = it }
            }
        }
        loadAgenda()
        updateGoals()
        rootView.findViewById<Switch>(R.id.switch_goal_mode)
            ?.setOnCheckedChangeListener { _, checked ->
                activeGoalMode = if (checked) GoalMode.LONG_TERM else GoalMode.SHORT_TERM
                updateGoals()
            }
        rootView.findViewById<Button>(R.id.btn_close_active)?.apply {
            configureCloseButton(this, enabled = !requiresCloseDelay)
            setOnClickListener { onClose() }
        }
        rootView.findViewById<Button>(R.id.btn_open_brick_mode)
            ?.setOnClickListener { onOpenBrickMode() }
        configureModeControls()
        configureGraceControls(graceControls)
        if (requiresCloseDelay) {
            handler.postDelayed(enableCloseRunnable, ACTIVE_CLOSE_DELAY_MS)
        }
    }

    private fun modeName(mode: UsageRestrictionMode): String = context.getString(
        when (mode) {
            UsageRestrictionMode.RESTRICTED -> R.string.restricted_mode_name
            UsageRestrictionMode.BRICK -> R.string.strict_brick_mode_name
            UsageRestrictionMode.SLEEP -> R.string.sleep_mode_name
        }
    )

    private fun configureModeControls() {
        modeButtons.forEach { (mode, id) ->
            rootView.findViewById<Button>(id)?.setOnClickListener { showModeConfirmation(mode) }
        }
        rootView.findViewById<Button>(R.id.btn_cancel_overlay_mode)?.setOnClickListener {
            hideModeConfirmation()
        }
        agendaScope.launch {
            while (isActive) {
                updateModeSelection()
                delay(1_000L)
            }
        }
    }

    private fun updateModeSelection() {
        val nowMs = System.currentTimeMillis()
        val activeMode = UsageRestrictionPolicy.effectiveMode(
            BrickModeSettings.load(context, nowMs),
            BrickModeSchedulePolicy.activeMode(BrickModeSettings.loadSchedules(context), nowMs),
            nowMs
        )
        modeButtons.forEach { (mode, id) ->
            rootView.findViewById<Button>(id)?.apply {
                isSelected = mode == activeMode
                backgroundTintList = ColorStateList.valueOf(context.getColor(
                    if (isSelected) R.color.graphite_text_primary else R.color.graphite_surface_selected
                ))
                setTextColor(context.getColor(
                    if (isSelected) R.color.graphite_background else R.color.graphite_text_primary
                ))
                contentDescription = context.getString(
                    if (isSelected) R.string.overlay_mode_active else R.string.overlay_mode_choose,
                    modeName(mode)
                )
            }
        }
    }

    private fun showModeConfirmation(mode: UsageRestrictionMode) {
        hideModeConfirmation()
        val modal = rootView.findViewById<FrameLayout>(R.id.layout_mode_confirmation) ?: return
        val confirm = modal.findViewById<Button>(R.id.btn_confirm_overlay_mode)
        val message = modal.findViewById<TextView>(R.id.tv_overlay_mode_message)
        val name = modeName(mode)
        modal.visibility = View.VISIBLE
        (rootView as? ViewGroup)?.getChildAt(0)?.importantForAccessibility =
            View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        modal.getChildAt(0)?.apply {
            scrollTo(0, 0)
            setOnClickListener { }
        }
        modal.setOnClickListener { hideModeConfirmation() }
        modal.findViewById<TextView>(R.id.tv_overlay_mode_title).text =
            context.getString(R.string.overlay_mode_confirm_title, name)
        message.text = context.getString(R.string.overlay_mode_loading)
        confirm.isEnabled = false
        modeConfirmationJob = agendaScope.launch {
            val count = withContext(Dispatchers.IO) {
                runCatching {
                    val selected = BrickModeSettings.load(context).allowedPackagesFor(mode)
                    BrickModeCatalogLoader.load(context).apps.count {
                        !it.alwaysAvailable && it.packageName in selected
                    }
                }.getOrNull()
            }
            if (count == null) {
                message.text = context.getString(R.string.overlay_mode_load_failed)
                confirm.text = context.getString(R.string.overlay_mode_settings)
                confirm.isEnabled = true
                confirm.setOnClickListener {
                    hideModeConfirmation()
                    onOpenBrickMode()
                }
                return@launch
            }
            message.text = context.resources.getQuantityString(
                R.plurals.overlay_mode_confirm_message, count, name, count
            )
            confirm.text = context.getString(
                if (isAppControlEnabled()) R.string.overlay_mode_turn_on else R.string.brick_mode_enable_access
            )
            if (!isAppControlEnabled()) {
                message.append("\n\n" + context.getString(R.string.brick_mode_access_required_message))
            }
            confirm.isEnabled = true
            confirm.setOnClickListener {
                if (!isAppControlEnabled()) {
                    hideModeConfirmation()
                    onOpenBrickMode()
                } else {
                    BrickModeSettings.setEnabled(context, mode, true)
                    hideModeConfirmation()
                    updateModeSelection()
                }
            }
        }
    }

    private fun hideModeConfirmation() {
        modeConfirmationJob?.cancel()
        modeConfirmationJob = null
        rootView.findViewById<FrameLayout>(R.id.layout_mode_confirmation)?.visibility = View.GONE
        (rootView as? ViewGroup)?.getChildAt(0)?.importantForAccessibility =
            View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }

    private fun configureGraceControls(controls: AppLimitGraceControls?) {
        val container = rootView.findViewById<LinearLayout>(R.id.layout_app_limit_grace) ?: return
        if (controls == null) {
            container.visibility = View.GONE
            return
        }

        container.visibility = View.VISIBLE
        val normalControls = rootView.findViewById<LinearLayout>(R.id.layout_normal_grace)
        val cooldownStatus = rootView.findViewById<TextView>(R.id.tv_grace_cooldown)
        val emergencyButton = rootView.findViewById<Button>(R.id.btn_emergency_grace)
        val options = controls.optionsMinutes
        val startNormal = controls.onStartNormal

        if (startNormal != null && options.isNotEmpty()) {
            normalControls?.visibility = View.VISIBLE
            cooldownStatus?.visibility = View.GONE
            val showEmergency = controls.emergencyAvailable && controls.onStartEmergency != null
            emergencyButton?.apply {
                visibility = if (showEmergency) View.VISIBLE else View.GONE
                setOnClickListener(
                    if (showEmergency) {
                        View.OnClickListener { controls.onStartEmergency?.invoke() }
                    } else {
                        null
                    }
                )
            }
            val selectedDuration = rootView.findViewById<TextView>(R.id.tv_grace_duration)
            val seekBar = rootView.findViewById<SeekBar>(R.id.seek_grace_duration)
            val startButton = rootView.findViewById<Button>(R.id.btn_start_grace)
            val defaultIndex = options.indexOf(5).takeIf { it >= 0 } ?: 0

            fun updateSelection(index: Int) {
                val minutes = options[index]
                selectedDuration?.text = context.resources.getQuantityString(
                    R.plurals.app_limit_grace_duration,
                    minutes,
                    minutes
                )
                startButton?.text = context.getString(R.string.app_limit_grace_start, minutes)
                startButton?.setOnClickListener { startNormal(minutes) }
            }

            seekBar?.apply {
                max = options.lastIndex
                progress = defaultIndex
                contentDescription = context.getString(R.string.app_limit_grace_slider_description)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(
                        seekBar: SeekBar?,
                        progress: Int,
                        fromUser: Boolean
                    ) {
                        updateSelection(progress.coerceIn(options.indices))
                    }

                    override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

                    override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
                })
            }
            updateSelection(defaultIndex)
            return
        }

        normalControls?.visibility = View.GONE
        cooldownStatus?.visibility = View.VISIBLE
        val remainingMinutes = controls.cooldownRemainingMs
            ?.let { ((it + 59_999L) / 60_000L).coerceAtLeast(1L) }
            ?: 1L
        val cooldownText = if (remainingMinutes >= 60L) {
            context.getString(
                R.string.app_limit_grace_cooldown_formatted,
                formatGraceCooldownDuration(
                    remainingMinutes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                )
            )
        } else {
            context.resources.getQuantityString(
                R.plurals.app_limit_grace_cooldown,
                remainingMinutes.toInt(),
                remainingMinutes
            )
        }
        val nextEmergencyMinutes = controls.nextEmergencyRemainingMs
            ?.takeIf { !controls.emergencyAvailable && it > 0L }
            ?.let { ((it + 59_999L) / 60_000L).coerceAtLeast(1L) }
        cooldownStatus?.text = if (nextEmergencyMinutes != null) {
            "$cooldownText\n" + context.resources.getQuantityString(
                R.plurals.app_limit_emergency_grace_cooldown,
                nextEmergencyMinutes.toInt(),
                nextEmergencyMinutes
            )
        } else {
            cooldownText
        }
        emergencyButton?.apply {
            visibility = if (controls.emergencyAvailable) View.VISIBLE else View.GONE
            setOnClickListener { controls.onStartEmergency?.invoke() }
        }
    }

    fun dispose() {
        handler.removeCallbacks(enableCloseRunnable)
        agendaScope.cancel()
        rootView.animate().cancel()
    }

    private fun loadAgenda() {
        agendaScope.launch {
            val result = withContext(Dispatchers.IO) {
                CalendarAgenda.loadTodayVisibleInstances(context)
            }
            val items = when (result) {
                is CalendarAgendaLoadResult.Available -> result.items
                CalendarAgendaLoadResult.PermissionRequired,
                CalendarAgendaLoadResult.Unavailable -> emptyList()
            }
            updateAgenda(items)
        }
    }

    private fun configureCloseButton(button: Button, enabled: Boolean) {
        button.isEnabled = enabled
        button.text = context.getString(
            if (enabled) R.string.active_close else R.string.active_close_delayed
        )
        button.setTextColor(
            context.getColor(
                if (enabled) R.color.graphite_background else R.color.graphite_text_disabled
            )
        )
        button.backgroundTintList = ColorStateList.valueOf(
            context.getColor(
                if (enabled) R.color.graphite_text_primary else R.color.graphite_disabled_surface
            )
        )
    }

    private fun updateGoals() {
        val items = if (activeGoalMode == GoalMode.LONG_TERM) {
            activeGoalConfig.longTermItems
        } else {
            activeGoalConfig.shortTermItems
        }
        rootView.findViewById<TextView>(R.id.tv_goal_mode)?.text = if (
            activeGoalMode == GoalMode.LONG_TERM
        ) {
            context.getString(R.string.active_long_term_goals)
        } else {
            context.getString(R.string.active_short_term_goals)
        }
        val taskContainer = rootView.findViewById<LinearLayout>(R.id.layout_goal_tasks) ?: return
        taskContainer.removeAllViews()

        if (items.isEmpty()) {
            taskContainer.addView(createEmptyGoalsView())
            return
        }

        items.forEach { item ->
            taskContainer.addView(createGoalRow(item))
        }
    }

    private fun createGoalRow(goalText: String): View {
        val completed = GoalCompletionStore.isCompleted(context, activeGoalMode, goalText)
        val rowKey = GoalCompletionKeys.taskKey(activeGoalMode, goalText)
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            background = makeRoundedBackground(
                context.getColor(
                    if (completed) {
                        R.color.graphite_surface_elevated
                    } else {
                        R.color.graphite_surface
                    }
                ),
                8
            )
            setPadding(dp(8), dp(8), dp(12), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(8)
            }
        }

        val checkbox = CheckBox(context).apply {
            tag = "check:$rowKey"
            isChecked = completed
            isClickable = false
            isFocusable = false
            buttonTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(
                    context.getColor(R.color.graphite_text_primary),
                    context.getColor(R.color.graphite_text_secondary)
                )
            )
        }
        row.addView(
            checkbox,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val taskText = TextView(context).apply {
            text = goalText
            textSize = 17f
            setTextColor(
                context.getColor(
                    if (completed) {
                        R.color.graphite_text_secondary
                    } else {
                        R.color.graphite_text_primary
                    }
                )
            )
            if (completed) {
                paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
                alpha = 0.78f
            }
        }
        row.addView(
            taskText,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        row.setOnClickListener {
            if (GoalCompletionStore.isCompleted(context, activeGoalMode, goalText)) {
                GoalCompletionStore.clearCompleted(context, activeGoalMode, goalText)
                updateGoals()
            } else {
                showCompletionModal(ActiveGoalTask(activeGoalMode, goalText))
            }
        }
        return row
    }

    private fun createEmptyGoalsView(): View = TextView(context).apply {
        text = context.getString(R.string.active_no_goals)
        textSize = 18f
        setTextColor(context.getColor(R.color.graphite_text_primary))
        setPadding(dp(6), dp(6), dp(6), dp(6))
    }

    private fun showCompletionModal(task: ActiveGoalTask) {
        val modal = rootView.findViewById<FrameLayout>(R.id.layout_completion_modal) ?: return
        modal.getChildAt(0)?.setOnClickListener { }
        modal.visibility = View.VISIBLE
        modal.alpha = 0f
        modal.animate().alpha(1f).setDuration(120L).start()
        modal.setOnClickListener { hideCompletionModal() }

        modal.findViewById<TextView>(R.id.tv_completion_task)?.text = task.text
        modal.findViewById<Button>(R.id.btn_done_today)?.setOnClickListener {
            hideCompletionModal()
            GoalCompletionStore.markCompleted(context, task.mode, task.text)
            updateGoals()
            runCompletionCelebration(GoalCompletionKeys.taskKey(task.mode, task.text))
        }
        modal.findViewById<Button>(R.id.btn_remove_goal)?.setOnClickListener {
            hideCompletionModal()
            GoalCompletionStore.clearCompleted(context, task.mode, task.text)
            activeGoalConfig = GoalSettings.removeGoal(context, task.mode, task.text)
            updateGoals()
        }
        modal.findViewById<Button>(R.id.btn_cancel_completion)?.setOnClickListener {
            hideCompletionModal()
        }
    }

    private fun hideCompletionModal() {
        rootView.findViewById<FrameLayout>(R.id.layout_completion_modal)?.apply {
            animate().cancel()
            visibility = View.GONE
            alpha = 1f
        }
    }

    private fun runCompletionCelebration(rowKey: String) {
        pulseCompletedCheck(rowKey)
        val celebration = rootView.findViewById<FrameLayout>(R.id.layout_celebration) ?: return
        val dots = rootView.findViewById<FrameLayout>(R.id.layout_celebration_dots) ?: return
        val banner = rootView.findViewById<TextView>(R.id.tv_celebration_banner) ?: return

        celebration.visibility = View.VISIBLE
        celebration.alpha = 1f
        dots.removeAllViews()
        startDotBurst(dots)

        banner.animate().cancel()
        banner.visibility = View.VISIBLE
        banner.alpha = 0f
        banner.translationY = -dp(12).toFloat()
        banner.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(180L)
            .withEndAction {
                banner.animate()
                    .alpha(0f)
                    .translationY(-dp(8).toFloat())
                    .setStartDelay(850L)
                    .setDuration(260L)
                    .withEndAction {
                        banner.visibility = View.GONE
                        celebration.visibility = View.GONE
                        dots.removeAllViews()
                    }
                    .start()
            }
            .start()
    }

    private fun pulseCompletedCheck(rowKey: String) {
        val checkView = rootView.findViewWithTag<View>("check:$rowKey") ?: return
        checkView.animate().cancel()
        checkView.scaleX = 1f
        checkView.scaleY = 1f
        checkView.animate()
            .scaleX(1.28f)
            .scaleY(1.28f)
            .setDuration(140L)
            .withEndAction {
                checkView.animate().scaleX(1f).scaleY(1f).setDuration(180L).start()
            }
            .start()
    }

    private fun startDotBurst(dots: FrameLayout) {
        val goalPanel = rootView.findViewById<View>(R.id.layout_goal_tasks) ?: return
        dots.post {
            val rootLocation = IntArray(2)
            val goalLocation = IntArray(2)
            rootView.getLocationOnScreen(rootLocation)
            goalPanel.getLocationOnScreen(goalLocation)

            val centerX = goalLocation[0] - rootLocation[0] + goalPanel.width / 2
            val centerY = goalLocation[1] - rootLocation[1] +
                goalPanel.height.coerceAtMost(dp(220)) / 2
            val offsets = listOf(
                -120 to -58,
                -74 to -88,
                -28 to -48,
                24 to -92,
                78 to -54,
                128 to -84,
                -96 to 4,
                96 to 8
            )
            val colors = intArrayOf(
                context.getColor(R.color.graphite_text_primary),
                context.getColor(R.color.graphite_text_emphasis),
                context.getColor(R.color.graphite_text_secondary),
                context.getColor(R.color.graphite_text_disabled)
            )

            offsets.forEachIndexed { index, offset ->
                val dotSize = dp(if (index % 2 == 0) 8 else 6)
                val dot = View(context).apply {
                    alpha = 0f
                    scaleX = 0.5f
                    scaleY = 0.5f
                    background = makeOvalBackground(colors[index % colors.size])
                }
                dots.addView(
                    dot,
                    FrameLayout.LayoutParams(dotSize, dotSize).apply {
                        leftMargin = centerX - dotSize / 2
                        topMargin = centerY - dotSize / 2
                    }
                )
                dot.animate()
                    .alpha(0f)
                    .scaleX(1.25f)
                    .scaleY(1.25f)
                    .translationX(dp(offset.first).toFloat())
                    .translationY(dp(offset.second).toFloat())
                    .setDuration(850L)
                    .withStartAction { dot.alpha = 1f }
                    .withEndAction { (dot.parent as? ViewGroup)?.removeView(dot) }
                    .start()
            }
        }
    }

    private fun updateAgenda(items: List<TodayCalendarItem>) {
        val agendaLayout = rootView.findViewById<View>(R.id.layout_calendar_agenda)
        val agendaText = rootView.findViewById<TextView>(R.id.tv_calendar_agenda)
        if (items.isEmpty()) {
            agendaLayout?.visibility = View.GONE
            agendaText?.text = ""
            return
        }

        agendaLayout?.visibility = View.VISIBLE
        val visibleItems = items.take(5)
        val remainingCount = items.size - visibleItems.size
        val agendaLines = visibleItems.map { "- ${CalendarAgenda.formatForAgenda(it)}" }
            .toMutableList()
        if (remainingCount > 0) {
            agendaLines += context.getString(R.string.active_more_agenda_items, remainingCount)
        }
        agendaText?.text = agendaLines.joinToString(separator = "\n")
    }

    private fun makeRoundedBackground(color: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
        }

    private fun makeOvalBackground(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()

    private data class ActiveGoalTask(val mode: GoalMode, val text: String)

    private companion object {
        const val ACTIVE_CLOSE_DELAY_MS = 5_000L
    }
}
