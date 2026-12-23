package com.newgen.launcher

import android.animation.ValueAnimator
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.roundToInt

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

    override fun onViewRecycled(holder: Holder) {
        holder.resetFocus()
        super.onViewRecycled(holder)
    }

    inner class Holder(v: View) : RecyclerView.ViewHolder(v) {
        private val card: FrameLayout = v.findViewById(R.id.card)
        private val banner: ImageView = v.findViewById(R.id.banner)
        private val icon: ImageView = v.findViewById(R.id.icon)
        private val dim: View = v.findViewById(R.id.dim)
        private val ring: View = v.findViewById(R.id.ring)
        private val label: TextView = v.findViewById(R.id.label)
        private val ringWidth = (2 * v.resources.displayMetrics.density).roundToInt()
        private val halo: GlowView
        private var focusProgress = 0f
        private var focusAnimator: ValueAnimator? = null

        init {
            card.clipToOutline = true
            val d = v.resources.displayMetrics.density
            if (drawerMode) {
                v.layoutParams = (v.layoutParams as ViewGroup.MarginLayoutParams).apply {
                    width = ViewGroup.LayoutParams.MATCH_PARENT
                    marginEnd = 0
                    bottomMargin = (12 * d).roundToInt()
                }
                card.layoutParams = (card.layoutParams as FrameLayout.LayoutParams).apply {
                    width = (128 * d).roundToInt()
                    height = (72 * d).roundToInt()
                }
                (label.layoutParams as FrameLayout.LayoutParams).topMargin = (80 * d).roundToInt()
                icon.layoutParams.width = (32 * d).roundToInt()
                icon.layoutParams.height = (32 * d).roundToInt()
            }
            val pad = v.resources.getDimensionPixelSize(R.dimen.card_glow_padding)
            val radius = v.resources.getDimension(R.dimen.card_corner_radius)
            val cardParams = card.layoutParams
            halo = GlowView(v.context, pad.toFloat(), radius)
            (v as ViewGroup).addView(halo, 0, FrameLayout.LayoutParams(
                cardParams.width + 2 * pad,
                cardParams.height + 2 * pad,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            ).apply { topMargin = -pad })
            renderFocus(0f)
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
            val art = app.banner.takeUnless { app.isSpecial }
            banner.setImageDrawable(art)
            banner.visibility = if (art != null) View.VISIBLE else View.GONE
            icon.visibility = if (art == null) View.VISIBLE else View.GONE
            when {
                app.isSpecial -> icon.setImageResource(
                    if (app.packageName == AppEntry.SETTINGS) R.drawable.ic_gear else R.drawable.ic_grid,
                )
                art == null -> icon.setImageDrawable(app.icon)
                else -> icon.setImageDrawable(null)
            }
            halo.color = app.accent
            // A background tint would also fill the shape's transparent middle, so recolour the stroke itself.
            (ring.background.mutate() as GradientDrawable).setStroke(ringWidth, halo.color)
            resetFocus(itemView.isFocused)
        }

        fun resetFocus(focused: Boolean = false) {
            focusAnimator?.cancel()
            focusAnimator = null
            itemView.translationZ = if (focused) 1f else 0f
            renderFocus(if (focused) 1f else 0f)
        }

        private fun renderFocus(progress: Float) {
            focusProgress = progress
            val scale = 1f + (FOCUS_SCALE - 1f) * progress
            card.scaleX = scale
            card.scaleY = scale
            halo.scaleX = scale
            halo.scaleY = scale
            halo.alpha = progress
            ring.alpha = progress
            dim.alpha = 1f - progress
            val restingLabelAlpha = if (drawerMode) 0.84f else 0f
            label.alpha = restingLabelAlpha + (1f - restingLabelAlpha) * progress
        }

        private fun animateFocus(focused: Boolean) {
            val target = if (focused) 1f else 0f
            if (!ValueAnimator.areAnimatorsEnabled() || target == focusProgress) {
                resetFocus(focused)
                return
            }
            focusAnimator?.cancel()
            itemView.translationZ = if (focused) 1f else 0f
            focusAnimator = ValueAnimator.ofFloat(focusProgress, target).apply {
                duration = motion().duration(FOCUS_DURATION)
                interpolator = FOCUS_INTERPOLATOR
                addUpdateListener { renderFocus(it.animatedValue as Float) }
                start()
            }
        }
    }

    companion object {
        private const val FOCUS_SCALE = 1.06f
        private const val FOCUS_DURATION = 180L
        private val FOCUS_INTERPOLATOR = DecelerateInterpolator()
    }
}
