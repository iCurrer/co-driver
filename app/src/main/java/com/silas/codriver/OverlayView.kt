package com.silas.codriver

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

/**
 * HUD 叠加层：角标框 + 状态色，极简不堆信息（参考 TrafficAI）。
 * 普通目标白框，警告黄框，紧急红框；车道带半透明标示。
 */
class OverlayView(context: Context) : View(context) {

    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }
    private val lanePaint = Paint().apply { color = 0x18FFFFFF }

    @Volatile private var detections: List<Detection> = emptyList()
    @Volatile private var alertLevels: Map<Int, AlertLevel> = emptyMap()

    fun update(dets: List<Detection>, levels: Map<Int, AlertLevel>) {
        detections = dets
        alertLevels = levels
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // 车道带（与 AlertEngine 默认 laneLeft/laneRight 一致）
        canvas.drawRect(width * 0.30f, height * 0.35f, width * 0.70f, height.toFloat(), lanePaint)

        for (det in detections) {
            boxPaint.color = when (alertLevels[det.trackId]) {
                AlertLevel.URGENT -> Color.RED
                AlertLevel.WARNING -> Color.YELLOW
                else -> Color.WHITE
            }
            val l = det.left * width; val t = det.top * height
            val r = det.right * width; val b = det.bottom * height
            val corner = minOf(r - l, b - t) * 0.25f
            // 四角角标
            canvas.drawLine(l, t, l + corner, t, boxPaint)
            canvas.drawLine(l, t, l, t + corner, boxPaint)
            canvas.drawLine(r, t, r - corner, t, boxPaint)
            canvas.drawLine(r, t, r, t + corner, boxPaint)
            canvas.drawLine(l, b, l + corner, b, boxPaint)
            canvas.drawLine(l, b, l, b - corner, boxPaint)
            canvas.drawLine(r, b, r - corner, b, boxPaint)
            canvas.drawLine(r, b, r, b - corner, boxPaint)
        }
    }
}
