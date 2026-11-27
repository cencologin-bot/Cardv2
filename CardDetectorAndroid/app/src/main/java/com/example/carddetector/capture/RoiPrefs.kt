package com.example.carddetector.capture

import android.content.Context
import com.example.carddetector.detection.Roi

/** Persistencia de la región (la comparten la pantalla principal y la capa flotante). */
object RoiPrefs {
    private const val PREFS = "card_detector"
    private const val KEY_LEFT = "roi_left"
    private const val KEY_TOP = "roi_top"
    private const val KEY_RIGHT = "roi_right"
    private const val KEY_BOTTOM = "roi_bottom"

    fun load(context: Context): FloatArray {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val d = Roi.DEFAULT
        return Roi.sanitize(
            floatArrayOf(
                p.getFloat(KEY_LEFT, d[0]), p.getFloat(KEY_TOP, d[1]),
                p.getFloat(KEY_RIGHT, d[2]), p.getFloat(KEY_BOTTOM, d[3]),
            ),
        )
    }

    fun save(context: Context, roi: FloatArray) {
        val r = Roi.sanitize(roi)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putFloat(KEY_LEFT, r[0]).putFloat(KEY_TOP, r[1])
            .putFloat(KEY_RIGHT, r[2]).putFloat(KEY_BOTTOM, r[3])
            .apply()
    }
}
