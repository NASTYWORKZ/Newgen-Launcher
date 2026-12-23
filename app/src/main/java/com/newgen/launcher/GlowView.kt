package com.newgen.launcher

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import java.util.concurrent.ConcurrentHashMap

/** Soft coloured halo drawn behind a focused tile. [pad] is how far the halo reaches past the tile. */
class GlowView(context: Context, private val pad: Float, private val radius: Float) : View(context) {

    private val reach = radius + pad
    private val paint = Paint()
    private lateinit var top: Shader
    private lateinit var left: Shader
    private lateinit var corner: Shader

    var color: Int = NEUTRAL
        set(value) {
            if (field == value) return
            field = value
            updateShaders()
            invalidate()
        }

    init {
        updateShaders()
    }

    private fun updateShaders() {
        val rgb = color and 0xFFFFFF
        val inner = rgb or (0x99 shl 24)
        val middle = rgb or 0x33000000
        val edgeStops = intArrayOf(inner, middle, rgb)
        val edgeOffsets = floatArrayOf(0f, 0.55f, 1f)
        top = LinearGradient(0f, -radius, 0f, -reach, edgeStops, edgeOffsets, Shader.TileMode.CLAMP)
        left = LinearGradient(-radius, 0f, -reach, 0f, edgeStops, edgeOffsets, Shader.TileMode.CLAMP)
        corner = RadialGradient(
            0f, 0f, reach,
            intArrayOf(inner, inner, middle, rgb),
            floatArrayOf(0f, radius / reach, (radius + 0.55f * pad) / reach, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    // The strips and corner quadrants meet without overlapping.
    override fun hasOverlappingRendering() = false

    override fun onDraw(canvas: Canvas) {
        val halfWidth = width / 2f - reach
        val halfHeight = height / 2f - reach
        if (halfWidth <= 0f || halfHeight <= 0f) return
        for (i in 0..3) {
            val rightSide = i % 2 != 0
            val bottomSide = i >= 2
            val checkpoint = canvas.save()
            canvas.translate(if (rightSide) width - reach else reach, if (bottomSide) height - reach else reach)
            canvas.scale(if (rightSide) -1f else 1f, if (bottomSide) -1f else 1f)
            paint.shader = corner
            canvas.drawRect(-reach, -reach, 0f, 0f, paint)
            paint.shader = top
            canvas.drawRect(0f, -reach, halfWidth, -radius, paint)
            paint.shader = left
            canvas.drawRect(-reach, 0f, -radius, halfHeight, paint)
            canvas.restoreToCount(checkpoint)
        }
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
            val hsv = px.filter { Color.alpha(it) >= 128 }
                .map { p -> FloatArray(3).also { Color.colorToHSV(p, it) } }
            return predominant(hsv)?.let { Color.HSVToColor(it) } ?: NEUTRAL
        }
    }
}

/** Predominant hue of [pixels] (hue, saturation, value), brightened enough to glow; null for grey artwork. */
internal fun predominant(pixels: List<FloatArray>): FloatArray? {
    val buckets = 12
    val weight = FloatArray(buckets)
    val sumH = FloatArray(buckets); val sumS = FloatArray(buckets); val sumV = FloatArray(buckets)
    for ((h, s, v) in pixels) {
        val w = s * s * v
        if (w < 0.04f) continue
        // Buckets are centred on the primary hues, so reds on both sides of 0 degrees count together.
        val shifted = (h + 15f) % 360f
        val b = (shifted / 30f).toInt().coerceIn(0, buckets - 1)
        weight[b] += w; sumH[b] += shifted * w; sumS[b] += s * w; sumV[b] += v * w
    }
    val best = weight.indices.maxByOrNull { weight[it] } ?: return null
    val w = weight[best]
    // Low enough for a small coloured logo on grey artwork, above a stray tinted pixel.
    if (w < 0.75f) return null
    return floatArrayOf(
        (sumH[best] / w - 15f + 360f) % 360f,
        (sumS[best] / w).coerceIn(0.55f, 0.95f),
        (sumV[best] / w).coerceAtLeast(0.9f),
    )
}

/** [accent] mixed towards white, so the dark text of a focused control stays readable on it. */
internal fun softAccent(accent: Int): Int {
    fun mix(shift: Int): Int {
        val c = (accent shr shift) and 0xFF
        return (c * 35 + 255 * 65) / 100 shl shift
    }
    return (0xFF shl 24) or mix(16) or mix(8) or mix(0)
}

/** Colours this control's white focused background with [accent]; its other states stay as drawn. */
internal fun View.tintFocus(accent: Int) {
    backgroundTintMode = PorterDuff.Mode.MULTIPLY
    backgroundTintList = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
        intArrayOf(softAccent(accent), Color.WHITE),
    )
}
