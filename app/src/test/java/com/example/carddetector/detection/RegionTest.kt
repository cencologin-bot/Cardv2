package com.example.carddetector.detection

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RegionTest {

    @Test
    fun maxCards_handTwoTableFive() {
        assertEquals(2, Region.HAND.maxCards)
        assertEquals(5, Region.TABLE.maxCards)
    }

    @Test
    fun defaultRegions_areValidAndDoNotOverlap() {
        for (region in Region.values()) {
            assertArrayEquals(region.defaultRoi, Roi.sanitize(region.defaultRoi), 1e-6f)
        }
        val hand = Region.HAND.defaultRoi
        val table = Region.TABLE.defaultRoi
        assertTrue("la mesa debe quedar por encima de la mano", table[3] <= hand[1])
    }

    @Test
    fun sanitize_usesGivenFallbackForInvalidInput() {
        assertArrayEquals(Region.TABLE.defaultRoi, Roi.sanitize(null, Region.TABLE.defaultRoi), 0f)
        assertArrayEquals(Region.HAND.defaultRoi, Roi.sanitize(floatArrayOf(Float.NaN, 0f, 1f, 1f), Region.HAND.defaultRoi), 0f)
    }

    @Test
    fun colors_areDifferent() {
        assertTrue(Region.HAND.colorArgb != Region.TABLE.colorArgb)
    }
}
