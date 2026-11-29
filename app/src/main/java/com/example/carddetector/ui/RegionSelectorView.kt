package com.example.carddetector.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import com.example.carddetector.detection.Region
import com.example.carddetector.detection.Roi
import kotlin.math.abs
import kotlin.math.max

/**
 * Selector táctil de las dos regiones (MANO en verde, MESA en azul): arrastrar el interior de una región la mueve;
 * arrastrar una esquina la redimensiona. La región tocada pasa al frente. Las coordenadas están normalizadas (0..1)
 * respecto a la pantalla capturada y la vista conserva la proporción de la pantalla del dispositivo.
 */
class RegionSelectorView(context: Context) : View(context) {

    private enum class Gesture { NONE, MOVE, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

    /** Proporción ancho/alto de la pantalla capturada. */
    var screenAspect: Float = 9f / 19.5f
        set(value) {
            field = if (value.isNaN() || value <= 0.1f) field else value
            requestLayout()
        }

    /** Se invoca en cada cambio mientras se arrastra (también al asignar una región por código). */
    var onRegionChanged: ((Region, FloatArray) -> Unit)? = null

    /** Se invoca al soltar el dedo (momento de persistir y aplicar la región). */
    var onRegionCommitted: ((Region, FloatArray) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val slop = 28f * density
    private val handleRadius = 9f * density

    // [izquierda, arriba, derecha, abajo] por región, indexadas por ordinal.
    private val rois = Array(Region.values().size) { Region.values()[it].defaultRoi }
    private var order = Region.values().toList() // el último se dibuja encima y se prueba primero al tocar
    private var active: Region? = null
    private var gesture = Gesture.NONE
    private var lastX = 0f
    private var lastY = 0f

    fun roiOf(region: Region): FloatArray = rois[region.ordinal].copyOf()

    fun setRegion(region: Region, value: FloatArray?) {
        rois[region.ordinal] = Roi.sanitize(value, region.defaultRoi)
        invalidate()
        onRegionChanged?.invoke(region, roiOf(region))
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

        for (region in order) { // la región activa queda al final = encima
            val r = rois[region.ordinal]
            val l = r[0] * w
            val t = r[1] * h
            val rr = r[2] * w
            val b = r[3] * h
            paint.style = Paint.Style.FILL
            paint.color = (region.colorArgb and 0x00FFFFFF) or 0x44000000
            canvas.drawRect(l, t, rr, b, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f * density
            paint.color = region.colorArgb
            canvas.drawRect(l, t, rr, b, paint)

            paint.style = Paint.Style.FILL
            canvas.drawCircle(l, t, handleRadius, paint)
            canvas.drawCircle(rr, t, handleRadius, paint)
            canvas.drawCircle(l, b, handleRadius, paint)
            canvas.drawCircle(rr, b, handleRadius, paint)

            paint.textSize = 11f * density
            paint.isFakeBoldText = true
            canvas.drawText(if (region == Region.HAND) "MANO" else "MESA", l + 6f * density, t + 14f * density, paint)
            paint.isFakeBoldText = false
        }
    }

    private fun hitTest(region: Region, x: Float, y: Float): Gesture {
        val r = rois[region.ordinal]
        val l = r[0] * width
        val t = r[1] * height
        val rr = r[2] * width
        val b = r[3] * height
        fun near(cx: Float, cy: Float) = abs(x - cx) <= slop && abs(y - cy) <= slop
        return when {
            near(rr, b) -> Gesture.BOTTOM_RIGHT
            near(l, t) -> Gesture.TOP_LEFT
            near(rr, t) -> Gesture.TOP_RIGHT
            near(l, b) -> Gesture.BOTTOM_LEFT
            x in l..rr && y in t..b -> Gesture.MOVE
            else -> Gesture.NONE
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val nx = event.x / max(width, 1)
        val ny = event.y / max(height, 1)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                gesture = Gesture.NONE
                active = null
                // Se prueba primero la región que está encima.
                for (region in order.asReversed()) {
                    val g = hitTest(region, event.x, event.y)
                    if (g != Gesture.NONE) {
                        gesture = g
                        active = region
                        break
                    }
                }
                // Fuera de las regiones se deja pasar el gesto para que la pantalla (ScrollView) pueda desplazarse.
                val picked = active ?: return false
                order = order.filter { it != picked } + picked
                invalidate()
                parent?.requestDisallowInterceptTouchEvent(true)
                lastX = nx
                lastY = ny
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val region = active ?: return false
                val r = rois[region.ordinal]
                val dx = nx - lastX
                val dy = ny - lastY
                val min = Roi.MIN_SIZE
                when (gesture) {
                    Gesture.MOVE -> {
                        val w = r[2] - r[0]
                        val h = r[3] - r[1]
                        r[0] = (r[0] + dx).coerceIn(0f, 1f - w)
                        r[2] = r[0] + w
                        r[1] = (r[1] + dy).coerceIn(0f, 1f - h)
                        r[3] = r[1] + h
                    }
                    Gesture.TOP_LEFT -> {
                        r[0] = (r[0] + dx).coerceIn(0f, r[2] - min)
                        r[1] = (r[1] + dy).coerceIn(0f, r[3] - min)
                    }
                    Gesture.TOP_RIGHT -> {
                        r[2] = (r[2] + dx).coerceIn(r[0] + min, 1f)
                        r[1] = (r[1] + dy).coerceIn(0f, r[3] - min)
                    }
                    Gesture.BOTTOM_LEFT -> {
                        r[0] = (r[0] + dx).coerceIn(0f, r[2] - min)
                        r[3] = (r[3] + dy).coerceIn(r[1] + min, 1f)
                    }
                    Gesture.BOTTOM_RIGHT -> {
                        r[2] = (r[2] + dx).coerceIn(r[0] + min, 1f)
                        r[3] = (r[3] + dy).coerceIn(r[1] + min, 1f)
                    }
                    Gesture.NONE -> Unit
                }
                lastX = nx
                lastY = ny
                invalidate()
                onRegionChanged?.invoke(region, roiOf(region))
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val region = active
                active = null
                gesture = Gesture.NONE
                parent?.requestDisallowInterceptTouchEvent(false)
                if (region != null) {
                    onRegionCommitted?.invoke(region, roiOf(region))
                    if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                    return true
                }
                return false
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()

    private companion object {
        const val MAX_HEIGHT_DP = 360f
    }
}
