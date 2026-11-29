package com.example.carddetector.detection

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Región de interés normalizada: [izquierda, arriba, derecha, abajo], cada valor en 0..1 respecto a la pantalla.
 * Lógica pura (sin Android ni OpenCV) para poder probarla con tests unitarios de JVM.
 */
object Roi {
    /** Tamaño mínimo (fracción de la pantalla) en cada eje. */
    const val MIN_SIZE = 0.05f

    val DEFAULT: FloatArray get() = floatArrayOf(0.12f, 0.18f, 0.88f, 0.82f)

    /** Devuelve siempre una región válida ([fallback] si la entrada no sirve): 4 valores finitos, dentro de 0..1 y con tamaño >= [MIN_SIZE]. */
    fun sanitize(raw: FloatArray?, fallback: FloatArray = DEFAULT): FloatArray {
        if (raw == null || raw.size != 4 || raw.any { it.isNaN() || it.isInfinite() }) {
            return if (fallback.size == 4 && fallback.none { it.isNaN() || it.isInfinite() }) fallback.copyOf() else DEFAULT
        }
        val left = raw[0].coerceIn(0f, 1f - MIN_SIZE)
        val top = raw[1].coerceIn(0f, 1f - MIN_SIZE)
        // min(.., 1f): evita que el redondeo de Float deje el límite inferior por encima de 1 (coerceIn lanzaría excepción).
        val right = raw[2].coerceIn(min(left + MIN_SIZE, 1f), 1f)
        val bottom = raw[3].coerceIn(min(top + MIN_SIZE, 1f), 1f)
        return floatArrayOf(left, top, right, bottom)
    }

    /** Convierte la región normalizada a píxeles: [x, y, ancho, alto], siempre dentro de la imagen y con ancho/alto >= 1. */
    fun toPixels(roi: FloatArray?, imageWidth: Int, imageHeight: Int): IntArray {
        val s = sanitize(roi)
        val w = max(imageWidth, 1)
        val h = max(imageHeight, 1)
        val x = (s[0] * w).toInt().coerceIn(0, w - 1)
        val y = (s[1] * h).toInt().coerceIn(0, h - 1)
        val right = (s[2] * w).roundToInt().coerceIn(x + 1, w)
        val bottom = (s[3] * h).roundToInt().coerceIn(y + 1, h)
        return intArrayOf(x, y, right - x, bottom - y)
    }
}
