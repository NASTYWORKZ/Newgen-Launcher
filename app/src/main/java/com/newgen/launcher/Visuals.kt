package com.newgen.launcher

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Shader

/** Bitmap helpers. All of these run once per image, never per frame. */
object Visuals {

    private fun software(src: Bitmap): Bitmap =
        if (src.config == Bitmap.Config.HARDWARE) src.copy(Bitmap.Config.ARGB_8888, false) else src

    /**
     * Cheap heavy blur: shrink to [small] px, then upscale in 2x bilinear steps up to [out] px.
     * Stepwise upscaling avoids the blocky grid a single 16x bilinear stretch leaves behind.
     */
    fun blur(src: Bitmap, small: Int = 16, out: Int = 512): Bitmap {
        val s = software(src)
        val aspect = s.height.toFloat() / s.width
        fun sz(w: Int) = maxOf(1, (w * aspect).toInt())
        var b = Bitmap.createScaledBitmap(s, small * 4, sz(small * 4), true)
        b = Bitmap.createScaledBitmap(b, small, sz(small), true)
        var w = small
        while (w < out) {
            w = minOf(w * 2, out)
            b = Bitmap.createScaledBitmap(b, w, sz(w), true)
        }
        return b
    }

    /** Heavily blurred copy of album art, faded out radially from the top-right corner. */
    fun cornerGlow(src: Bitmap): Bitmap {
        val soft = software(src)
        val tiny = Bitmap.createScaledBitmap(soft, 8, 6, true)
        val mid = Bitmap.createScaledBitmap(tiny, 40, 28, true)
        val out = Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(mid, 14, 10, true), 248, 168, true)
            .copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            shader = RadialGradient(
                out.width.toFloat(), 0f, out.width * 0.95f,
                intArrayOf(Color.BLACK, Color.argb(120, 0, 0, 0), Color.TRANSPARENT),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP,
            )
        }
        c.drawRect(0f, 0f, out.width.toFloat(), out.height.toFloat(), p)
        return out
    }

    /** Average brightness (HSV value, max channel, 0..1) of the mostly-opaque pixels. Saturated reds stay high; dark navy/black logos are low. */
    fun opaqueBrightness(src: Bitmap): Float {
        val s = software(src)
        val w = 48
        val h = maxOf(1, (s.height * w.toFloat() / s.width).toInt())
        val small = Bitmap.createScaledBitmap(s, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        var sum = 0.0
        var weight = 0.0
        for (c in px) {
            val a = Color.alpha(c)
            if (a < 128) continue
            val l = maxOf(Color.red(c), Color.green(c), Color.blue(c)) / 255.0
            sum += l * a
            weight += a
        }
        return if (weight == 0.0) 1f else (sum / weight).toFloat()
    }

    data class Logo(val bitmap: Bitmap, val pad: Int, val tinted: Boolean)

    /**
     * Logo with a soft drop shadow baked in (transparent [Logo.pad] margin around it). Very dark logos are
     * tinted white so they stay readable on dark backdrops.
     */
    fun logoWithShadow(src: Bitmap): Logo {
        val s = software(src)
        val tint = opaqueBrightness(s) < DARK_LOGO_BRIGHTNESS
        val radius = maxOf(4f, s.height * 0.06f)
        val pad = (radius * 2).toInt()
        val out = Bitmap.createBitmap(s.width + pad * 2, s.height + pad * 2, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val offset = IntArray(2)
        val alpha = s.extractAlpha(Paint().apply { maskFilter = BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL) }, offset)
        val shadowPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { color = Color.argb(170, 0, 0, 0) }
        c.drawBitmap(alpha, (pad + offset[0]).toFloat(), (pad + offset[1] + radius * 0.25f), shadowPaint)
        val logoPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            if (tint) colorFilter = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
        }
        c.drawBitmap(s, pad.toFloat(), pad.toFloat(), logoPaint)
        alpha.recycle()
        return Logo(out, pad, tint)
    }

    // Measured on real metahub logos: The Odyssey (navy) 0.41, MobLand (red) 0.92, most others 0.8-1.0.
    private const val DARK_LOGO_BRIGHTNESS = 0.5f
}
