package com.example.carddetector.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat
import com.example.carddetector.R
import com.example.carddetector.detection.CardMatcher
import com.example.carddetector.detection.Region
import com.example.carddetector.detection.Roi
import com.example.carddetector.ui.MainActivity
import org.opencv.android.OpenCVLoader
import org.opencv.core.CvType
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Servicio en primer plano que captura la pantalla (MediaProjection), recorta la región de interés y la
 * analiza con [CardMatcher].
 *
 * Reglas de hilos: TODO el trabajo con ImageReader, VirtualDisplay, Mats de OpenCV y [CardMatcher] ocurre en
 * el hilo "card-frame-worker". El hilo principal solo recibe intents y, al destruir el servicio, espera a que el
 * hilo de trabajo libere los recursos (liberar un Mat mientras otro hilo lo usa provoca un cierre nativo).
 */
class ScreenCaptureService : Service() {

    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private val matchers = HashMap<Region, CardMatcher>() // solo se usa en el hilo de trabajo
    private var thread: HandlerThread? = null
    private var worker: Handler? = null

    @Volatile private var handRoi: FloatArray = Region.HAND.defaultRoi
    @Volatile private var tableRoi: FloatArray = Region.TABLE.defaultRoi
    @Volatile private var released = false

    // Solo se tocan desde el hilo de trabajo.
    private var pendingImage: Image? = null
    private var processingScheduled = false
    private var lastRunAt = 0L
    private var captureWidth = 0
    private var captureHeight = 0
    @Volatile private var overlay: OverlayPanel? = null
    private val frames = HashMap<Region, RoiOverlay>() // marcos flotantes (hilo principal)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SET_ROI -> {
                // Cada región se actualiza solo si el intent la trae; se aplica al instante.
                intent?.getFloatArrayExtra(EXTRA_ROI_HAND)?.let { applyRoi(Region.HAND, it) }
                intent?.getFloatArrayExtra(EXTRA_ROI_TABLE)?.let { applyRoi(Region.TABLE, it) }
                // Si el sistema recreó el servicio sin captura activa, no tiene sentido mantenerlo vivo.
                if (projection == null) stopSelf()
                return START_NOT_STICKY
            }
        }

        // Arranque: startForegroundService() obliga a llamar a startForeground() en pocos segundos y,
        // desde Android 14, ANTES de obtener el MediaProjection.
        if (!enterForeground()) {
            CaptureState.reset(CaptureState.Status.ERROR_START)
            stopSelf()
            return START_NOT_STICKY
        }
        if (projection == null && !startCapture(intent)) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun currentRoi(region: Region): FloatArray = if (region == Region.HAND) handRoi else tableRoi

    private fun setCurrentRoi(region: Region, value: FloatArray) {
        if (region == Region.HAND) handRoi = value else tableRoi = value
    }

    /** Aplica una región recibida desde fuera: análisis, marco flotante y panel. */
    private fun applyRoi(region: Region, raw: FloatArray) {
        val r = Roi.sanitize(raw, region.defaultRoi)
        setCurrentRoi(region, r)
        frames[region]?.setRegion(r)
        overlay?.setRegion(region, r)
    }

    // ---------------------------------------------------------------- primer plano / notificación

    private fun enterForeground(): Boolean = try {
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(getString(R.string.notif_text_idle)),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0,
        )
        true
    } catch (e: Exception) {
        Log.e(TAG, "No se pudo entrar en primer plano", e)
        false
    }

    private fun buildNotification(text: String): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_MIN),
        )
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, ScreenCaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_cards)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(text)
            .setContentIntent(openApp)
            .addAction(0, getString(R.string.notif_stop), stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    // ---------------------------------------------------------------- captura

    private fun startCapture(intent: Intent?): Boolean {
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val data = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_RESULT_DATA, Intent::class.java) }
        if (data == null || resultCode == 0) {
            CaptureState.reset(CaptureState.Status.ERROR_START)
            return false
        }
        if (!OpenCVLoader.initLocal()) {
            CaptureState.reset(CaptureState.Status.ERROR_OPENCV)
            return false
        }
        handRoi = Roi.sanitize(intent?.getFloatArrayExtra(EXTRA_ROI_HAND), Region.HAND.defaultRoi)
        tableRoi = Roi.sanitize(intent?.getFloatArrayExtra(EXTRA_ROI_TABLE), Region.TABLE.defaultRoi)
        released = false

        return try {
            val handlerThread = HandlerThread("card-frame-worker").also { it.start() }
            thread = handlerThread
            val handler = Handler(handlerThread.looper)
            worker = handler

            // Un reconocedor por región (cada uno con su propio seguimiento), creados y usados solo en el hilo de trabajo;
            // se espera aquí para detectar errores de carga.
            val ready = CountDownLatch(1)
            var initError: Throwable? = null
            handler.post {
                try {
                    for (region in Region.values()) matchers[region] = CardMatcher(applicationContext)
                } catch (t: Throwable) {
                    initError = t
                } finally {
                    ready.countDown()
                }
            }
            ready.await(10, TimeUnit.SECONDS)
            val error = initError
            if (error != null || matchers.size != Region.values().size) throw IllegalStateException("Plantillas no cargadas", error)

            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val mp = manager.getMediaProjection(resultCode, data)
                ?: throw IllegalStateException("MediaProjection nulo")
            projection = mp
            // Android 14+: el callback debe registrarse ANTES de crear el VirtualDisplay.
            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    stopSelf()
                }
            }
            projectionCallback = callback
            mp.registerCallback(callback, handler)

            val size = captureSize()
            captureWidth = size[0]
            captureHeight = size[1]
            val reader = newReader(captureWidth, captureHeight, handler)
            imageReader = reader
            virtualDisplay = mp.createVirtualDisplay(
                "CardDetectorCapture",
                captureWidth,
                captureHeight,
                resources.configuration.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler,
            )
            CaptureState.reset(CaptureState.Status.RUNNING)
            // Panel flotante con los datos en tiempo real; si falta el permiso la captura sigue sin panel.
            overlay = OverlayPanel(
                this,
                onStop = { stopSelf() },
                onLockChanged = { locked -> frames.values.forEach { it.setLocked(locked) } },
            ).also {
                it.show()
                Region.values().forEach { region -> it.setRegion(region, currentRoi(region)) }
            }
            // Un marco por región, siempre visible: cada cambio se aplica al instante al análisis.
            for (region in Region.values()) {
                val label = getString(if (region == Region.HAND) R.string.region_hand else R.string.region_table)
                frames[region] = RoiOverlay(
                    this,
                    label.uppercase(),
                    region.colorArgb,
                    currentRoi(region),
                    onChanged = { r ->
                        setCurrentRoi(region, r)
                        overlay?.setRegion(region, r)
                    },
                    onCommitted = { RoiPrefs.save(applicationContext, region, it) },
                ).also { it.show() }
            }
            true
        } catch (t: Throwable) {
            Log.e(TAG, "No se pudo iniciar la captura", t)
            releaseAll()
            CaptureState.reset(CaptureState.Status.ERROR_START)
            false
        }
    }

    private fun newReader(width: Int, height: Int, handler: Handler): ImageReader {
        // maxImages = 3: una imagen pendiente + una en análisis + una nueva sin bloquear al productor.
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        reader.setOnImageAvailableListener({ source -> onFrameAvailable(source) }, handler)
        return reader
    }

    /** Tamaño real de la pantalla (incluye barras del sistema), limitado a MAX_CAPTURE_SIDE y con dimensiones pares. */
    private fun captureSize(): IntArray {
        val real = ScreenMetrics.realSize(this)
        var w = real[0]
        var h = real[1]
        val scale = min(1f, MAX_CAPTURE_SIDE.toFloat() / max(w, h))
        w = max(2, ((w * scale).roundToInt() / 2) * 2)
        h = max(2, ((h * scale).roundToInt() / 2) * 2)
        return intArrayOf(w, h)
    }

    /** Rotación o plegado: se redimensiona el VirtualDisplay y se cambia de ImageReader (en el hilo de trabajo). */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        frames.values.forEach { it.relayout() }
        worker?.post {
            if (released) return@post
            val display = virtualDisplay ?: return@post
            val handler = worker ?: return@post
            val size = captureSize()
            if (size[0] == captureWidth && size[1] == captureHeight) return@post
            try {
                val newReader = newReader(size[0], size[1], handler)
                display.resize(size[0], size[1], resources.configuration.densityDpi)
                display.surface = newReader.surface
                val old = imageReader
                imageReader = newReader
                pendingImage?.close()
                pendingImage = null
                old?.setOnImageAvailableListener(null, null)
                old?.close()
                captureWidth = size[0]
                captureHeight = size[1]
            } catch (t: Throwable) {
                Log.e(TAG, "No se pudo redimensionar la captura", t)
            }
        }
    }

    // ---------------------------------------------------------------- fotogramas (hilo de trabajo)

    private fun onFrameAvailable(reader: ImageReader) {
        if (released) return
        val image: Image? = try {
            reader.acquireLatestImage()
        } catch (e: IllegalStateException) {
            null
        }
        if (image == null) return
        // Solo interesa el fotograma más reciente: el anterior pendiente se descarta.
        pendingImage?.close()
        pendingImage = image
        scheduleProcessing()
    }

    /**
     * Limita el análisis a ~16 FPS SIN perder el último fotograma: si llega uno antes de tiempo se guarda y se procesa
     * cuando toca. (Antes se descartaba, y si la pantalla quedaba quieta el resultado final nunca se calculaba.)
     */
    private fun scheduleProcessing() {
        if (processingScheduled) return
        val handler = worker ?: return
        val wait = max(0L, MIN_FRAME_INTERVAL_MS - (SystemClock.elapsedRealtime() - lastRunAt))
        processingScheduled = true
        handler.postDelayed({
            processingScheduled = false
            processPending()
        }, wait)
    }

    private fun processPending() {
        if (released) return
        val image = pendingImage ?: return
        pendingImage = null
        lastRunAt = SystemClock.elapsedRealtime()
        try {
            analyze(image)
        } catch (t: Throwable) {
            Log.e(TAG, "Error al analizar el fotograma", t)
        } finally {
            image.close()
        }
    }

    private class RegionResult(val detections: List<CardMatcher.Detection>, val ms: Long, val blank: Boolean)

    private fun analyze(image: Image) {
        val plane = image.planes.firstOrNull() ?: return
        if (plane.pixelStride != 4) return

        val hand = analyzeRegion(image, plane.buffer, plane.rowStride, Region.HAND) ?: return
        val table = analyzeRegion(image, plane.buffer, plane.rowStride, Region.TABLE) ?: return
        val blank = hand.blank && table.blank

        CaptureState.update {
            it.copy(
                status = if (blank) CaptureState.Status.BLANK_FRAME else CaptureState.Status.RUNNING,
                hand = hand.detections,
                table = table.detections,
                handMs = hand.ms,
                tableMs = table.ms,
                framesAnalyzed = it.framesAnalyzed + 1,
            )
        }
        overlay?.render(hand.detections, table.detections, hand.ms, table.ms, blank)
    }

    /** Recorta y analiza una región. Cada región tiene su propio reconocedor y, por tanto, su propio seguimiento. */
    private fun analyzeRegion(image: Image, buffer: java.nio.ByteBuffer, rowStride: Int, region: Region): RegionResult? {
        val matcher = matchers[region] ?: return null
        val rect = Roi.toPixels(currentRoi(region), image.width, image.height)
        val x = rect[0]
        val y = rect[1]
        val w = rect[2]
        val h = rect[3]

        // Se copian solo las filas de la región (respetando rowStride); evita convertir la pantalla completa a Bitmap.
        val bytes = ByteArray(w * h * 4)
        for (row in 0 until h) {
            buffer.position((y + row) * rowStride + x * 4)
            buffer.get(bytes, row * w * 4, w * 4)
        }

        val started = SystemClock.elapsedRealtime()
        val rgba = Mat(h, w, CvType.CV_8UC4)
        val gray = Mat()
        try {
            rgba.put(0, 0, bytes)
            Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
            val blank = Core.minMaxLoc(gray).maxVal < BLANK_FRAME_MAX_LEVEL
            val found = if (blank) emptyList() else limit(matcher.detect(gray), region.maxCards)
            return RegionResult(found, SystemClock.elapsedRealtime() - started, blank)
        } finally {
            rgba.release()
            gray.release()
        }
    }

    /** Se quedan las [max] cartas más fiables (la mano admite 2, la mesa 5), ordenadas de izquierda a derecha. */
    private fun limit(list: List<CardMatcher.Detection>, max: Int): List<CardMatcher.Detection> =
        if (list.size <= max) list
        else list.sortedByDescending { it.score }.take(max).sortedWith(compareBy({ it.x }, { it.y }))

    // ---------------------------------------------------------------- cierre

    /** Libera todo en el hilo de trabajo y espera (acotado) a que termine, para no liberar Mats en uso. */
    private fun releaseAll() {
        if (released && thread == null) return
        released = true
        val handler = worker
        val handlerThread = thread
        if (handler != null && handlerThread != null) {
            handler.removeCallbacksAndMessages(null)
            val done = CountDownLatch(1)
            val posted = handler.post {
                try {
                    releaseOnWorker()
                } finally {
                    done.countDown()
                }
            }
            if (posted) done.await(5, TimeUnit.SECONDS)
            handlerThread.quitSafely()
        } else {
            releaseOnWorker()
        }
        thread = null
        worker = null
    }

    private fun releaseOnWorker() {
        runCatching { pendingImage?.close() }
        pendingImage = null
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching {
            imageReader?.setOnImageAvailableListener(null, null)
            imageReader?.close()
        }
        imageReader = null
        runCatching {
            projectionCallback?.let { projection?.unregisterCallback(it) }
            projection?.stop()
        }
        projection = null
        projectionCallback = null
        matchers.values.forEach { runCatching { it.close() } }
        matchers.clear()
    }

    override fun onDestroy() {
        overlay?.hide()
        overlay = null
        frames.values.forEach { it.hide() }
        frames.clear()
        releaseAll()
        // Solo se vuelve a IDLE si había una sesión activa; así un error de arranque sigue visible en la interfaz.
        if (CaptureState.state.value.running) CaptureState.reset(CaptureState.Status.IDLE)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ScreenCaptureService"
        const val ACTION_SET_ROI = "com.example.carddetector.SET_ROI"
        const val ACTION_STOP = "com.example.carddetector.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_ROI_HAND = "roi_hand"
        const val EXTRA_ROI_TABLE = "roi_table"

        private const val CHANNEL_ID = "card_detector_capture_min"
        private const val NOTIFICATION_ID = 701
        private const val MIN_FRAME_INTERVAL_MS = 60L
        private const val MAX_CAPTURE_SIDE = 2048
        private const val BLANK_FRAME_MAX_LEVEL = 8.0
    }
}
