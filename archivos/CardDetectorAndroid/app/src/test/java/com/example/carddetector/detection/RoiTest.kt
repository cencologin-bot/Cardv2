package com.example.carddetector.detection

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RoiTest {

    @Test
    fun sanitize_returnsDefaultForInvalidInput() {
        assertArrayEquals(Roi.DEFAULT, Roi.sanitize(null), 0f)
        assertArrayEquals(Roi.DEFAULT, Roi.sanitize(floatArrayOf(0f, 0f, 1f)), 0f)
        assertArrayEquals(Roi.DEFAULT, Roi.sanitize(floatArrayOf(0f, Float.NaN, 1f, 1f)), 0f)
        assertArrayEquals(Roi.DEFAULT, Roi.sanitize(floatArrayOf(0f, 0f, Float.POSITIVE_INFINITY, 1f)), 0f)
    }

    @Test
    fun sanitize_keepsValidRegion() {
        val r = floatArrayOf(0.1f, 0.2f, 0.6f, 0.9f)
        assertArrayEquals(r, Roi.sanitize(r), 1e-6f)
    }

    @Test
    fun sanitize_clampsAndEnforcesMinimumSize() {
        val r = Roi.sanitize(floatArrayOf(-1f, 2f, -3f, 0.5f))
        assertTrue(r[0] in 0f..1f && r[1] in 0f..1f && r[2] in 0f..1f && r[3] in 0f..1f)
        assertTrue(r[2] - r[0] >= Roi.MIN_SIZE - 1e-6f)
        assertTrue(r[3] - r[1] >= Roi.MIN_SIZE - 1e-6f)
    }

    @Test
    fun toPixels_fullScreen() {
        assertArrayEquals(intArrayOf(0, 0, 1080, 2400), Roi.toPixels(floatArrayOf(0f, 0f, 1f, 1f), 1080, 2400))
    }

    @Test
    fun toPixels_staysInsideImageAndHasPositiveSize() {
        val sizes = listOf(1 to 1, 2 to 2, 100 to 50, 1080 to 2400)
        val regions = listOf(
            floatArrayOf(0f, 0f, 1f, 1f),
            floatArrayOf(0.95f, 0.95f, 1f, 1f),
            floatArrayOf(0.12f, 0.18f, 0.88f, 0.82f),
            floatArrayOf(5f, -5f, 9f, 9f),
        )
        for ((w, h) in sizes) for (roi in regions) {
            val (x, y, rw, rh) = Roi.toPixels(roi, w, h).toList()
            assertTrue("x=$x y=$y w=$rw h=$rh en ${w}x$h", x >= 0 && y >= 0 && rw >= 1 && rh >= 1)
            assertTrue("sale de la imagen: x=$x+$rw > $w", x + rw <= w && y + rh <= h)
        }
    }

    @Test
    fun toPixels_nullUsesDefault() {
        // Tolerancia de 1 px: 0.18f * 1000 puede redondear a 179.99998 en Float.
        val px = Roi.toPixels(null, 1000, 1000)
        assertEquals(120f, px[0].toFloat(), 1f)
        assertEquals(180f, px[1].toFloat(), 1f)
        assertEquals(760f, px[2].toFloat(), 2f)
        assertEquals(640f, px[3].toFloat(), 2f)
    }
}
