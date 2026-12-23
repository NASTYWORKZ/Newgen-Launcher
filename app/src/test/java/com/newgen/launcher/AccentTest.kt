package com.newgen.launcher

import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccentTest {

    private fun pixels(count: Int, h: Float, s: Float, v: Float) = List(count) { floatArrayOf(h, s, v) }

    @Test
    fun greyArtworkHasNoPredominantColour() {
        assertNull(predominant(pixels(576, 0f, 0f, 1f)))
        assertNull(predominant(pixels(576, 220f, 0.1f, 0.9f)))
        assertNull(predominant(emptyList()))
    }

    @Test
    fun smallColouredLogoOnWhiteIsFound() {
        val hsv = predominant(pixels(574, 0f, 0f, 1f) + pixels(2, 120f, 1f, 0.8f))!!
        assertEquals(120f, hsv[0], 0.5f)
    }

    @Test
    fun redsOnBothSidesOfZeroCountTogether() {
        // Split at 0 degrees, each red half would lose to the blue.
        val hsv = predominant(pixels(50, 355f, 1f, 1f) + pixels(50, 5f, 1f, 1f) + pixels(70, 220f, 1f, 1f))!!
        assertTrue("hue ${hsv[0]}", hsv[0] < 1f || hsv[0] > 359f)
    }

    @Test
    fun darkColourIsBrightenedEnoughToGlow() {
        assertTrue(predominant(pixels(576, 240f, 1f, 0.3f))!![2] >= 0.9f)
    }

    @Test
    fun softAccentKeepsTheHueAndStaysOpaque() {
        val green = softAccent(0xFF1ED760.toInt())
        assertEquals(0xFF, green ushr 24)
        assertTrue((green shr 8 and 0xFF) > (green shr 16 and 0xFF))
        assertEquals(0xFFFFFFFF.toInt(), softAccent(0xFFFFFFFF.toInt()))
    }

    @Test
    fun focusedTextStaysReadableOnEveryStrongColour() {
        // Weakest text on a focused control: settings_row_value.
        val text = luminance(0x293B5C)
        for (c in listOf(0xE60B0B, 0x0BE60B, 0x0B0BE6, 0xE6E60B, 0xE60BE6, 0x0BE6E6)) {
            val ratio = (luminance(softAccent(c)) + 0.05) / (text + 0.05)
            assertTrue("${c.toString(16)}: $ratio", ratio >= 4.5)
        }
    }

    private fun luminance(rgb: Int): Double {
        fun channel(shift: Int): Double {
            val c = (rgb shr shift and 0xFF) / 255.0
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }
}
