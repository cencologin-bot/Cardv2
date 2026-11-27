package com.example.carddetector.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import com.example.carddetector.detection.Roi
import kotlin.math.abs
import kotlin.math.max

/**
 * Selector táctil de región: arrastrar el interior mueve el rectángulo; arrastrar una esquina lo redimensiona.
 * Las coordenadas están normalizadas (0..1) respecto a la pantalla capturada. La vista conserva la proporción
 * de la pantalla del dispositivo para que el rectángulo se corresponda visualmente con la región real.
 */
class RegionSelectorView(context: Context) : View(context) {

    private enum class Gesture { NONE, MOVE, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

    /** Proporción ancho/alto de la pantalla capturada. */
    var screenAspect: Float = 9f / 19.5f
        set(value) {
            field = if (value.isNaN() || value <= 0.1f) field else value
            requestLayout()
        }

    /** Se invoca en cada cambio mientras se arrastra. */
    var onRegionChanged: ((FloatArray) -> Unit)? = null

    /** Se invoca al soltar el dedo (momento de persistir la región). */
    var onRegionCommitted: ((FloatArray) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val slop = 28f * density
    private val handleRadius = 9f * density
    private var left = 0.12f
    private var top = 0.18f
    private var right = 0.88f
    private var bottom = 0.82f
    private var gesture = Gesture.NONE
    private var lastX = 0f
    private var lastY = 0f

    fun region(): FloatArray = floatArrayOf(left, top, right, bottom)

    fun setRegion(value: FloatArray?) {
        val r = Roi.sanitize(value)
        left = r[0]; top = r[1]; right = r[2]; bottom = r[3]
        invalidate()
        onRegionChanged?.invoke(region())
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(widthMeasureSpec)
        val maxHeight = (MAX_HEIGHT_DP * density).toInt()
        var w = available
        var h = (w / screenAspect).toInt()
        if (h > maxHeight) {
            h = maxHeight
            w = (h * screenAspect).toInt()
        }
        setMeasuredDimension(max(w, 1), max(h, 1))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()

        paint.style = Paint.Style.FILL
        paint.color = 0xFF263449.toInt()
        canvas.drawRect(0f, 0f, w, h, paint)

        // Cuadrícula de tercios como referencia visual.
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f * density
        paint.color = 0x33FFFFFF
        for (i in 1..2) {
            canvas.drawLine(w * i / 3f, 0f, w * i / 3f, h, paint)
            canvas.drawLine(0f, h * i / 3f, w, h * i / 3f, paint)
        }

        val l = left * w
        val t = top * h
        val r = right * w
        val b = bottom * h
        paint.style = Paint.Style.FILL
        paint.color = 0x5522C55E
        canvas.drawRect(l, t, r, b, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f * density
        paint.color = 0xFF22C55E.toInt()
        canvas.drawRect(l, t, r, b, paint)

        paint.style = Paint.Style.FILL
        canvas.drawCircle(l, t, handleRadius, paint)
        canvas.drawCircle(r, t, handleRadius, paint)
        canvas.drawCircle(l, b, handleRadius, paint)
        canvas.drawCircle(r, b, handleRadius, paint)
    }

    private fun hitTest(x: Float, y: Float): Gesture {
        val w = width.toFloat()
        val h = height.toFloat()
        val l = left * w
        val t = top * h
        val r = right * w
        val b = bottom * h
        fun near(cx: Float, cy: Float) = abs(x - cx) <= slop && abs(y - cy) <= slop
        return when {
            near(r, b) -> Gesture.BOTTOM_RIGHT
            near(l, t) -> Gesture.TOP_LEFT
            near(r, t) -> Gesture.TOP_RIGHT
            near(l, b) -> Gesture.BOTTOM_LEFT
            x in l..r && y in t..b -> Gesture.MOVE
            else -> Gesture.NONE
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val nx = event.x / max(width, 1)
        val ny = event.y / max(height, 1)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                gesture = hitTest(event.x, event.y)
                // Fuera del rectángulo se deja pasar el gesto para que la pantalla (ScrollView) pueda desplazarse.
                if (gesture == Gesture.NONE) return false
                parent?.requestDisallowInterceptTouchEvent(true)
                lastX = nx
                lastY = ny
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (gesture == Gesture.NONE) return false
                val dx = nx - lastX
                val dy = ny - lastY
                val min = Roi.MIN_SIZE
                when (gesture) {
                    Gesture.MOVE -> {
                        val w = right - left
                        val h = bottom - top
                        left = (left + dx).coerceIn(0f, 1f - w)
                        right = left + w
                        top = (top + dy).coerceIn(0f, 1f - h)
                        bottom = top + h
                    }
                    Gesture.TOP_LEFT -> {
                        left = (left + dx).coerceIn(0f, right - min)
                        top = (top + dy).coerceIn(0f, bottom - min)
                    }
                    Gesture.TOP_RIGHT -> {
                        right = (right + dx).coerceIn(left + min, 1f)
                        top = (top + dy).coerceIn(0f, bottom - min)
                    }
                    Gesture.BOTTOM_LEFT -> {
                        left = (left + dx).coerceIn(0f, right - min)
                        bottom = (bottom + dy).coerceIn(top + min, 1f)
                    }
                    Gesture.BOTTOM_RIGHT -> {
                        right = (right + dx).coerceIn(left + min, 1f)
                        bottom = (bottom + dy).coerceIn(top + min, 1f)
                    }
                    Gesture.NONE -> Unit
                }
                lastX = nx
                lastY = ny
                invalidate()
                onRegionChanged?.invoke(region())
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasActive = gesture != Gesture.NONE
                gesture = Gesture.NONE
                parent?.requestDisallowInterceptTouchEvent(false)
                if (wasActive) {
                    onRegionCommitted?.invoke(region())
                    if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                }
                return wasActive
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()

    private companion object {
        const val MAX_HEIGHT_DP = 360f
    }
}
