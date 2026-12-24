package com.silas.codriver

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

/** Driving-first camera HUD: quiet by default, one prioritized non-speech alert at a time. */
class MainActivity : AppCompatActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var overlayView: OverlayView
    private lateinit var detector: NcnnDetector
    private lateinit var stateBadge: TextView
    private lateinit var mainTitle: TextView
    private lateinit var detailText: TextView
    private lateinit var lastAlertText: TextView
    private lateinit var pauseButton: TextView
    private lateinit var soundButton: TextView
    private lateinit var testButton: TextView
    private val beeper = Beeper()
    private val engine = AlertEngine()
    private val tracker = Tracker()
    private val analysisExecutor = Executors.newSingleThreadExecutor()

    @Volatile private var monitoring = true
    @Volatile private var soundEnabled = true
    private var cameraReady = false
    private var testStep = 0
    private var latestDetectionCount = 0
    private var latestEvent: AlertEvent? = null
    private var cameraProvider: ProcessCameraProvider? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.rgb(7, 12, 18)
        window.navigationBarColor = Color.rgb(7, 12, 18)
        detector = NcnnDetector(assets)
        setContentView(buildScreen())
        renderState()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA)
        }
    }

    private fun buildScreen(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(6, 10, 14)) }
        previewView = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
            contentDescription = "前方摄像头实时画面"
        }
        root.addView(previewView, FrameLayout.LayoutParams(-1, -1))

        overlayView = OverlayView(this).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        root.addView(overlayView, FrameLayout.LayoutParams(-1, -1))

        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(12))
            background = panelBackground()
        }
        val brand = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        brand.addView(label("瞭望哨", 20f, Color.WHITE, bold = true))
        brand.addView(label("安静守望 · 风险时分级提醒", 12f, 0xFFAFBBC7.toInt()).apply {
            setPadding(0, dp(2), 0, 0)
        })
        heading.addView(brand, LinearLayout.LayoutParams(0, -2, 1f))
        stateBadge = label("连接中", 12f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(13), dp(8), dp(13), dp(8))
            background = pillBackground(0xCC263341.toInt())
        }
        heading.addView(stateBadge)
        val headingParams = FrameLayout.LayoutParams(-1, -2, Gravity.TOP)
        headingParams.setMargins(dp(18), dp(10), dp(18), 0)
        root.addView(heading, headingParams)

        val summary = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(14))
            background = panelBackground()
        }
        summary.addView(label("实时前方观察", 12f, 0xFF8C9BAA.toInt(), bold = true))
        mainTitle = label("正在留意前方", 20f, Color.WHITE, bold = true).apply {
            setPadding(0, dp(4), 0, dp(3))
        }
        summary.addView(mainTitle)
        detailText = label("摄像头启动后显示观察状态", 13f, 0xFFD4DCE3.toInt())
        summary.addView(detailText)
        lastAlertText = label("最近提醒：暂无", 12f, 0xFF8C9BAA.toInt()).apply {
            setPadding(0, dp(7), 0, 0)
        }
        summary.addView(lastAlertText)

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        pauseButton = actionButton("暂停监测", 0xFF263442.toInt())
        soundButton = actionButton("声音：开", 0xFF263442.toInt())
        testButton = actionButton("试听提示音", 0xFF164C48.toInt())
        listOf(pauseButton, soundButton, testButton).forEachIndexed { index, button ->
            val params = LinearLayout.LayoutParams(dp(154), dp(46))
            if (index > 0) params.topMargin = dp(8)
            controls.addView(button, params)
        }

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bottom.addView(summary, LinearLayout.LayoutParams(0, -1, 1f).apply { marginEnd = dp(10) })
        bottom.addView(controls, LinearLayout.LayoutParams(-2, -2))
        val bottomParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
        bottomParams.setMargins(dp(18), 0, dp(18), dp(14))
        root.addView(bottom, bottomParams)

        pauseButton.setOnClickListener {
            monitoring = !monitoring
            if (!monitoring) {
                overlayView.update(emptyList(), emptyMap(), 0, 0)
                beeper.cancel()
            }
            renderState()
        }
        soundButton.setOnClickListener {
            soundEnabled = !soundEnabled
            if (!soundEnabled) beeper.cancel()
            renderState()
        }
        testButton.setOnClickListener { playNextTestTone() }
        return root
    }

    private fun startCamera() {
        stateBadge.text = "连接摄像头"
        stateBadge.background = pillBackground(0xCC263341.toInt())
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider
                val preview = Preview.Builder()
                    .setTargetRotation(previewView.display.rotation)
                    .build()
                    .also { it.setSurfaceProvider(previewView.surfaceProvider) }
                val analysis = ImageAnalysis.Builder()
                    .setTargetRotation(previewView.display.rotation)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(analysisExecutor) { image ->
                    try {
                        val outputSize = orientedFrameSize(
                            image.cropRect.width(), image.cropRect.height(), image.imageInfo.rotationDegrees,
                        )
                        if (!monitoring) {
                            overlayView.update(emptyList(), emptyMap(), 0, 0)
                            return@setAnalyzer
                        }
                        val now = System.currentTimeMillis()
                        val tracked = tracker.update(detector.detect(image), now)
                        val events = engine.onFrame(tracked, now)
                        val primary = AlertArbiter.select(events)
                        if (soundEnabled && monitoring && primary != null) beeper.alert(primary)
                        overlayView.update(
                            tracked,
                            events.associate { it.trackId to it.level },
                            outputSize.width,
                            outputSize.height,
                        )
                        runOnUiThread { renderFrame(tracked.size, events, primary) }
                    } catch (error: Exception) {
                        android.util.Log.e(TAG, "Frame processing failed", error)
                        runOnUiThread {
                            detailText.text = "画面处理遇到问题，请检查手机摄像头后重启监测"
                        }
                    } finally {
                        image.close()
                    }
                }

                previewView.post {
                    try {
                        provider.unbindAll()
                        val viewport = previewView.viewPort
                        if (viewport != null) {
                            val group = UseCaseGroup.Builder()
                                .setViewPort(viewport)
                                .addUseCase(preview)
                                .addUseCase(analysis)
                                .build()
                            provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, group)
                        } else {
                            provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                        }
                        cameraReady = true
                        renderState()
                    } catch (error: Exception) {
                        cameraReady = false
                        stateBadge.text = "摄像头不可用"
                        mainTitle.text = "摄像头启动失败"
                        detailText.text = error.localizedMessage ?: "请关闭后重新打开应用"
                        android.util.Log.e(TAG, "Camera binding failed", error)
                    }
                }
            } catch (error: Exception) {
                cameraReady = false
                stateBadge.text = "摄像头不可用"
                mainTitle.text = "无法连接摄像头"
                detailText.text = error.localizedMessage ?: "请确认摄像头权限后重试"
                android.util.Log.e(TAG, "Camera provider failed", error)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun renderFrame(count: Int, events: List<AlertEvent>, primary: AlertEvent?) {
        latestDetectionCount = count
        if (primary != null) latestEvent = primary
        renderState(events.size)
    }

    private fun renderState(eventCount: Int = 0) {
        if (!::stateBadge.isInitialized) return
        pauseButton.text = if (monitoring) "暂停监测" else "继续监测"
        soundButton.text = if (soundEnabled) "声音：开" else "声音：关"
        soundButton.background = pillBackground(if (soundEnabled) 0xFF263442.toInt() else 0xFF4A3333.toInt())

        when {
            !monitoring -> {
                stateBadge.text = "已暂停"
                stateBadge.background = pillBackground(0xCC7C5525.toInt())
                mainTitle.text = "监测已暂停"
                detailText.text = "摄像头画面仍可查看，恢复监测后继续分析"
            }
            !detector.isReady -> {
                stateBadge.text = "模型不可用"
                stateBadge.background = pillBackground(0xCC873D36.toInt())
                mainTitle.text = "检测模型未就绪"
                detailText.text = "当前只有摄像头画面，不会提供目标检测提醒"
            }
            cameraReady -> {
                stateBadge.text = "监测中"
                stateBadge.background = pillBackground(0xCC176653.toInt())
                mainTitle.text = "正在留意前方"
                detailText.text = "已框选 $latestDetectionCount 个目标；前车须满足快速接近条件才提醒"
            }
            else -> {
                stateBadge.text = "等待摄像头"
                stateBadge.background = pillBackground(0xCC263341.toInt())
                mainTitle.text = "等待摄像头启动"
                detailText.text = "固定好手机并确认摄像头朝向前方"
            }
        }
        val event = latestEvent
        lastAlertText.text = if (event == null) {
            "最近提醒：暂无"
        } else {
            val extra = if (eventCount > 1) " · 同帧${eventCount}项，只播最高优先级" else ""
            "最近提醒：${event.kind.displayName()} · ${event.level.displayName()}$extra"
        }
        lastAlertText.setTextColor(
            when (event?.level) {
                AlertLevel.URGENT -> Color.rgb(255, 122, 112)
                AlertLevel.WARNING -> Color.rgb(255, 197, 90)
                AlertLevel.INFO -> Color.rgb(105, 220, 180)
                null -> 0xFF8C9BAA.toInt()
            },
        )
    }

    private fun playNextTestTone() {
        val testEvents = listOf(
            AlertEvent(HazardKind.GREEN_LIGHT, AlertLevel.INFO, 0),
            AlertEvent(HazardKind.TWO_WHEELER, AlertLevel.WARNING, 0),
            AlertEvent(HazardKind.FRONT_CAR, AlertLevel.URGENT, 0),
        )
        val event = testEvents[testStep % testEvents.size]
        testStep++
        beeper.alert(event)
        detailText.text = "试听：${event.level.displayName()} · ${event.kind.displayName()}（再点试听下一档）"
    }

    private fun label(text: String, sizeSp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(color)
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 2
        }

    private fun actionButton(text: String, color: Int): TextView = label(text, 13f, Color.WHITE, bold = true).apply {
        gravity = Gravity.CENTER
        background = pillBackground(color)
        isClickable = true
        isFocusable = true
    }

    private fun panelBackground() = GradientDrawable().apply {
        setColor(0xE5101821.toInt())
        cornerRadius = dp(15).toFloat()
        setStroke(dp(1), 0x393B4B5A)
    }

    private fun pillBackground(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(12).toFloat()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CAMERA && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else if (::stateBadge.isInitialized) {
            stateBadge.text = "需要摄像头权限"
            stateBadge.background = pillBackground(0xCC873D36.toInt())
            mainTitle.text = "尚未获得摄像头权限"
            detailText.text = "允许摄像头权限后才能开始前方检测"
        }
    }

    override fun onDestroy() {
        monitoring = false
        cameraProvider?.unbindAll()
        beeper.release()
        detector.close()
        analysisExecutor.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_CAMERA = 1
        private const val TAG = "CoDriver"
    }
}
