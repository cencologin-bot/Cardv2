package com.example.carddetector.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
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
import com.example.carddetector.detection.Region
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var selector: RegionSelectorView
    private lateinit var statusView: TextView
    private lateinit var summaryView: TextView
    private lateinit var startButton: MaterialButton
    private lateinit var stopButton: MaterialButton
    private val roiLabels = HashMap<Region, TextView>()
    private val resultViews = HashMap<Region, TextView>()

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* la captura funciona sin notificación visible */ }

    private val captureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            if (result.resultCode == Activity.RESULT_OK && data != null) {
                val service = Intent(this, ScreenCaptureService::class.java)
                    .putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                    .putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data)
                    .putExtra(ScreenCaptureService.EXTRA_ROI_HAND, selector.roiOf(Region.HAND))
                    .putExtra(ScreenCaptureService.EXTRA_ROI_TABLE, selector.roiOf(Region.TABLE))
                ContextCompat.startForegroundService(this, service)
                // Los marcos y el panel flotante muestran los datos: se deja la app para ver la pantalla que se analiza.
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
        loadRegions()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                CaptureState.state.collect { render(it) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Las regiones pueden haberse movido desde los marcos flotantes mientras la app estaba en segundo plano.
        loadRegions()
    }

    override fun onStop() {
        Region.values().forEach { RoiPrefs.save(this, it, selector.roiOf(it)) }
        super.onStop()
    }

    private fun loadRegions() {
        Region.values().forEach { selector.setRegion(it, RoiPrefs.load(this, it)) }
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
            onRegionChanged = { region, r ->
                roiLabels[region]?.text = getString(
                    if (region == Region.HAND) R.string.roi_label_hand else R.string.roi_label_table,
                    (r[0] * 100).roundToInt(), (r[1] * 100).roundToInt(),
                    (r[2] * 100).roundToInt(), (r[3] * 100).roundToInt(),
                )
            }
            // Sin botón de "aplicar": al soltar, la región se guarda y, si hay captura activa, se aplica al instante.
            onRegionCommitted = { region, r ->
                RoiPrefs.save(this@MainActivity, region, r)
                if (CaptureState.state.value.running) {
                    startService(
                        Intent(this@MainActivity, ScreenCaptureService::class.java)
                            .setAction(ScreenCaptureService.ACTION_SET_ROI)
                            .putExtra(
                                if (region == Region.HAND) ScreenCaptureService.EXTRA_ROI_HAND else ScreenCaptureService.EXTRA_ROI_TABLE,
                                r,
                            ),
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
        for (region in Region.values()) {
            val tv = label("", 12f, region.colorArgb)
            roiLabels[region] = tv
            root.addView(tv)
        }
        statusView = label(getString(R.string.status_idle), 14f, COLOR_BLUE)
        root.addView(statusView)

        startButton = button(R.string.btn_start) {
            if (Settings.canDrawOverlays(this)) {
                requestCapture()
            } else {
                // Primero el permiso de "Mostrar sobre otras apps" (necesario para marcos y panel de resultados).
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
        for (region in Region.values()) {
            root.addView(label(getString(if (region == Region.HAND) R.string.region_hand else R.string.region_table), 13f, region.colorArgb))
            val tv = label(getString(R.string.results_waiting), 22f, COLOR_RESULT)
            resultViews[region] = tv
            root.addView(tv)
        }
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
            resultViews.values.forEach { it.setText(R.string.results_waiting) }
            return
        }
        summaryView.text = getString(R.string.results_summary, state.hand.size, state.table.size, state.handMs + state.tableMs)
        for (region in Region.values()) {
            val list = state.detections(region)
            resultViews[region]?.text = if (list.isEmpty()) {
                getString(R.string.results_none)
            } else {
                list.joinToString("\n") { "${CardLabels.pretty(it.code)}   ${(it.score * 100).toInt()}%" }
            }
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
        const val COLOR_BLUE = 0xFF93C5FD.toInt()
        const val COLOR_RESULT = 0xFFE2E8F0.toInt()
    }
}
