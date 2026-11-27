package com.example.carddetector.detection

import org.junit.Assert.assertEquals
import org.junit.Test

class CardLabelsTest {

    @Test
    fun pretty_formatsRankAndSuit() {
        assertEquals("A♥", CardLabels.pretty("Ah"))
        assertEquals("10♣", CardLabels.pretty("Tc"))
        assertEquals("K♦", CardLabels.pretty("Kd"))
        assertEquals("2♠", CardLabels.pretty("2s"))
    }

    @Test
    fun pretty_returnsInputWhenMalformed() {
        assertEquals("", CardLabels.pretty(""))
        assertEquals("Ahx", CardLabels.pretty("Ahx"))
    }

    @Test
    fun pretty_marksUnknownSuit() {
        assertEquals("A?", CardLabels.pretty("Ax"))
    }
}
