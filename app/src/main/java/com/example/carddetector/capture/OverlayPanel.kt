package com.example.carddetector.capture

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.example.carddetector.R
import com.example.carddetector.detection.CardLabels
import com.example.carddetector.detection.CardMatcher
import com.example.carddetector.detection.Region
import kotlin.math.roundToInt

/**
 * Panel flotante sobre otras apps con los resultados en tiempo real de las dos zonas: MANO y MESA.
 * Requiere el permiso "Mostrar sobre otras apps". Se arrastra desde la cabecera; 🔓/🔒 fija los marcos de las
 * regiones y la X detiene la captura. Todas las operaciones de vistas se ejecutan en el hilo principal.
 *
 * Nota: el panel también aparece en la captura; su posición inicial queda arriba a la izquierda, fuera de las
 * regiones por defecto. Si lo arrastras dentro de una región, sus textos entrarán en el análisis.
 */
class OverlayPanel(
    private val context: Context,
    private val onStop: () -> Unit,
    private val onLockChanged: (Boolean) -> Unit,
) {

    private class Section(val title: TextView, val cards: TextView, val region: TextView)

    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private var root: LinearLayout? = null
    private var footer: TextView? = null
    private val sections = HashMap<Region, Section>()
    private var locked = false

    private fun dp(v: Int) = (v * density).roundToInt()

    private fun regionName(region: Region) =
        context.getString(if (region == Region.HAND) R.string.region_hand else R.string.region_table)

    /** Devuelve false si falta el permiso o el sistema rechaza la ventana (la captura sigue sin panel). */
    fun show(): Boolean {
        if (root != null) return true
        if (!Settings.canDrawOverlays(context)) return false
        return try {
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = dp(12)
                y = dp(72)
            }
            val view = buildView(params)
            windowManager.addView(view, params)
            root = view
            true
        } catch (e: Exception) {
            Log.e(TAG, "No se pudo mostrar el panel", e)
            false
        }
    }

    private fun buildView(params: WindowManager.LayoutParams): LinearLayout {
        val title = TextView(context).apply {
            text = context.getString(R.string.overlay_title)
            setTextColor(0xFFE2E8F0.toInt())
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
        }
        val lock = TextView(context).apply {
            text = "🔓"
            textSize = 16f
            setPadding(dp(10), 0, 0, 0)
            contentDescription = context.getString(R.string.overlay_lock)
            setOnClickListener {
                locked = !locked
                text = if (locked) "🔒" else "🔓"
                contentDescription = context.getString(if (locked) R.string.overlay_unlock else R.string.overlay_lock)
                onLockChanged(locked)
            }
        }
        val close = TextView(context).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(dp(14), 0, 0, 0)
            contentDescription = context.getString(R.string.notif_stop)
            setOnClickListener { onStop() }
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(lock)
            addView(close)
        }
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        header.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x; startY = params.y
                    touchX = e.rawX; touchY = e.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (e.rawX - touchX).toInt()
                    params.y = startY + (e.rawY - touchY).toInt()
                    root?.let { runCatching { windowManager.updateViewLayout(it, params) } }
                }
            }
            true
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            minimumWidth = dp(150)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                setColor(0xE6101827.toInt())
                cornerRadius = 14f * density
                setStroke(dp(1), 0x6694A3B8)
            }
            addView(header)
        }
        for (region in Region.values()) {
            val sectionTitle = TextView(context).apply {
                setTextColor(region.colorArgb)
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, dp(6), 0, 0)
                text = context.getString(R.string.overlay_section, regionName(region), 0, region.maxCards)
            }
            val cards = TextView(context).apply {
                text = context.getString(R.string.results_waiting)
                setTextColor(Color.WHITE)
                textSize = 18f
            }
            val regionLine = TextView(context).apply {
                setTextColor(0xFF94A3B8.toInt())
                textSize = 10f
            }
            sections[region] = Section(sectionTitle, cards, regionLine)
            container.addView(sectionTitle)
            container.addView(cards)
            container.addView(regionLine)
        }
        footer = TextView(context).apply {
            setTextColor(0xFF94A3B8.toInt())
            textSize = 11f
            setPadding(0, dp(6), 0, 0)
        }
        container.addView(footer)
        return container
    }

    /** Actualiza los datos en tiempo real (puede llamarse desde cualquier hilo). */
    fun render(
        hand: List<CardMatcher.Detection>,
        table: List<CardMatcher.Detection>,
        handMs: Long,
        tableMs: Long,
        blank: Boolean,
    ) {
        main.post {
            if (root == null) return@post
            for ((region, list) in listOf(Region.HAND to hand, Region.TABLE to table)) {
                val section = sections[region] ?: continue
                section.title.text = context.getString(R.string.overlay_section, regionName(region), list.size, region.maxCards)
                section.cards.text = when {
                    blank -> context.getString(R.string.status_blank)
                    list.isEmpty() -> context.getString(R.string.overlay_empty)
                    else -> list.joinToString("  ") { CardLabels.pretty(it.code) }
                }
            }
            footer?.text = context.getString(R.string.overlay_footer, handMs, tableMs)
        }
    }

    /** Región actual en tiempo real (se actualiza mientras se mueve el marco). */
    fun setRegion(region: Region, r: FloatArray) {
        main.post {
            if (r.size != 4) return@post
            sections[region]?.region?.text = context.getString(
                if (region == Region.HAND) R.string.roi_label_hand else R.string.roi_label_table,
                (r[0] * 100).roundToInt(), (r[1] * 100).roundToInt(),
                (r[2] * 100).roundToInt(), (r[3] * 100).roundToInt(),
            )
        }
    }

    fun hide() {
        main.removeCallbacksAndMessages(null)
        val view = root ?: return
        runCatching { windowManager.removeViewImmediate(view) }
        root = null
        footer = null
        sections.clear()
    }

    private companion object {
        const val TAG = "OverlayPanel"
    }
}
