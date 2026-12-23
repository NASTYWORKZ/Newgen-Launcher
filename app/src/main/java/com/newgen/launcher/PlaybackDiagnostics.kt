package com.newgen.launcher

import android.app.ActivityManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat

/** Main-thread playback counters. Keep one instance for the launcher session. */
class PlaybackDiagnostics {
    private var starts = 0L
    private var buffers = 0L
    private var failures = 0L
    private var stalls = 0L
    private var lastStartMs = 0L
    private var lastBufferMs = 0L
    private var lastError = 0
    private var popup: PopupWindow? = null

    fun dismiss() { popup?.dismiss() }

    /** Records the elapsed time from the playback request to the first playing event. */
    fun started(ms: Long) {
        if (ms < 0) return
        starts++
        lastStartMs = ms
    }

    /** Records the duration of a completed buffering episode. */
    fun buffered(ms: Long) {
        if (ms < 0) return
        buffers++
        lastBufferMs = ms
    }

    fun failed(code: Int) {
        failures++
        lastError = code
    }

    fun stalled() {
        stalls++
    }

    /** Shows a snapshot over settings using the attached launcher [root] as the window host. */
    fun show(context: Context, root: View, version: String, focusAccent: Int, onDismiss: () -> Unit) {
        if (!root.isAttachedToWindow || popup?.isShowing == true) return

        val metrics = root.resources.displayMetrics
        fun px(dp: Int) = (dp * metrics.density + 0.5f).toInt()
        fun text(label: String, size: Float, color: Int) = TextView(context).apply {
            text = label
            textSize = size
            setTextColor(color)
        }

        val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val accent = 0xFFBFCFF1.toInt()
        fun heading(label: String) {
            content.addView(text(label, 14f, accent).apply {
                letterSpacing = 0.10f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, px(10), 0, px(4))
                ViewCompat.setAccessibilityHeading(this, true)
            }, MATCH_PARENT, WRAP_CONTENT)
        }
        fun row(label: String, value: String) {
            content.addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = px(33)
                addView(text(label, 17f, Color.WHITE), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(text(value, 17f, accent).apply { gravity = Gravity.END },
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.2f).apply { marginStart = px(12) })
            }, MATCH_PARENT, WRAP_CONTENT)
        }

        heading("THIS SESSION")
        row("Playback starts", if (starts == 0L) "0" else "$starts · last $lastStartMs ms")
        row("Buffering events", if (buffers == 0L) "0" else "$buffers · last $lastBufferMs ms")
        row("Playback failures", if (failures == 0L) "0" else "$failures · last code $lastError")
        row("Stalls", stalls.toString())
        heading("DEVICE")
        row("Launcher version", version)
        row("Operating system", "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        row("Model", Build.MODEL.ifBlank { "Unavailable" })
        row("Available memory", availableMemory(context))
        row("Connection", connectionType(context))

        val scroll = ScrollView(context).apply {
            isFocusable = false
            addView(content, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val close = Button(context).apply {
            text = "Close"
            textSize = 17f
            setAllCaps(false)
            gravity = Gravity.CENTER
            minimumHeight = px(48)
            backgroundTintList = null
            background = ContextCompat.getDrawable(context, R.drawable.settings_row_background)
            tintFocus(focusAccent)
            setTextColor(ContextCompat.getColorStateList(context, R.color.settings_row_label))
            isFocusableInTouchMode = true
            setOnKeyListener { _, keyCode, event ->
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (event.action == KeyEvent.ACTION_DOWN) {
                            scroll.scrollBy(0, if (keyCode == KeyEvent.KEYCODE_DPAD_UP) -px(48) else px(48))
                        }
                        true
                    }
                    else -> false
                }
            }
        }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.settings_panel_background)
            setPadding(px(24), px(16), px(24), px(16))
            addView(text("Playback diagnostics", 26f, Color.WHITE).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                ViewCompat.setAccessibilityHeading(this, true)
            }, MATCH_PARENT, WRAP_CONTENT)
            addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(close, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(10) })
        }
        val scrim = FrameLayout(context).apply {
            val inset = px(20)
            val width = root.width.takeIf { it > 0 } ?: metrics.widthPixels
            val height = root.height.takeIf { it > 0 } ?: metrics.heightPixels
            setPadding(inset, inset, inset, inset)
            setBackgroundColor(0x99040812.toInt())
            addView(panel, FrameLayout.LayoutParams(
                minOf(px(520), (width - 2 * inset).coerceAtLeast(1)),
                minOf(px(500), (height - 2 * inset).coerceAtLeast(1)),
                Gravity.CENTER,
            ))
        }
        val window = PopupWindow(scrim, MATCH_PARENT, MATCH_PARENT, true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            animationStyle = android.R.style.Animation_Dialog
            setOnDismissListener {
                popup = null
                onDismiss()
            }
        }
        close.setOnClickListener { window.dismiss() }
        window.showAtLocation(root, Gravity.CENTER, 0, 0)
        popup = window
        close.requestFocus()
    }

    private fun availableMemory(context: Context): String {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return "Unavailable"
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        return "${info.availMem / (1024 * 1024)} MiB"
    }

    private fun connectionType(context: Context): String {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return "Unavailable"
        return try {
            val network = manager.activeNetwork ?: return "Offline"
            val caps = manager.getNetworkCapabilities(network) ?: return "Unavailable"
            when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> "Bluetooth"
                else -> "Other"
            }
        } catch (_: SecurityException) {
            "Unavailable"
        }
    }
}
