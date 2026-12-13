package com.newgen.launcher

import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/**
 * Cards for the favourites row ([drawerMode] = false) and the app drawer grid ([drawerMode] = true).
 */
class AppCardAdapter(
    private val drawerMode: Boolean,
    private val motion: () -> ShowcaseSettings.Motion,
    private val onClick: (AppEntry, Int) -> Unit,
    private val onMenu: (AppEntry, Int, View) -> Unit,
    private val onFocus: (Int) -> Unit = {},
) : RecyclerView.Adapter<AppCardAdapter.Holder>() {

    var items: List<AppEntry> = emptyList()
        private set

    fun submit(list: List<AppEntry>) {
        items = list
        @Suppress("NotifyDataSetChanged")
        notifyDataSetChanged()
    }

    fun move(from: Int, to: Int) {
        val m = items.toMutableList()
        m.add(to, m.removeAt(from))
        items = m
        notifyItemMoved(from, to)
    }

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_app_card, parent, false)
        return Holder(v)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(items[position])

    inner class Holder(v: View) : RecyclerView.ViewHolder(v) {
        private val card: FrameLayout = v.findViewById(R.id.card)
        private val banner: ImageView = v.findViewById(R.id.banner)
        private val iconBox: LinearLayout = v.findViewById(R.id.iconBox)
        private val icon: ImageView = v.findViewById(R.id.icon)
        private val iconLabel: TextView = v.findViewById(R.id.iconLabel)
        private val dim: View = v.findViewById(R.id.dim)
        private val ring: View = v.findViewById(R.id.ring)
        private val label: TextView = v.findViewById(R.id.label)
        private lateinit var glow: GlowView
        private var breathe: android.animation.ValueAnimator? = null

        init {
            card.clipToOutline = true
            val d = v.resources.displayMetrics.density
            if (drawerMode) {
                v.layoutParams = (v.layoutParams as ViewGroup.MarginLayoutParams).apply {
                    width = ViewGroup.LayoutParams.MATCH_PARENT
                    marginEnd = 0
                    bottomMargin = (10 * d).toInt()
                }
                card.layoutParams = (card.layoutParams as FrameLayout.LayoutParams).apply {
                    width = (128 * d).toInt(); height = (72 * d).toInt()
                }
                (label.layoutParams as FrameLayout.LayoutParams).topMargin = (80 * d).toInt()
                label.textSize = 11f
                label.alpha = 0.55f
                icon.layoutParams.width = (32 * d).toInt()
                icon.layoutParams.height = (32 * d).toInt()
                iconLabel.visibility = View.GONE
            }
            // Coloured breathing halo behind the card, in place of a plain white focus box.
            val pad = 18 * d
            val clp = card.layoutParams as FrameLayout.LayoutParams
            glow = GlowView(v.context, pad, 9 * d).apply { alpha = 0f }
            // An endless animator keeps ticking behind other apps unless it is paused.
            glow.onShownChanged = { shown -> breathe?.let { if (shown) it.resume() else it.pause() } }
            (v as ViewGroup).addView(glow, 0, FrameLayout.LayoutParams(
                clp.width + (2 * pad).toInt(), clp.height + (2 * pad).toInt(),
                android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL,
            ).apply { topMargin = -pad.toInt() })
            v.setOnFocusChangeListener { _, has ->
                animateFocus(has)
                if (has) bindingAdapterPosition.takeIf { it >= 0 }?.let(onFocus)
            }
            v.setOnClickListener {
                val p = bindingAdapterPosition
                if (p >= 0) onClick(items[p], p)
            }
            // Long-press OK is detected from key repeats (works for real remotes and `input --longpress`).
            v.isLongClickable = false
            var longHandled = false
            v.setOnKeyListener { _, keyCode, event ->
                val p = bindingAdapterPosition
                when (keyCode) {
                    KeyEvent.KEYCODE_MENU -> {
                        if (event.action == KeyEvent.ACTION_UP && p >= 0) onMenu(items[p], p, v)
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount > 0) {
                            if (!longHandled) {
                                longHandled = true
                                v.isPressed = false
                                if (p >= 0) onMenu(items[p], p, v)
                            }
                            true
                        } else if (event.action == KeyEvent.ACTION_UP && longHandled) {
                            longHandled = false
                            v.isPressed = false
                            true
                        } else {
                            if (event.action == KeyEvent.ACTION_DOWN) longHandled = false
                            false
                        }
                    }
                    else -> false
                }
            }
        }

        fun bind(app: AppEntry) {
            label.text = app.label
            if (app.isSpecial) {
                banner.setImageDrawable(null)
                banner.visibility = View.GONE
                iconBox.visibility = View.VISIBLE
                icon.setImageResource(if (app.packageName == AppEntry.SETTINGS) R.drawable.ic_gear else R.drawable.ic_grid)
                icon.alpha = 0.9f
                iconLabel.visibility = View.GONE
            } else if (app.banner != null) {
                banner.visibility = View.VISIBLE
                banner.setImageDrawable(app.banner)
                iconBox.visibility = View.GONE
            } else {
                banner.setImageDrawable(null)
                banner.visibility = View.GONE
                iconBox.visibility = View.VISIBLE
                icon.alpha = 1f
                icon.setImageDrawable(app.icon)
                iconLabel.text = app.label
                // The focused label under the card already names the app; the tiny inner label was unreadable.
                iconLabel.visibility = View.GONE
            }
            val c = if (app.isSpecial) GlowView.NEUTRAL else GlowView.dominantColor(app.packageName, app.banner ?: app.icon)
            glow.color = c
            (ring.background?.mutate() as? android.graphics.drawable.GradientDrawable)?.setStroke(
                (1.5f * itemView.resources.displayMetrics.density).toInt().coerceAtLeast(2),
                androidx.core.graphics.ColorUtils.blendARGB(c, 0xFFFFFFFF.toInt(), 0.35f))
            applyFocusState(itemView.hasFocus() || itemView.isFocused)
        }

        /** Slow pulse of the halo while focused. Compensates for the system animation-speed setting. */
        private fun setBreathing(on: Boolean) {
            breathe?.cancel(); breathe = null
            if (!on) return
            val scale = android.provider.Settings.Global.getFloat(
                itemView.context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
            if (scale <= 0f) { glow.alpha = 0.9f; return }
            breathe = android.animation.ValueAnimator.ofFloat(0.5f, 1f).apply {
                duration = (motion().duration(BREATHE_MS) / scale).toLong()
                repeatCount = android.animation.ValueAnimator.INFINITE
                repeatMode = android.animation.ValueAnimator.REVERSE
                interpolator = android.view.animation.AccelerateDecelerateInterpolator()
                addUpdateListener { glow.alpha = it.animatedValue as Float }
                start()
                if (!glow.isShown) pause()
            }
        }

        private fun applyFocusState(focused: Boolean) {
            val s = if (focused) FOCUS_SCALE else 1f
            card.scaleX = s; card.scaleY = s
            glow.scaleX = s; glow.scaleY = s
            glow.animate().cancel()
            glow.alpha = if (focused) 0.9f else 0f
            setBreathing(focused)
            ring.alpha = if (focused) 1f else 0f
            dim.alpha = if (focused) 0f else 1f
            label.alpha = labelAlpha(focused)
            card.translationZ = if (focused) elevation() else 0f
        }

        private fun labelAlpha(focused: Boolean) = when {
            focused -> 1f
            drawerMode -> 0.55f
            else -> 0f
        }

        private fun elevation() = 14f * itemView.resources.displayMetrics.density

        private fun animateFocus(focused: Boolean) {
            val s = if (focused) FOCUS_SCALE else 1f
            card.animate().scaleX(s).scaleY(s).translationZ(if (focused) elevation() else 0f)
                .setDuration(motion().duration(ANIM)).setInterpolator(DecelerateInterpolator()).start()
            ring.animate().alpha(if (focused) 1f else 0f).setDuration(motion().duration(ANIM)).start()
            glow.animate().scaleX(s).scaleY(s).setDuration(motion().duration(ANIM)).setInterpolator(DecelerateInterpolator()).start()
            if (focused) setBreathing(true) else { setBreathing(false); glow.animate().alpha(0f).setDuration(motion().duration(ANIM)).start() }
            dim.animate().alpha(if (focused) 0f else 1f).setDuration(motion().duration(ANIM)).start()
            label.animate().alpha(labelAlpha(focused)).setDuration(motion().duration(ANIM)).start()
            itemView.translationZ = if (focused) 1f else 0f
        }
    }

    companion object {
        const val FOCUS_SCALE = 1.12f
        const val ANIM = 220L
        const val BREATHE_MS = 1700L
    }
}
