package com.example.carddetector.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.carddetector.R
import com.example.carddetector.capture.CaptureState
import com.example.carddetector.capture.RoiPrefs
import com.example.carddetector.capture.ScreenCaptureService
import com.example.carddetector.detection.CardLabels
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var selector: RegionSelectorView
    private lateinit var roiLabel: TextView
    private lateinit var statusView: TextView
    private lateinit var summaryView: TextView
    private lateinit var resultsView: TextView
    private lateinit var startButton: MaterialButton
    private lateinit var stopButton: MaterialButton

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* la captura funciona sin notificación visible */ }

    private val captureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            if (result.resultCode == Activity.RESULT_OK && data != null) {
                val service = Intent(this, ScreenCaptureService::class.java)
                    .putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                    .putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data)
                    .putExtra(ScreenCaptureService.EXTRA_ROI, selector.region())
                ContextCompat.startForegroundService(this, service)
                // La capa flotante muestra los datos: se deja la app para ver la pantalla que se analiza.
                moveTaskToBack(true)
            } else {
                statusView.setText(R.string.status_denied)
            }
        }

    private val overlayLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (Settings.canDrawOverlays(this)) requestCapture() else statusView.setText(R.string.status_overlay_needed)
        }

    private fun requestCapture() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        captureLauncher.launch(manager.createScreenCaptureIntent())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setContentView(buildContent())
        selector.setRegion(RoiPrefs.load(this))

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                CaptureState.state.collect { render(it) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // La región puede haberse movido desde el marco flotante mientras la app estaba en segundo plano.
        selector.setRegion(RoiPrefs.load(this))
    }

    override fun onStop() {
        RoiPrefs.save(this, selector.region())
        super.onStop()
    }

    // ---------------------------------------------------------------- interfaz

    private fun buildContent(): ScrollView {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }

        root.addView(label(getString(R.string.title_main), 24f, COLOR_TEXT))
        root.addView(label(getString(R.string.intro), 13f, COLOR_MUTED))

        selector = RegionSelectorView(this).apply {
            contentDescription = getString(R.string.selector_desc)
            val dm = resources.displayMetrics
            screenAspect = dm.widthPixels.toFloat() / dm.heightPixels.coerceAtLeast(1)
            onRegionChanged = { r ->
                roiLabel.text = getString(
                    R.string.roi_label,
                    (r[0] * 100).roundToInt(), (r[1] * 100).roundToInt(),
                    (r[2] * 100).roundToInt(), (r[3] * 100).roundToInt(),
                )
            }
            // Sin botón de "aplicar": al soltar, la región se guarda y, si hay captura activa, se aplica al instante.
            onRegionCommitted = { r ->
                RoiPrefs.save(this@MainActivity, r)
                if (CaptureState.state.value.running) {
                    startService(
                        Intent(this@MainActivity, ScreenCaptureService::class.java)
                            .setAction(ScreenCaptureService.ACTION_SET_ROI)
                            .putExtra(ScreenCaptureService.EXTRA_ROI, r),
                    )
                }
            }
        }
        root.addView(
            selector,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(8)
            },
        )
        root.addView(label(getString(R.string.selector_hint), 12f, COLOR_MUTED))
        roiLabel = label("", 12f, COLOR_GREEN)
        root.addView(roiLabel)
        statusView = label(getString(R.string.status_idle), 14f, COLOR_BLUE)
        root.addView(statusView)

        startButton = button(R.string.btn_start) {
            if (Settings.canDrawOverlays(this)) {
                requestCapture()
            } else {
                // Primero el permiso de "Mostrar sobre otras apps" (necesario para la capa de resultados).
                overlayLauncher.launch(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")),
                )
            }
        }
        stopButton = button(R.string.btn_stop) {
            startService(Intent(this, ScreenCaptureService::class.java).setAction(ScreenCaptureService.ACTION_STOP))
        }
        root.addView(startButton, fullWidth())
        root.addView(stopButton, fullWidth())

        root.addView(label(getString(R.string.results_title), 18f, COLOR_TEXT))
        summaryView = label("", 12f, COLOR_MUTED)
        root.addView(summaryView)
        resultsView = label(getString(R.string.results_waiting), 22f, COLOR_RESULT)
        root.addView(resultsView)
        root.addView(label(getString(R.string.footer), 12f, COLOR_MUTED))

        return ScrollView(this).apply {
            clipToPadding = false
            addView(root)
            // Android 15+ dibuja de borde a borde: se respeta el espacio de barras de sistema y recortes de pantalla.
            ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                val bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
                )
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                WindowInsetsCompat.CONSUMED
            }
        }
    }

    private fun render(state: CaptureState.State) {
        statusView.setText(
            when (state.status) {
                CaptureState.Status.IDLE -> R.string.status_idle
                CaptureState.Status.RUNNING -> R.string.status_running
                CaptureState.Status.ERROR_OPENCV -> R.string.status_error_opencv
                CaptureState.Status.ERROR_START -> R.string.status_error_start
                CaptureState.Status.BLANK_FRAME -> R.string.status_blank
            },
        )
        startButton.isEnabled = !state.running
        stopButton.isEnabled = state.running

        if (!state.running) {
            summaryView.text = ""
            resultsView.setText(R.string.results_waiting)
            return
        }
        summaryView.text = getString(R.string.results_summary, state.detections.size, state.analysisMs)
        resultsView.text = if (state.detections.isEmpty()) {
            getString(R.string.results_none)
        } else {
            state.detections.joinToString("\n") { "${CardLabels.pretty(it.code)}   ${(it.score * 100).toInt()}%" }
        }
    }

    // ---------------------------------------------------------------- utilidades

    private fun label(text: String, size: Float, color: Int) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        setPadding(0, dp(6), 0, dp(6))
    }

    private fun button(textRes: Int, onClick: () -> Unit) = MaterialButton(this).apply {
        setText(textRes)
        setOnClickListener { onClick() }
    }

    private fun fullWidth() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { topMargin = dp(8) }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private companion object {
        const val COLOR_TEXT = 0xFFF8FAFC.toInt()
        const val COLOR_MUTED = 0xFFCBD5E1.toInt()
        const val COLOR_GREEN = 0xFF86EFAC.toInt()
        const val COLOR_BLUE = 0xFF93C5FD.toInt()
        const val COLOR_RESULT = 0xFFE2E8F0.toInt()
    }
}
