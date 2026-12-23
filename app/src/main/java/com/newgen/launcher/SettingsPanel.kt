package com.newgen.launcher

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.ScrollView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Right-side TV settings panel with a scrollable list of D-pad controls.
 * Keeps the speed-test state, so the last result shows again when the panel is reopened.
 */
class SettingsPanel(
    private val context: Context,
    private val scope: CoroutineScope,
    private val root: View,
    private val settings: () -> ShowcaseSettings,
    private val changeSettings: (ShowcaseSettings) -> Unit,
    private val action: (Action) -> Unit,
    private val updates: LauncherUpdates,
    private val accent: () -> Int,
) {
    enum class Action { HIDDEN, EXPORT, IMPORT, RELEASES, DIAGNOSTICS }
    private val dp = context.resources.displayMetrics.density
    private var speedJob: Job? = null
    private var speedLast: String? = null
    private fun px(value: Int) = (value * dp + 0.5f).toInt()

    /** Builds and shows the panel. [onShow] runs just before it appears, [onDismiss] after it closes. */
    fun show(onShow: (PopupWindow) -> Unit, onDismiss: (PopupWindow) -> Unit) {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(18), 0, px(18), px(14))
        }
        fun header(text: String, icon: Int) {
            val top = if (box.childCount == 0) 4 else 16
            box.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(12), px(top), px(12), px(8))
                addView(ImageView(context).apply {
                    setImageResource(icon)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(px(22), px(22)).apply { marginEnd = px(10) })
                addView(TextView(context).apply {
                    this.text = text
                    letterSpacing = 0.10f
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTextColor(0xFFBFCFF1.toInt())
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val refreshers = mutableListOf<() -> Unit>()
        var firstOption: View? = null
        fun optionRow(label: String): Pair<LinearLayout, TextView> {
            val valueView = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(ContextCompat.getColorStateList(context, R.color.settings_row_value))
                gravity = Gravity.END
                isDuplicateParentStateEnabled = true
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f)
            }
            val rowView = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ContextCompat.getDrawable(context, R.drawable.settings_row_background)
                tintFocus(accent())
                minimumHeight = px(48)
                setPadding(px(14), px(8), px(14), px(8))
                isFocusable = true
                isClickable = true
                addView(TextView(context).apply {
                    text = label
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                    setTextColor(ContextCompat.getColorStateList(context, R.color.settings_row_label))
                    isDuplicateParentStateEnabled = true
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = px(12)
                    }
                })
                addView(valueView)
            }
            box.addView(rowView, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = px(4) })
            if (firstOption == null) firstOption = rowView
            return rowView to valueView
        }
        fun option(label: String, value: () -> String, enabled: () -> Boolean, cycle: (Int) -> Unit) {
            val (rowView, valueView) = optionRow(label)
            val refresh = {
                val on = enabled()
                rowView.isFocusable = on
                rowView.alpha = if (on) 1f else 0.35f
                valueView.text = if (on) "‹  ${value()}  ›" else value()
            }
            refreshers += refresh
            rowView.setOnClickListener { cycle(1); refreshers.forEach { it() } }
            rowView.setOnKeyListener { _, keyCode, event ->
                val dir = when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> -1
                    KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                    else -> return@setOnKeyListener false
                }
                if (event.action == KeyEvent.ACTION_DOWN) { cycle(dir); refreshers.forEach { it() } }
                true
            }
            refresh()
        }

        fun <T> next(list: List<T>, cur: T, dir: Int): T = list[(list.indexOf(cur).coerceAtLeast(0) + dir).mod(list.size)]
        fun mbpsText(v: Double) = if (v < 10) "%.1f".format(v) else "%.0f".format(v)

        header("BACKGROUND", R.drawable.settings_icon_background)
        option("Show", { settings().show.label }, { true }) { dir ->
            val s = settings()
            changeSettings(s.copy(show = next(ShowcaseSettings.Show.entries, s.show, dir)))
        }
        option("List", { settings().list.label }, { true }) { dir ->
            val s = settings()
            changeSettings(s.copy(list = next(ShowcaseSettings.ListKind.entries, s.list, dir)))
        }
        option("Genre", {
            val s = settings()
            if (!s.genreApplies) "By year" else s.genre ?: "Any"
        }, { settings().genreApplies }) { dir ->
            val s = settings()
            changeSettings(s.copy(genre = next(s.genreOptions(), s.genre, dir)))
        }
        option("Change every", { "${settings().intervalSec}s" }, { true }) { dir ->
            val s = settings()
            changeSettings(s.copy(intervalSec = next(ShowcaseSettings.INTERVALS, s.intervalSec, dir)))
        }
        option("Screensaver", {
            when (val seconds = settings().idleSec) {
                0 -> "Off"
                in 1..59 -> "${seconds}s"
                else -> "${seconds / 60} min"
            }
        }, { true }) { dir ->
            val s = settings()
            changeSettings(s.copy(idleSec = next(ShowcaseSettings.IDLE_TIMES, s.idleSec, dir)))
        }
        option("Animation speed", { settings().motion.label }, { true }) { dir ->
            val s = settings()
            changeSettings(s.copy(motion = next(ShowcaseSettings.Motion.entries, s.motion, dir)))
        }
        header("PLAYBACK", R.drawable.settings_icon_playback)
        option("Trailers", {
            val s = settings()
            if (!s.autoplayTrailers) "Manual" else if (s.autoplaySound) "Autoplay with sound" else "Autoplay muted"
        }, { true }) { dir ->
            val s = settings()
            val cur = if (!s.autoplayTrailers) 0 else if (s.autoplaySound) 2 else 1
            val n = (cur + (if (dir < 0) -1 else 1)).mod(3)
            changeSettings(s.copy(autoplayTrailers = n != 0, autoplaySound = n == 2))
        }
        option("Fullscreen timer", { if (settings().playbackTime) "Playback time" else "Total time" },
            { settings().autoplayTrailers }) { _ ->
            val s = settings()
            changeSettings(s.copy(playbackTime = !s.playbackTime))
        }
        option("Fullscreen titles", { if (settings().trailersOnly) "Trailers only" else "All titles" },
            { settings().autoplayTrailers }) { _ ->
            val s = settings()
            changeSettings(s.copy(trailersOnly = !s.trailersOnly))
        }
        option("When music plays", { if (settings().musicView) "Music view" else "Keep movies" }, { true }) { _ ->
            val s = settings()
            changeSettings(s.copy(musicView = !s.musicView))
        }
        header("NETWORK", R.drawable.settings_icon_network)
        option("Live traffic", { if (settings().network) "On" else "Off" }, { true }) { _ ->
            val s = settings()
            changeSettings(s.copy(network = !s.network))
        }
        val (speedRow, speedValue) = optionRow("Speed test")
        speedValue.text = speedLast ?: "Run"
        speedRow.setOnClickListener {
            if (speedJob?.isActive == true) return@setOnClickListener
            speedJob = scope.launch {
                try {
                    val r = SpeedTest.run { stage, mbps ->
                        speedValue.text = when (stage) {
                            SpeedTest.Stage.PING -> "Ping…"
                            SpeedTest.Stage.DOWN -> "↓ ${mbpsText(mbps)} Mbps"
                            SpeedTest.Stage.UP -> "↑ ${mbpsText(mbps)} Mbps"
                        }
                    }
                    val done = "↓ ${mbpsText(r.downMbps)}  ↑ ${mbpsText(r.upMbps)} Mbps  ${r.pingMs} ms"
                    speedLast = done
                    speedValue.text = done
                } catch (e: IOException) {
                    speedValue.text = "No connection"
                }
            }
        }

        header("APPS & SETTINGS", R.drawable.settings_icon_apps)
        fun command(title: String, label: String, target: Action) {
            val (row, value) = optionRow(title)
            value.text = label
            row.setOnClickListener { action(target) }
        }
        command("Hidden apps", "Manage", Action.HIDDEN)
        command("Back up settings", "Save file", Action.EXPORT)
        command("Restore settings", "Choose file", Action.IMPORT)
        header("NEWGEN · v${updates.installed}", R.drawable.settings_icon_update)
        option("Auto updates", { if (settings().autoUpdates) "Daily" else "Off" }, { true }) { _ ->
            val s = settings()
            changeSettings(s.copy(autoUpdates = !s.autoUpdates))
        }
        val (updateRow, updateValue) = optionRow("Update")
        updateRow.setOnClickListener { updates.select() }
        val (checkRow, checkValue) = optionRow("Check GitHub")
        checkValue.text = "Check now"
        checkRow.setOnClickListener { updates.checkNow() }
        fun renderUpdate(status: LauncherUpdates.Status) {
            updateValue.text = status.message
            if (status.tag == null && checkRow.hasFocus()) updateRow.requestFocus()
            checkRow.visibility = if (status.tag != null) View.VISIBLE else View.GONE
        }
        val openingStatus = updates.status.value
        renderUpdate(openingStatus)
        val updateObserver = scope.launch { updates.status.collect { renderUpdate(it) } }
        command("Release notes", "Open GitHub", Action.RELEASES)
        command("Diagnostics", "View", Action.DIAGNOSTICS)
        val scroll = ScrollView(context).apply {
            isFocusable = false
            isVerticalScrollBarEnabled = true
            addView(box, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
        }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.settings_panel_background)
            clipToOutline = true
            addView(TextView(context).apply {
                text = "Settings"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
                setTextColor(Color.WHITE)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(px(30), px(18), px(30), px(12))
                ViewCompat.setAccessibilityHeading(this, true)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        val scrim = FrameLayout(context).apply {
            val inset = px(20)
            val availableWidth = root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            setPadding(inset, inset, inset, inset)
            setBackgroundColor(0x99040812.toInt())
            addView(panel, FrameLayout.LayoutParams(
                minOf(px(480), (availableWidth - 2 * inset).coerceAtLeast(1)),
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.END or Gravity.CENTER_VERTICAL,
            ))
        }
        val popup = PopupWindow(scrim, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, true)
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.animationStyle = android.R.style.Animation_Dialog
        popup.isClippingEnabled = false
        popup.setOnDismissListener {
            speedJob?.cancel()
            updateObserver.cancel()
            onDismiss(popup)
        }
        onShow(popup)
        popup.showAtLocation(root, Gravity.CENTER, 0, 0)
        (if (openingStatus.canInstall) updateRow else firstOption)?.requestFocus()
    }
}
