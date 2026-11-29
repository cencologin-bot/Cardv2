package com.example.carddetector.capture

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.example.carddetector.detection.Roi
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Marco de una región (mano o mesa), con su etiqueta y color, dibujado SIEMPRE sobre la pantalla (encima de otras apps).
 *
 * La ventana mide exactamente la región más un margen: fuera de ella los toques llegan a la app de debajo.
 * Desbloqueada: arrastrar el interior mueve el marco y arrastrar una esquina lo redimensiona; cada cambio se
 * comunica al instante ([onChanged]) y se persiste al soltar ([onCommitted]); no hay que "aplicar" nada.
 * Bloqueada: la ventana deja pasar todos los toques (se puede usar la app de debajo con normalidad).
 *
 * El borde y los tiradores se dibujan FUERA de la región para que no contaminen los píxeles analizados.
 * Todas las llamadas deben hacerse desde el hilo principal.
 */
class RoiOverlay(
    private val context: Context,
    private val label: String,
    private val color: Int,
    initial: FloatArray,
    private val onChanged: (FloatArray) -> Unit,
    private val onCommitted: (FloatArray) -> Unit,
) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density
    private val pad = (22 * density).roundToInt()
    private val handleRadius = 9f * density
    private val slop = 28f * density
    private val strokeWidth = 2f * density
    private val dimColor = (color and 0x00FFFFFF) or 0xAA000000.toInt()

    private var frame: FrameView? = null
    private var params: WindowManager.LayoutParams? = null
    private var roi: FloatArray = Roi.sanitize(initial)
    private var locked = false
    private var screenW = 1
    private var screenH = 1
    private val rect = RectF() // región en píxeles de pantalla

    fun show(): Boolean {
        if (frame != null) return true
        if (!Settings.canDrawOverlays(context)) return false
        return try {
            readScreen()
            val p = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                flags(),
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                if (Build.VERSION.SDK_INT >= 28) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            applyRectTo(p)
            val view = FrameView(context)
            windowManager.addView(view, p)
            params = p
            frame = view
            true
        } catch (e: Exception) {
            Log.e(TAG, "No se pudo mostrar el marco de la región", e)
            false
        }
    }

    /** Cambia la región desde fuera (p. ej. desde la pantalla principal). */
    fun setRegion(value: FloatArray) {
        roi = Roi.sanitize(value)
        rectFromRoi()
        update()
    }

    /** Bloqueado = deja pasar los toques a la app de debajo; el marco sigue visible. */
    fun setLocked(value: Boolean) {
        locked = value
        val p = params ?: return
        p.flags = flags()
        update()
    }

    /** Rotación o plegado: se recalcula el marco con el nuevo tamaño de pantalla. */
    fun relayout() {
        readScreen()
        rectFromRoi()
        update()
    }

    fun hide() {
        val view = frame ?: return
        runCatching { windowManager.removeViewImmediate(view) }
        frame = null
        params = null
    }

    private fun flags(): Int {
        var f = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (locked) f = f or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        return f
    }

    private fun readScreen() {
        val size = ScreenMetrics.realSize(context)
        screenW = max(size[0], 1)
        screenH = max(size[1], 1)
    }

    private fun rectFromRoi() {
        rect.set(roi[0] * screenW, roi[1] * screenH, roi[2] * screenW, roi[3] * screenH)
    }

    private fun roiFromRect() {
        roi = Roi.sanitize(floatArrayOf(rect.left / screenW, rect.top / screenH, rect.right / screenW, rect.bottom / screenH))
    }

    private fun applyRectTo(p: WindowManager.LayoutParams) {
        p.x = (rect.left - pad).roundToInt()
        p.y = (rect.top - pad).roundToInt()
        p.width = rect.width().roundToInt() + 2 * pad
        p.height = rect.height().roundToInt() + 2 * pad
    }

    private fun update() {
        val view = frame ?: return
        val p = params ?: return
        applyRectTo(p)
        runCatching { windowManager.updateViewLayout(view, p) }
        view.invalidate()
    }

    private enum class Gesture { NONE, MOVE, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

    private inner class FrameView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var gesture = Gesture.NONE
        private var lastX = 0f
        private var lastY = 0f

        override fun onDraw(canvas: Canvas) {
            val w = rect.width()
            val h = rect.height()
            val half = strokeWidth / 2f
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = strokeWidth
            paint.color = if (locked) dimColor else color
            // Trazo por fuera: su borde interior coincide con el límite de la región analizada.
            canvas.drawRect(pad - half, pad - half, pad + w + half, pad + h + half, paint)
            // Etiqueta en el margen superior, fuera de la región analizada.
            paint.style = Paint.Style.FILL
            paint.textSize = 11f * density
            paint.isFakeBoldText = true
            canvas.drawText(label, pad.toFloat(), pad - strokeWidth - 3f * density, paint)
            paint.isFakeBoldText = false
            if (!locked) {
                paint.style = Paint.Style.FILL
                val o = handleRadius * 0.6f
                canvas.drawCircle(pad - o, pad - o, handleRadius, paint)
                canvas.drawCircle(pad + w + o, pad - o, handleRadius, paint)
                canvas.drawCircle(pad - o, pad + h + o, handleRadius, paint)
                canvas.drawCircle(pad + w + o, pad + h + o, handleRadius, paint)
            }
        }

        private fun hitTest(x: Float, y: Float): Gesture {
            val w = rect.width()
            val h = rect.height()
            val o = handleRadius * 0.6f
            fun near(cx: Float, cy: Float) = abs(x - cx) <= slop && abs(y - cy) <= slop
            return when {
                near(pad + w + o, pad + h + o) -> Gesture.BOTTOM_RIGHT
                near(pad - o, pad - o) -> Gesture.TOP_LEFT
                near(pad + w + o, pad - o) -> Gesture.TOP_RIGHT
                near(pad - o, pad + h + o) -> Gesture.BOTTOM_LEFT
                x >= pad && x <= pad + w && y >= pad && y <= pad + h -> Gesture.MOVE
                else -> Gesture.NONE
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    gesture = hitTest(event.x, event.y)
                    if (gesture == Gesture.NONE) return false
                    lastX = event.rawX
                    lastY = event.rawY
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (gesture == Gesture.NONE) return false
                    val dx = event.rawX - lastX
                    val dy = event.rawY - lastY
                    lastX = event.rawX
                    lastY = event.rawY
                    val minW = Roi.MIN_SIZE * screenW
                    val minH = Roi.MIN_SIZE * screenH
                    val w = screenW.toFloat()
                    val h = screenH.toFloat()
                    when (gesture) {
                        Gesture.MOVE -> {
                            val rw = rect.width()
                            val rh = rect.height()
                            val l = (rect.left + dx).coerceIn(0f, w - rw)
                            val t = (rect.top + dy).coerceIn(0f, h - rh)
                            rect.set(l, t, l + rw, t + rh)
                        }
                        Gesture.TOP_LEFT -> {
                            rect.left = (rect.left + dx).coerceIn(0f, rect.right - minW)
                            rect.top = (rect.top + dy).coerceIn(0f, rect.bottom - minH)
                        }
                        Gesture.TOP_RIGHT -> {
                            rect.right = (rect.right + dx).coerceIn(rect.left + minW, w)
                            rect.top = (rect.top + dy).coerceIn(0f, rect.bottom - minH)
                        }
                        Gesture.BOTTOM_LEFT -> {
                            rect.left = (rect.left + dx).coerceIn(0f, rect.right - minW)
                            rect.bottom = (rect.bottom + dy).coerceIn(rect.top + minH, h)
                        }
                        Gesture.BOTTOM_RIGHT -> {
                            rect.right = (rect.right + dx).coerceIn(rect.left + minW, w)
                            rect.bottom = (rect.bottom + dy).coerceIn(rect.top + minH, h)
                        }
                        Gesture.NONE -> Unit
                    }
                    roiFromRect()
                    update()
                    onChanged(roi.copyOf())
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wasActive = gesture != Gesture.NONE
                    gesture = Gesture.NONE
                    if (wasActive) onCommitted(roi.copyOf())
                    return wasActive
                }
            }
            return super.onTouchEvent(event)
        }
    }

    private companion object {
        const val TAG = "RoiOverlay"
    }
}
