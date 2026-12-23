package com.silas.codriver

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

/** 瞭望哨主界面：全屏摄像头预览、NCNN 检测、分级警报和状态条。 */
class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var overlayView: OverlayView
    private lateinit var statusView: TextView
    private lateinit var detector: NcnnDetector
    private val beeper = Beeper()
    private val engine = AlertEngine()
    private val tracker = Tracker()
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private var selfTestStep = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        detector = NcnnDetector(assets)

        val root = FrameLayout(this)
        previewView = PreviewView(this)
        root.addView(
            previewView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        overlayView = OverlayView(this)
        root.addView(
            overlayView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        statusView = TextView(this).apply {
            text = if (detector.isReady) "瞭望哨 · 模型就绪" else "瞭望哨 · 模型不可用"
            setTextColor(Color.WHITE)
            textSize = 16f
            setBackgroundColor(0x66000000)
            setPadding(24, 12, 24, 12)
        }
        root.addView(
            statusView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            ),
        )
        setContentView(root)

        root.setOnClickListener { selfTest() }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 1)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            statusView.text = "需要摄像头权限才能盯路"
        }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(analysisExecutor) { image ->
                try {
                    val now = System.currentTimeMillis()
                    val tracked = tracker.update(detector.detect(image), now)
                    val events = engine.onFrame(tracked, now)
                    events.forEach { beeper.alert(it) }
                    overlayView.update(
                        tracked,
                        events.associate { it.trackId to it.level },
                    )
                } finally {
                    image.close()
                }
            }
            provider.unbindAll()
            provider.bindToLifecycle(
                this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis,
            )
            statusView.text = if (detector.isReady) {
                "瞭望哨 · 检测运行中（点按屏幕试听警报声）"
            } else {
                "瞭望哨 · 模型不可用（点按屏幕试听警报声）"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /** 依次试听：提示 → 警告 → 紧急。 */
    private fun selfTest() {
        val events = listOf(
            AlertEvent(HazardKind.GREEN_LIGHT, AlertLevel.INFO, 0),
            AlertEvent(HazardKind.PEDESTRIAN, AlertLevel.WARNING, 0),
            AlertEvent(HazardKind.PEDESTRIAN, AlertLevel.URGENT, 0),
            AlertEvent(HazardKind.FRONT_CAR, AlertLevel.URGENT, 0),
        )
        val labels = listOf("提示音（绿灯）", "警告双滴（行人）", "紧急连滴（行人高音）", "紧急连滴（前车低音）")
        val index = selfTestStep % events.size
        beeper.alert(events[index])
        statusView.text = "试听：${labels[index]}"
        selfTestStep++
    }

    override fun onDestroy() {
        beeper.release()
        detector.close()
        analysisExecutor.shutdown()
        super.onDestroy()
    }
}
