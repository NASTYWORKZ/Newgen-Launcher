package com.newgen.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.view.View
import java.util.concurrent.ConcurrentHashMap

/** Soft coloured halo drawn behind a focused tile. [pad] is how far the halo reaches past the tile. */
class GlowView(context: Context, private val pad: Float, private val radius: Float) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    var color: Int = Color.WHITE
        set(value) {
            if (field == value) return
            field = value
            paint.color = value
            paint.setShadowLayer(pad * 0.85f, 0f, 0f, value)
            invalidate()
        }

    init {
        // setShadowLayer on shapes only works on a software layer; the view is small.
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        paint.color = color
        paint.setShadowLayer(pad * 0.85f, 0f, 0f, color)
    }

    /** Told when the halo can or can no longer be seen, including when another app covers the launcher. */
    var onShownChanged: ((Boolean) -> Unit)? = null

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        onShownChanged?.invoke(isVisible)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRoundRect(pad, pad, width - pad, height - pad, radius, radius, paint)
    }

    companion object {
        private val cache = ConcurrentHashMap<String, Int>()
        const val NEUTRAL = 0xFFC9D4FF.toInt()

        /** The tile's predominant colour, brightened enough to glow; a soft neutral for grey artwork. */
        fun dominantColor(key: String, drawable: Drawable?): Int {
            if (drawable == null) return NEUTRAL
            return cache.getOrPut(key) { runCatching { compute(drawable) }.getOrDefault(NEUTRAL) }
        }

        /** Caches the colour for a newly loaded app, so binding it does not draw on the UI thread. */
        fun precompute(key: String, drawable: Drawable?) {
            cache[key] = if (drawable == null) NEUTRAL else runCatching { compute(drawable) }.getOrDefault(NEUTRAL)
        }

        private fun compute(d: Drawable): Int {
            val n = 24
            val bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
            val old = d.copyBounds()
            d.setBounds(0, 0, n, n)
            d.draw(Canvas(bmp))
            d.bounds = old
            val px = IntArray(n * n)
            bmp.getPixels(px, 0, n, 0, 0, n, n)
            bmp.recycle()
            val buckets = 12
            val weight = FloatArray(buckets)
            val sumH = FloatArray(buckets); val sumS = FloatArray(buckets); val sumV = FloatArray(buckets)
            val hsv = FloatArray(3)
            for (p in px) {
                if (Color.alpha(p) < 128) continue
                Color.colorToHSV(p, hsv)
                val w = hsv[1] * hsv[1] * hsv[2]
                if (w < 0.04f) continue
                val b = ((hsv[0] / 360f) * buckets).toInt().coerceIn(0, buckets - 1)
                weight[b] += w; sumH[b] += hsv[0] * w; sumS[b] += hsv[1] * w; sumV[b] += hsv[2] * w
            }
            val best = weight.indices.maxByOrNull { weight[it] } ?: return NEUTRAL
            val w = weight[best]
            if (w < 2f) return NEUTRAL
            return Color.HSVToColor(floatArrayOf(
                sumH[best] / w,
                (sumS[best] / w).coerceIn(0.55f, 0.95f),
                (sumV[best] / w).coerceAtLeast(0.9f),
            ))
        }
    }
}
