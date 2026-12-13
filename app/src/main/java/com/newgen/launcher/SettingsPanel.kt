package com.newgen.launcher

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.ScrollView
import kotlinx.coroutines.CancellationException
import androidx.core.content.ContextCompat
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Centred settings overlay over a 50% scrim, same visual language as the long-press menu.
 * Keeps the speed-test state, so the last result shows again when the panel is reopened.
 */
class SettingsPanel(
    private val context: Context,
    private val scope: CoroutineScope,
    private val root: View,
    private val settings: () -> ShowcaseSettings,
    private val changeSettings: (ShowcaseSettings) -> Unit,
    private val action: (Action) -> Unit,
) {
    enum class Action { HIDDEN, EXPORT, IMPORT, RELEASES }
    private var updateJob: Job? = null
    private val dp = context.resources.displayMetrics.density
    private var speedJob: Job? = null
    private var speedLast: String? = null

    /** Builds and shows the panel. [onShow] runs just before it appears, [onDismiss] after it closes. */
    fun show(onShow: (PopupWindow) -> Unit, onDismiss: (PopupWindow) -> Unit) {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.menu_bg)
            val p = (8 * dp).toInt()
            setPadding(p, p, p, p)
        }
        fun header(text: String) {
            box.addView(TextView(context).apply {
                this.text = text
                letterSpacing = 0.14f
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                setTextColor(0x80FFFFFF.toInt())
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                val top = if (box.childCount == 0) 6 else 14
                setPadding((14 * dp).toInt(), (top * dp).toInt(), 0, (6 * dp).toInt())
            })
        }
        val refreshers = mutableListOf<() -> Unit>()
        var firstOption: View? = null
        fun optionRow(label: String): Pair<LinearLayout, TextView> {
            val valueView = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setTextColor(ContextCompat.getColorStateList(context, R.color.pill_text))
                gravity = Gravity.END
                isDuplicateParentStateEnabled = true
                layoutParams = LinearLayout.LayoutParams((160 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            val rowView = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ContextCompat.getDrawable(context, R.drawable.menu_item_bg)
                setPadding((14 * dp).toInt(), (9 * dp).toInt(), (14 * dp).toInt(), (9 * dp).toInt())
                isFocusable = true
                isClickable = true
                addView(TextView(context).apply {
                    text = label
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(ContextCompat.getColorStateList(context, R.color.menu_label))
                    isDuplicateParentStateEnabled = true
                    layoutParams = LinearLayout.LayoutParams((130 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
                })
                addView(valueView)
            }
            box.addView(rowView)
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

        header("BACKGROUND")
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
        header("PLAYBACK")
        option("Trailers", {
            val s = settings()
            if (!s.autoplayTrailers) "Manual" else if (s.autoplaySound) "Autoplay with sound" else "Autoplay muted"
        }, { true }) { dir ->
            val s = settings()
            val cur = if (!s.autoplayTrailers) 0 else if (s.autoplaySound) 2 else 1
            val n = (cur + (if (dir < 0) -1 else 1)).mod(3)
            changeSettings(s.copy(autoplayTrailers = n != 0, autoplaySound = n == 2))
        }
        option("When music plays", { if (settings().musicView) "Music view" else "Keep movies" }, { true }) { _ ->
            val s = settings()
            changeSettings(s.copy(musicView = !s.musicView))
        }
        header("NETWORK")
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

        header("APPS & SETTINGS")
        fun command(title: String, label: String, target: Action) {
            val (row, value) = optionRow(title)
            value.text = label
            row.setOnClickListener { action(target) }
        }
        command("Hidden apps", "Manage", Action.HIDDEN)
        command("Back up settings", "Save file", Action.EXPORT)
        command("Restore settings", "Choose file", Action.IMPORT)
        val installed = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        val (updateRow, updateValue) = optionRow("Updates · v$installed")
        updateValue.text = "Check GitHub"
        var newer = false
        updateRow.setOnClickListener {
            if (newer) {
                action(Action.RELEASES)
            } else if (updateJob?.isActive != true) {
                updateJob = scope.launch {
                    updateValue.text = "Checking…"
                    try {
                        val tag = ReleaseCheck.latest()
                        newer = ReleaseCheck.newer(tag, installed)
                        updateValue.text = if (newer) "$tag · Open release" else "Up to date"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        updateValue.text = "Check failed · Retry"
                    }
                }
            }
        }
        val scroll = ScrollView(context).apply {
            isFocusable = false
            isVerticalScrollBarEnabled = true
            addView(box)
        }
        val scrim = FrameLayout(context).apply {
            val inset = (24 * dp).toInt()
            setPadding(0, inset, 0, inset)
            setBackgroundColor(0x80000000.toInt())
            addView(scroll, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER,
            ))
        }
        val popup = PopupWindow(scrim, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, true)
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.animationStyle = android.R.style.Animation_Dialog
        popup.isClippingEnabled = false
        popup.setOnDismissListener {
            speedJob?.cancel()
            updateJob?.cancel()
            onDismiss(popup)
        }
        onShow(popup)
        popup.showAtLocation(root, Gravity.CENTER, 0, 0)
        firstOption?.requestFocus()
    }
}
