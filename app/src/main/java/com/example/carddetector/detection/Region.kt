package com.example.carddetector.detection

/**
 * Las dos zonas independientes que se capturan: la MANO (hasta 2 cartas) y la MESA (hasta 5 cartas).
 * Cada una tiene su propia región en pantalla, su propio seguimiento y su propio color. Lógica pura (sin Android).
 */
enum class Region(val maxCards: Int, val colorArgb: Int) {
    HAND(maxCards = 2, colorArgb = 0xFF22C55E.toInt()),
    TABLE(maxCards = 5, colorArgb = 0xFF38BDF8.toInt());

    /** Región inicial razonable en una pantalla vertical: mano abajo al centro, mesa en la zona central. */
    val defaultRoi: FloatArray
        get() = when (this) {
            HAND -> floatArrayOf(0.30f, 0.72f, 0.70f, 0.90f)
            TABLE -> floatArrayOf(0.08f, 0.38f, 0.92f, 0.58f)
        }
}
