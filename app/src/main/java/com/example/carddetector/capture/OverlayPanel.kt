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
import kotlin.math.roundToInt

/**
 * Capa flotante sobre otras apps (TYPE_APPLICATION_OVERLAY) que muestra los resultados en tiempo real.
 * Requiere el permiso "Mostrar sobre otras apps". Se arrastra desde la cabecera y se cierra con la X
 * (que detiene la captura). Todas las operaciones de vistas se ejecutan en el hilo principal.
 *
 * Nota: la capa también aparece en la captura; por eso su posición inicial queda arriba a la izquierda,
 * fuera de la región por defecto. Si la arrastras dentro de la región, sus textos entrarán en el análisis.
 */
class OverlayPanel(
    private val context: Context,
    private val onStop: () -> Unit,
    private val onLockChanged: (Boolean) -> Unit,
) {

    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private var root: LinearLayout? = null
    private var body: TextView? = null
    private var footer: TextView? = null
    private var regionLine: TextView? = null
    private var locked = false

    private fun dp(v: Int) = (v * density).roundToInt()

    /** Devuelve false si falta el permiso o el sistema rechaza la ventana (la captura sigue sin capa). */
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
            Log.e(TAG, "No se pudo mostrar la capa", e)
            false
        }
    }

    private fun buildView(params: WindowManager.LayoutParams): LinearLayout {
        val title = TextView(context).apply {
            text = context.getString(R.string.overlay_title)
            setTextColor(0xFF86EFAC.toInt())
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
        }
        val close = TextView(context).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(dp(14), 0, 0, 0)
            contentDescription = context.getString(R.string.notif_stop)
            setOnClickListener { onStop() }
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
        body = TextView(context).apply {
            text = context.getString(R.string.results_waiting)
            setTextColor(Color.WHITE)
            textSize = 18f
            setPadding(0, dp(4), 0, dp(2))
        }
        footer = TextView(context).apply {
            setTextColor(0xFF94A3B8.toInt())
            textSize = 11f
        }
        regionLine = TextView(context).apply {
            setTextColor(0xFF86EFAC.toInt())
            textSize = 11f
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            minimumWidth = dp(132)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                setColor(0xE6101827.toInt())
                cornerRadius = 14f * density
                setStroke(dp(1), 0x6622C55E)
            }
            addView(header)
            addView(body)
            addView(footer)
            addView(regionLine)
        }
    }

    /** Actualiza los datos en tiempo real (puede llamarse desde cualquier hilo). */
    fun render(detections: List<CardMatcher.Detection>, analysisMs: Long, blank: Boolean) {
        main.post {
            val b = body ?: return@post
            b.text = when {
                blank -> context.getString(R.string.status_blank)
                detections.isEmpty() -> context.getString(R.string.results_none)
                else -> detections.joinToString("\n") { "${CardLabels.pretty(it.code)}  ${(it.score * 100).toInt()}%" }
            }
            footer?.text = context.getString(R.string.overlay_footer, detections.size, analysisMs)
        }
    }

    /** Región actual en tiempo real (se actualiza mientras se mueve el marco). */
    fun setRegion(r: FloatArray) {
        main.post {
            if (r.size != 4) return@post
            regionLine?.text = context.getString(
                R.string.roi_label,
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
        body = null
        footer = null
        regionLine = null
    }

    private companion object {
        const val TAG = "OverlayPanel"
    }
}
