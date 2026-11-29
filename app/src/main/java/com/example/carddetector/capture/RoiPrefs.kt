package com.example.carddetector.capture

import android.content.Context
import com.example.carddetector.detection.Region
import com.example.carddetector.detection.Roi

/** Persistencia de las regiones (las comparten la pantalla principal y los marcos flotantes). */
object RoiPrefs {
    private const val PREFS = "card_detector"

    // La mano conserva las claves de versiones anteriores ("roi_*") para no perder la región ya guardada.
    private fun prefix(region: Region) = if (region == Region.HAND) "roi" else "table"

    fun load(context: Context, region: Region): FloatArray {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val d = region.defaultRoi
        val k = prefix(region)
        return Roi.sanitize(
            floatArrayOf(
                p.getFloat("${k}_left", d[0]), p.getFloat("${k}_top", d[1]),
                p.getFloat("${k}_right", d[2]), p.getFloat("${k}_bottom", d[3]),
            ),
            d,
        )
    }

    fun save(context: Context, region: Region, roi: FloatArray) {
        val r = Roi.sanitize(roi, region.defaultRoi)
        val k = prefix(region)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putFloat("${k}_left", r[0]).putFloat("${k}_top", r[1])
            .putFloat("${k}_right", r[2]).putFloat("${k}_bottom", r[3])
            .apply()
    }
}
